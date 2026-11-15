package com.jobx.controller;

import com.jobx.crawler.CanonicalUrl;
import com.jobx.dto.ManualFetchResponse;
import com.jobx.dto.MoveWatchRequest;
import com.jobx.dto.ResolveRequest;
import com.jobx.dto.ResolveResponse;
import com.jobx.dto.ResolvedBoardResponse;
import com.jobx.dto.UnsupportedBoardReportRequest;
import com.jobx.dto.UpdateWatchedCompanyStatusRequest;
import com.jobx.dto.WatchedCompanyRequest;
import com.jobx.dto.WatchedCompanyResponse;
import com.jobx.entity.Company;
import com.jobx.entity.UnsupportedBoardRequest;
import com.jobx.entity.User;
import com.jobx.entity.WatchedCompany;
import com.jobx.enums.AtsPlatform;
import com.jobx.fetcher.AtsFetchException;
import com.jobx.fetcher.AtsFetcher;
import com.jobx.fetcher.BoardPreview;
import com.jobx.fetcher.FetcherRegistry;
import com.jobx.repository.CompanyRepository;
import com.jobx.repository.MatchRepository;
import com.jobx.repository.UnsupportedBoardRequestRepository;
import com.jobx.repository.WatchedCompanyRepository;
import com.jobx.resolve.CompanyResolver;
import com.jobx.scheduler.FetchScheduler;
import com.jobx.security.OutboundRateLimiter;
import com.jobx.service.WatchlistService;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Real CRUD for the watchlist. Since V4 a watch row is a subscription to a
 * shared Company board (get-or-create by platform+token), so adding, removing
 * and manually fetching all changed semantics:
 *  - add: joins the existing company if someone already watches it (the
 *    company keeps the FIRST adder's display name — canonical, per Abhisek's
 *    2026-08-23 call), and backfills this user's matches from jobs the board
 *    already has, because the pre-V4 "new watcher re-fetches everything"
 *    accident is gone.
 *  - remove: deletes only THIS user's matches explicitly — jobs are shared
 *    now, so no cascade may touch them.
 *  - fetch: the cooldown anchor (company.lastFetchedAt) is shared by all
 *    watchers. A recent successful check by anyone returns 200 with zeros
 *    ("the board really was just checked" is the honest answer); 429 is kept
 *    only for a recently FAILED attempt, so users can't hammer a broken board.
 */
@Slf4j
@RestController
@RequestMapping("/watchlist")
public class WatchlistController {

    private final WatchedCompanyRepository watchedCompanyRepository;
    private final CompanyRepository companyRepository;
    private final MatchRepository matchRepository;
    private final WatchlistService watchlistService;
    private final FetchScheduler fetchScheduler;
    private final FetcherRegistry fetcherRegistry;
    private final CompanyResolver companyResolver;
    private final UnsupportedBoardRequestRepository unsupportedBoardRequestRepository;
    private final long manualCooldownMs;

    /**
     * Beta mode (beta-company-list.md): only featured companies may be
     * watched, and the paths that reach the network on a user's behalf
     * (resolve, catalog preview, move) are closed. Field-injected so the
     * constructor-built tests keep running in open mode unchanged.
     */
    @Value("${jobx.catalog.curated:false}")
    private boolean curated;

    static final String CURATED_ONLY = "During the beta you can watch companies from the list";

    /**
     * Security audit 2026-11-14 #3: add, "Check now" and move can each reach an
     * ATS or a careers page on the user's behalf, so they spend a per-user and
     * global budget. Field-injected (setter) for the same reason as curated:
     * constructor-built tests get the unlimited default.
     */
    private OutboundRateLimiter outboundLimiter = OutboundRateLimiter.unlimited();

    /** Most boards one user may watch (any status — PAUSED can be resumed). */
    @Value("${jobx.watchlist.max-watches-per-user:50}")
    private int maxWatchesPerUser = 50;

    @Autowired
    void setOutboundLimiter(OutboundRateLimiter outboundLimiter) {
        this.outboundLimiter = outboundLimiter;
    }

    public WatchlistController(WatchedCompanyRepository watchedCompanyRepository,
                               CompanyRepository companyRepository,
                               MatchRepository matchRepository,
                               WatchlistService watchlistService,
                               FetchScheduler fetchScheduler,
                               FetcherRegistry fetcherRegistry,
                               CompanyResolver companyResolver,
                               UnsupportedBoardRequestRepository unsupportedBoardRequestRepository,
                               @Value("${jobx.fetch.manual-cooldown-ms:300000}") long manualCooldownMs) {
        this.watchedCompanyRepository = watchedCompanyRepository;
        this.companyRepository = companyRepository;
        this.matchRepository = matchRepository;
        this.watchlistService = watchlistService;
        this.fetchScheduler = fetchScheduler;
        this.fetcherRegistry = fetcherRegistry;
        this.companyResolver = companyResolver;
        this.unsupportedBoardRequestRepository = unsupportedBoardRequestRepository;
        this.manualCooldownMs = manualCooldownMs;
    }

    @GetMapping
    public List<WatchedCompanyResponse> list(@AuthenticationPrincipal User user) {
        return watchedCompanyRepository.findByUser(user).stream()
                .map(WatchedCompanyResponse::from)
                .toList();
    }

    /**
     * Works out which ATS board the user means from a company name, a website,
     * or a careers link — the three things a user actually has. Nobody knows
     * their own employer's "board token", and half the time it is not the
     * company name at all (Razorpay's is razorpaysoftwareprivatelimited).
     *
     * Reads only. This proposes boards with live job titles attached as
     * evidence; the user confirms one, and the ordinary POST /watchlist below
     * is what actually starts watching it. Keeping the two apart is what makes
     * a derived token safe to offer at all.
     *
     * An empty candidate list is a 200, not an error: plenty of companies are on
     * a portal with no public API, and saying so plainly is the honest outcome.
     * A 400 means the input itself was refused — see
     * {@link com.jobx.resolve.SafeUrlFetcher.UnsafeUrlException}.
     */
    @PostMapping("/resolve")
    public ResolveResponse resolve(@AuthenticationPrincipal User user,
                                   @Valid @RequestBody ResolveRequest request) {
        requireOpenMode();
        ResolveResponse response = companyResolver.resolve(user, request.mode(), request.query());
        log.info("Resolve [{}] '{}' -> {} candidate(s){}", request.mode(), request.query(),
                response.candidates().size(),
                response.platformHint() == null ? "" : " (hint: " + response.platformHint() + ")");
        return response;
    }

    /**
     * The confirm-step evidence for a board picked from the typeahead: real job
     * count, sample titles and board link for that exact board.
     *
     * Lives under /watchlist/resolve so it shares that rate-limit budget — a
     * catalog board with no stored jobs costs one live ATS call. 404 when the
     * board is unknown or has nothing live; the dashboard then falls back to a
     * full resolve by name, which can find where a company moved to.
     */
    @GetMapping("/resolve/catalog/{companyId}")
    public ResolvedBoardResponse resolveCatalog(@AuthenticationPrincipal User user,
                                                @PathVariable UUID companyId) {
        requireOpenMode();
        ResolvedBoardResponse board = companyResolver.previewCatalog(user, companyId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "no live roles found for this board"));
        log.info("Resolve catalog {} -> {} {} ({} roles)", companyId,
                board.atsPlatform(), board.boardToken(), board.jobCount());
        return board;
    }

    /**
     * Records a company Jobx could not resolve. Fired by the dashboard when the
     * user hits the dead end, so the answer to "which ATS do we build next" is
     * demand rather than guesswork.
     *
     * 204 and deliberately unvalidated beyond size: this is a signal, not a
     * resource, and nothing downstream reads it back to a user.
     */
    @PostMapping("/unsupported")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reportUnsupported(@AuthenticationPrincipal User user,
                                  @Valid @RequestBody UnsupportedBoardReportRequest request) {
        UnsupportedBoardRequest requested = new UnsupportedBoardRequest();
        requested.setUser(user);
        requested.setQuery(request.query());
        requested.setPlatformHint(request.platformHint());
        requested.setMode(request.mode());
        unsupportedBoardRequestRepository.save(requested);
        log.info("Unsupported board requested [{}]: '{}' (hint: {})",
                request.mode(), request.query(), request.platformHint());
    }

    /**
     * Deliberately NOT @Transactional. getOrCreateCompany can make an ATS round
     * trip (validateBoard) for a board nobody watches yet, and holding one of the
     * ten pool connections across it is BUG_REPORT #6. Both writes below are short
     * transactions of their own, in WatchlistService.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public WatchedCompanyResponse add(@AuthenticationPrincipal User user,
                                      @Valid @RequestBody WatchedCompanyRequest request) {
        // A platform with no fetcher (UNSUPPORTED, or a recognised next-wave
        // platform whose fetcher hasn't shipped) would sit on the watchlist as
        // ACTIVE and never produce a job. Refuse it before anything is written.
        if (fetcherRegistry.getFetcher(request.atsPlatform()).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Jobx can't watch " + request.atsPlatform() + " boards yet");
        }
        if (curated) {
            // Only rows V12 (and later batches) flagged. They already exist, so
            // getOrCreateCompany below joins them and validateBoard never runs:
            // no ATS call, no crawler, nothing created on a user's input.
            boolean featured = findCompany(request.atsPlatform(), request.boardToken())
                    .map(Company::isFeatured).orElse(false);
            if (!featured) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, CURATED_ONLY);
            }
        }
        if (watchedCompanyRepository.countByUser(user) >= maxWatchesPerUser) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "you can watch at most " + maxWatchesPerUser + " companies — remove one first");
        }
        outboundLimiter.acquire(user.getId());
        Company company = getOrCreateCompany(request.atsPlatform(),
                boardToken(request.atsPlatform(), request.boardToken()), request.companyName());
        rememberCareersUrl(company, request.careersUrl());

        try {
            return WatchedCompanyResponse.from(watchlistService.watchAndBackfill(user, company));
        } catch (DataIntegrityViolationException e) {
            // unique (user_id, company_id) constraint
            throw new ResponseStatusException(HttpStatus.CONFLICT, "already watching this company on this ATS");
        }
    }

    @PatchMapping("/{id}")
    public WatchedCompanyResponse updateStatus(@PathVariable UUID id, @AuthenticationPrincipal User user,
                                                @Valid @RequestBody UpdateWatchedCompanyStatusRequest request) {
        WatchedCompany watch = requireOwnedWatch(id, user);
        watch.setStatus(request.status());
        return WatchedCompanyResponse.from(watchedCompanyRepository.save(watch));
    }

    /**
     * Manual "Check now" — same fetch/dedup/scoring flow as the scheduler.
     * The cooldown rides on the shared company.lastFetchedAt: a board polled by
     * the scheduler — or checked by ANY watcher — moments ago is "fresh".
     */
    @PostMapping("/{id}/fetch")
    public ManualFetchResponse fetchNow(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        WatchedCompany watch = requireOwnedWatch(id, user);
        Company company = watch.getCompany();

        if (watch.getStatus() != WatchedCompany.CompanyStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "company is " + watch.getStatus() + " — only ACTIVE companies can be checked");
        }

        Instant lastFetched = company.getLastFetchedAt();
        if (lastFetched != null) {
            long sinceMs = Duration.between(lastFetched, Instant.now()).toMillis();
            if (sinceMs < manualCooldownMs) {
                // Someone (any watcher, or the scheduler) checked this board
                // moments ago. If that check succeeded, "checked just now, no
                // new roles" is simply true — say so with a 200 instead of
                // punishing user B for user A's click. 429 stays for a recent
                // FAILURE so a broken board can't be hammered.
                if (company.getLastFetchStatus() == Company.FetchStatus.SUCCESS) {
                    return new ManualFetchResponse(watch.getId(), company.getDisplayName(),
                            lastFetched, 0, 0);
                }
                long retryInSeconds = (manualCooldownMs - sinceMs + 999) / 1000;
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                        "checked recently — try again in " + retryInSeconds + "s");
            }
        }

        outboundLimiter.acquire(user.getId());
        FetchScheduler.FetchResult result = fetchScheduler.fetchCompany(company, user);

        // The board is mid-fetch right now (the cycle, or another watcher's
        // click). That fetch scores for this user too, so "checked just now" is
        // true — same 200-with-zeros as the shared cooldown above. Whatever it
        // finds reaches the feed on its next load.
        if (result.inProgress()) {
            return new ManualFetchResponse(watch.getId(), company.getDisplayName(),
                    Instant.now(), 0, 0);
        }

        // Don't dress a failed fetch up as "no new roles" — the attempt is already
        // recorded as FAILED (its own transaction, committed), so say so.
        if (result.failed()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "couldn't reach the " + company.getAtsPlatform()
                            + " board for " + company.getDisplayName() + " — we'll keep retrying");
        }

        return new ManualFetchResponse(watch.getId(), company.getDisplayName(),
                Instant.now(), result.newJobs(), result.newMatchesForOwner());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void remove(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        WatchedCompany watch = requireOwnedWatch(id, user);
        // V4: jobs are shared per board, so nothing cascades from a watch row
        // any more. Delete this user's matches on the board explicitly (pre-V4
        // the schema's ON DELETE CASCADE did this — and wiped OTHER users'
        // matches with it, which is exactly what V4 exists to prevent).
        matchRepository.deleteByUserAndCompany(user, watch.getCompany());
        watchedCompanyRepository.delete(watch);
        // The Company row (and its jobs) is deliberately left in place even if
        // this was the last watcher: the scheduler skips companies without
        // active watchers, so an orphaned board costs nothing, and re-adding it
        // later starts with a warm job history instead of an empty board.
    }

    /**
     * Switch this user's watch to the board BoardRedetector proposed (PR D).
     *
     * The body names the board the user saw on the banner, and it must still be
     * the company's current proposal. Otherwise the click could switch them to
     * a board they never saw, if a later redetect changed the proposal. The
     * proposed board is then previewed again and must still have live roles,
     * because the proposal may be a day old.
     *
     * Like POST /watchlist this is not @Transactional: the preview (and
     * validateBoard for a board nobody watches yet) is an ATS round trip. The
     * switch itself is one short transaction in WatchlistService.
     *
     * 409 when there is no matching proposal or the board no longer has live
     * roles; the banner then simply goes away on the next watchlist load.
     */
    @PostMapping("/{id}/move")
    public WatchedCompanyResponse move(@PathVariable UUID id, @AuthenticationPrincipal User user,
                                       @Valid @RequestBody MoveWatchRequest request) {
        requireOpenMode();
        WatchedCompany watch = requireOwnedWatch(id, user);
        Company old = watch.getCompany();

        if (!old.hasMoveProposal()
                || old.getMovedToPlatform() != request.atsPlatform()
                || !old.getMovedToToken().equals(request.boardToken())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "that move is no longer proposed for " + old.getDisplayName());
        }
        AtsPlatform platform = old.getMovedToPlatform();
        String token = old.getMovedToToken();
        outboundLimiter.acquire(user.getId());

        AtsFetcher fetcher = fetcherRegistry.getFetcher(platform).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.CONFLICT,
                        "Jobx can't watch " + platform + " boards yet"));
        if (!hasLiveRoles(fetcher, platform, token)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "the " + platform + " board for " + old.getDisplayName()
                            + " has no open roles right now — not switching");
        }

        Company target = getOrCreateCompany(platform, token, old.getDisplayName());
        rememberCareersUrl(target, old.getCareersUrl());

        WatchedCompany moved = watchlistService.moveWatch(user, watch, target);
        log.info("Moved watch {} for {} from {} '{}' to {} '{}'", id, old.getDisplayName(),
                old.getAtsPlatform(), old.getBoardToken(), platform, token);
        return WatchedCompanyResponse.from(moved);
    }

    /**
     * A CUSTOM board's token is its careers URL, and companies is UNIQUE
     * (ats_platform, board_token): canonicalise it so two spellings of one page
     * share one board. Every other platform's token is used as given.
     */
    private static String boardToken(AtsPlatform platform, String token) {
        if (platform != AtsPlatform.CUSTOM) {
            return token;
        }
        String candidate = token.trim();
        if (!candidate.matches("(?i)^[a-z][a-z0-9+.-]*://.*")) {
            candidate = "https://" + candidate;
        }
        return CanonicalUrl.of(candidate).orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "a careers page board needs an http or https link"));
    }

    private boolean hasLiveRoles(AtsFetcher fetcher, AtsPlatform platform, String token) {
        Company probe = new Company();
        probe.setAtsPlatform(platform);
        probe.setBoardToken(token);
        probe.setDisplayName(token);
        try {
            BoardPreview preview = fetcher.previewBoard(probe);
            return preview.jobCount() > 0;
        } catch (Exception e) {
            log.info("Move preview of {} '{}' failed: {}", platform, token, e.toString());
            return false;
        }
    }

    /**
     * Store the careers page a board was found on, if the company has none yet.
     * Only a hint for BoardRedetector; blank values are ignored. The in-memory
     * copy is updated too, so the response and later steps see it.
     */
    private void rememberCareersUrl(Company company, String careersUrl) {
        if (careersUrl == null || careersUrl.isBlank() || company.getCareersUrl() != null) {
            return;
        }
        String trimmed = careersUrl.trim();
        if (company.getId() != null) {
            companyRepository.fillCareersUrlIfMissing(company.getId(), trimmed);
        }
        company.setCareersUrl(trimmed);
    }

    /**
     * Company rows are shared and keyed (ats_platform, board_token). First
     * adder's companyName becomes the canonical displayName; later adders'
     * typed names are discarded — one shared label, no cross-user leakage.
     */
    private Company getOrCreateCompany(AtsPlatform platform, String token, String name) {
        return findCompany(platform, token).orElseGet(() -> {
            Company company = new Company();
            company.setAtsPlatform(platform);
            company.setBoardToken(token);
            company.setDisplayName(name);

            // Only for a board nobody watches yet: prove the token is real
            // before it becomes a row. Most platforms 404 a bad token so their
            // fetchers no-op here, but SmartRecruiters answers a nonsense
            // company id with an empty 200 — without this check a typo would
            // sit on the watchlist looking perfectly healthy and simply never
            // produce a job.
            //
            // This is an ATS round trip, and it deliberately runs before any
            // transaction is opened (BUG_REPORT #6).
            validateBoard(company);

            try {
                return watchlistService.createCompany(company);
            } catch (DataIntegrityViolationException e) {
                // Two users adding the same brand-new board in the same instant:
                // the loser trips UNIQUE (ats_platform, board_token). The insert
                // is its own transaction now, so unlike the pre-split version we
                // are not inside a rollback-only one here and can simply join the
                // winner's row.
                return findCompany(platform, token).orElseThrow(() -> e);
            }
        });
    }

    /**
     * Exact token first, then case-insensitively.
     *
     * Tokens are case-sensitive at the ATS but identify one board: Lever's is
     * "Sprinto" and 404s as "sprinto". Without the fallback a user who typed the
     * other casing would create a second companies row for the same board —
     * reintroducing, one row at a time, exactly the duplicate jobs and duplicate
     * matches that the V4 rework existed to remove.
     */
    private Optional<Company> findCompany(AtsPlatform platform, String token) {
        return companyRepository
                .findByAtsPlatformAndBoardToken(platform, token)
                .or(() -> companyRepository.findByPlatformAndTokenIgnoreCase(
                        platform, token));
    }

    /**
     * 400, not 502: at add time the likely cause is a mistyped board token in
     * something the user just pasted, and it is the one thing they can fix. A
     * board that breaks later still reports 502 through the fetch path.
     */
    private void validateBoard(Company company) {
        AtsFetcher fetcher = fetcherRegistry.getFetcher(company.getAtsPlatform()).orElse(null);
        if (fetcher == null) {
            return; // UNSUPPORTED and friends — nothing to check against
        }
        try {
            fetcher.validateBoard(company);
        } catch (AtsFetchException e) {
            log.info("Rejected watch on {} board '{}': {}",
                    company.getAtsPlatform(), company.getBoardToken(), e.getMessage());
            if (company.getAtsPlatform() == AtsPlatform.CUSTOM) {
                // The crawler's reason is the useful part: bot protection,
                // robots.txt, or no listing it can recognise.
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "we couldn't read job listings from that careers page: " + e.getMessage());
            }
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "we couldn't find a " + company.getAtsPlatform() + " board called '"
                            + company.getBoardToken() + "' — check the company ID in your careers URL");
        }
    }

    /**
     * 403 in curated mode. A move proposal on a featured board still tells us
     * the board needs updating; the fix is a migration, not a user's click.
     */
    private void requireOpenMode() {
        if (curated) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, CURATED_ONLY);
        }
    }

    private WatchedCompany requireOwnedWatch(UUID id, User user) {
        WatchedCompany watch = watchedCompanyRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "watched company not found"));
        if (!watch.getUser().getId().equals(user.getId())) {
            // 404 rather than 403 — don't reveal that another user's row exists
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "watched company not found");
        }
        return watch;
    }
}
