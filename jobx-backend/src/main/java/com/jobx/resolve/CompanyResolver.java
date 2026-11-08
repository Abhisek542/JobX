package com.jobx.resolve;

import com.jobx.crawler.BrowserRenderer;
import com.jobx.crawler.CustomCrawler;
import com.jobx.crawler.ExtractedJob;
import com.jobx.crawler.PageSignals;
import com.jobx.dto.CompanySearchResponse;
import com.jobx.dto.ResolveResponse;
import com.jobx.dto.ResolvedBoardResponse;
import com.jobx.entity.Company;
import com.jobx.entity.User;
import com.jobx.enums.AtsPlatform;
import com.jobx.enums.ResolveMode;
import com.jobx.fetcher.AtsFetcher;
import com.jobx.fetcher.BoardPreview;
import com.jobx.fetcher.FetcherRegistry;
import com.jobx.repository.CompanyRepository;
import com.jobx.repository.JobRepository;
import com.jobx.repository.WatchedCompanyRepository;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Works out which ATS board a user means, so that the add-company form can stop
 * asking for an ATS platform and a board token, neither of which any user knows.
 *
 * The user picks one of two modes, and each takes one predictable path, stopping
 * at the first step that produces anything:
 *
 *  NAME (a company name; never fetches a web page, even if the text has a dot)
 *    1. CATALOG — a board Jobx already knows. No network, no guessing.
 *    2. PROBE — derive candidate slugs and ask the ATS APIs which one is real.
 *
 *  URL (a careers page link; the catalog is skipped, a link is more specific)
 *    1. URL — the input is itself an ATS link; the token is read straight out of it.
 *    2. SNIFF — fetch the careers page and read the ATS link out of the HTML.
 *       If it names no board, follow at most three same-site careers links on
 *       it, one hop, and sniff those ({@link CareersLinkFollower}).
 *       Still nothing, and the page looks JavaScript-built: render it in
 *       headless Chromium (interactive lane) and sniff the rendered DOM.
 *    3. PROBE — on the domain label, narrowed to one platform when the page
 *       named its ATS without naming the board.
 *    4. CRAWL (PR E, last resort) — the careers page lists jobs itself: offer it
 *       as a CUSTOM board read by {@link CustomCrawler} (landing page, static
 *       or rendered, then the one-hop pages, static only). A page that says it
 *       has no openings is offered with 0 roles. A bot wall or a robots.txt
 *       refusal is reported as {@code crawlBlocked}, never worked around.
 *
 * SNIFF and PROBE are complementary rather than redundant, which is why URL mode
 * has both. Measured live: sniffing is the only thing that recovers Razorpay's
 * {@code razorpaysoftwareprivatelimited}, a token no derivation from the name
 * reaches; probing is the only thing that finds Atlan and FamPay, whose careers
 * pages render the board in JavaScript and expose nothing to a server-side
 * fetch. Each alone resolved about half the companies tested; together, all of
 * them.
 *
 * NOTHING HERE WRITES TO THE DATABASE. Resolution proposes; the user confirms
 * against real job titles; POST /watchlist is what actually watches a board.
 * That separation is what keeps this inside CLAUDE.md's "never guess a board
 * token" rule — the rule exists because a silent guess once produced a wrong
 * board with no signal, and here nothing is silent.
 */
@Service
@Slf4j
public class CompanyResolver {

    /** How this candidate was found — surfaced so the UI can be honest about it. */
    public enum Source {
        CATALOG, URL, SNIFF, PROBE,
        /** Read off the company's own careers page by the smart crawler (PR E). */
        CRAWL
    }

    /**
     * The platforms worth probing: guessable from a name, one cheap request, and
     * a clean dead-board signal. Platforms without a fetcher can never be probed;
     * Workday and iCIMS never will be (their tokens can't be guessed). Rippling
     * 404s an unknown slug and BambooHR 302s an unknown subdomain, both verified
     * live 2026-10-04. Jobvite stays URL/SNIFF only, to keep the fan-out bounded.
     */
    static final List<AtsPlatform> PROBEABLE = List.of(
            AtsPlatform.GREENHOUSE, AtsPlatform.LEVER, AtsPlatform.ASHBY,
            AtsPlatform.WORKABLE, AtsPlatform.SMARTRECRUITERS,
            AtsPlatform.RIPPLING, AtsPlatform.BAMBOOHR);

    private final CompanyRepository companyRepository;
    private final WatchedCompanyRepository watchedCompanyRepository;
    private final JobRepository jobRepository;
    private final FetcherRegistry fetcherRegistry;
    private final SafeUrlFetcher safeUrlFetcher;
    private final BoardProbe boardProbe;
    private final CareersLinkFollower careersLinkFollower;
    private final CustomCrawler customCrawler;
    private final int maxSlugCandidates;
    private final int maxSniffedBoards;
    private final int catalogPageSize;

    public CompanyResolver(CompanyRepository companyRepository,
                           WatchedCompanyRepository watchedCompanyRepository,
                           JobRepository jobRepository,
                           FetcherRegistry fetcherRegistry,
                           SafeUrlFetcher safeUrlFetcher,
                           BoardProbe boardProbe,
                           CareersLinkFollower careersLinkFollower,
                           CustomCrawler customCrawler,
                           @Value("${jobx.resolve.max-slug-candidates:4}") int maxSlugCandidates,
                           @Value("${jobx.resolve.max-sniffed-boards:3}") int maxSniffedBoards,
                           @Value("${jobx.resolve.catalog-page-size:8}") int catalogPageSize) {
        this.companyRepository = companyRepository;
        this.watchedCompanyRepository = watchedCompanyRepository;
        this.jobRepository = jobRepository;
        this.fetcherRegistry = fetcherRegistry;
        this.safeUrlFetcher = safeUrlFetcher;
        this.boardProbe = boardProbe;
        this.careersLinkFollower = careersLinkFollower;
        this.customCrawler = customCrawler;
        this.maxSlugCandidates = maxSlugCandidates;
        this.maxSniffedBoards = maxSniffedBoards;
        this.catalogPageSize = catalogPageSize;
    }

    /**
     * Boards Jobx already knows, for the typeahead. Runs on every keystroke
     * (debounced), so it must never touch the network.
     */
    @Transactional(readOnly = true)
    public List<CompanySearchResponse> search(User user, String query) {
        return searchCatalog(query).stream()
                .map(company -> new CompanySearchResponse(
                        company.getId(),
                        company.getDisplayName(),
                        company.getAtsPlatform(),
                        company.getBoardToken(),
                        watchedCompanyRepository.existsByUserAndCompany(user, company)))
                .toList();
    }

    /**
     * @throws SafeUrlFetcher.UnsafeUrlException in URL mode, when the input is
     *         not a link at all, or is a URL Jobx refuses to request (a non-HTTP
     *         scheme, a non-public address). The controller turns that into a
     *         400, because it is the one failure the user can actually act on.
     */
    // Deliberately NOT @Transactional. Every strategy below reaches the
    // network — a careers-page fetch, a 9s probe budget, a preview call per
    // candidate — and a transaction here would hold one of the ten pool
    // connections for all of it, which is what stalled every other request
    // (BUG_REPORT #6). The repository calls are independent short reads; they
    // do not need one consistent snapshot, so each runs on its own.
    public ResolveResponse resolve(User user, ResolveMode mode, String query) {
        String trimmed = query == null ? "" : query.trim();
        if (trimmed.isEmpty()) {
            return new ResolveResponse(List.of(), null);
        }
        return mode == ResolveMode.URL
                ? resolveByUrl(user, trimmed)
                : resolveByName(user, trimmed);
    }

    /**
     * Catalog, then probing. Never fetches a page and never parses the input as
     * a link: someone who chose "Company name" and typed "razorpay.com" meant the
     * company, and slug derivation already turns a host into its domain label.
     */
    private ResolveResponse resolveByName(User user, String name) {
        // 1. CATALOG — a board someone already proved real.
        List<ResolvedBoardResponse> catalog = resolveFromCatalog(user, name);
        if (!catalog.isEmpty()) {
            return new ResolveResponse(catalog, null);
        }

        // 2. PROBE — guess the slug, then make the ATS prove it.
        return probe(user, name, null);
    }

    /**
     * Parse, sniff, probe. The catalog is skipped: a pasted link names one
     * specific board or page, and a fuzzy name match against it could only
     * offer something less specific than what the user gave.
     */
    private ResolveResponse resolveByUrl(User user, String url) {
        if (!looksLikeUrl(url)) {
            throw new SafeUrlFetcher.UnsafeUrlException(
                    "Enter a careers page link, like razorpay.com/careers");
        }

        // 1. URL — the user pasted the ATS link itself.
        Optional<BoardRef> direct = AtsUrlParser.parse(url);
        if (direct.isPresent()) {
            if (fetcherRegistry.getFetcher(direct.get().platform()).isEmpty()) {
                // A board on a platform Jobx recognises but can't watch yet
                // (Workday before its fetcher ships, say). Sniffing the ATS page
                // or probing other platforms can't change that, so say so now
                // and name the platform.
                return new ResolveResponse(List.of(), direct.get().platform());
            }
            Optional<ResolvedBoardResponse> confirmed =
                    previewCandidate(user, direct.get(), Source.URL, null);
            if (confirmed.isPresent()) {
                return new ResolveResponse(List.of(confirmed.get()), null);
            }
            // A parsed-but-dead token falls through: the link may be stale, and
            // the other strategies can still find where the company moved to.
            log.debug("Parsed {} board '{}' from the input but it has no live roles",
                    direct.get().platform(), direct.get().token());
        }

        // 2. SNIFF — fetch the careers page and read the board off it.
        AtsPlatform platformHint = null;
        Optional<SafeUrlFetcher.FetchedPage> page = safeUrlFetcher.fetchPage(url);
        List<SafeUrlFetcher.FetchedPage> hops = List.of();
        BrowserRenderer.Rendered rendered = null;
        boolean renderTried = false;
        if (page.isPresent()) {
            SniffResult sniffed = sniff(user, page.get().body());
            if (!sniffed.candidates().isEmpty()) {
                return new ResolveResponse(sniffed.candidates(), null);
            }
            platformHint = sniffed.platformHint();

            // 2b. ONE HOP — a landing page whose board sits behind an "Open
            // roles" link. At most a few same-site links, never further than
            // one hop; the first followed page that yields a board wins, in
            // link order. The landing page's own hint outranks theirs.
            hops = careersLinkFollower.follow(page.get());
            for (SafeUrlFetcher.FetchedPage next : hops) {
                SniffResult hop = sniff(user, next.body());
                if (!hop.candidates().isEmpty()) {
                    return new ResolveResponse(hop.candidates(), null);
                }
                if (platformHint == null) {
                    platformHint = hop.platformHint();
                }
            }

            // 2c. RENDERED SNIFF (PR E2) — a page that builds itself in
            // JavaScript may load its ATS board link only in the browser (the
            // Atlan/FamPay case). Only for pages that look JS-driven: a render
            // costs a Chromium page load while the user waits.
            if (looksJsDriven(page.get())) {
                renderTried = true;
                rendered = customCrawler.render(page.get().finalUri(), BrowserRenderer.Lane.INTERACTIVE).orElse(null);
                if (rendered != null) {
                    SniffResult renderedSniff = sniff(user, rendered.html());
                    if (!renderedSniff.candidates().isEmpty()) {
                        return new ResolveResponse(renderedSniff.candidates(), null);
                    }
                    if (platformHint == null) {
                        platformHint = renderedSniff.platformHint();
                    }
                }
            }
        }

        // 3. PROBE — on the domain label, narrowed by the hint if the page gave one.
        ResolveResponse probed = probe(user, url, platformHint);
        if (!probed.isEmpty() || page.isEmpty()) {
            return probed;
        }

        // 4. CRAWL (PR E) — no native board anywhere, so read the jobs off the
        // company's own page. Last on purpose: a native API always beats
        // crawling.
        return crawl(user, page.get(), hops, rendered, renderTried, platformHint);
    }

    /**
     * The last resort: the pasted page itself (static, then rendered), then the
     * one-hop careers pages already fetched above. The first page with jobs
     * becomes a CUSTOM candidate whose token is that page's canonical URL. The
     * pasted page saying "no open roles" is offered too, as an empty board:
     * the user named this page as the company's careers page, and it says so.
     *
     * {@code renderTried} with a null {@code rendered} means the rendered SNIFF
     * already asked the browser for this page and got nothing (timeout, crash,
     * refusal). Asking again would make the user wait a second
     * {@code interactive-wait-ms} for what is very likely the same answer, so
     * the landing page is then judged on its static HTML alone.
     */
    private ResolveResponse crawl(User user, SafeUrlFetcher.FetchedPage landing,
                                  List<SafeUrlFetcher.FetchedPage> hops,
                                  BrowserRenderer.Rendered rendered, boolean renderTried,
                                  AtsPlatform platformHint) {
        CustomCrawler.Outcome landingOutcome = renderTried && rendered == null
                ? customCrawler.discoverStatic(landing)
                : customCrawler.discover(landing, rendered, BrowserRenderer.Lane.INTERACTIVE);
        if (landingOutcome.status() == CustomCrawler.Status.JOBS) {
            return new ResolveResponse(List.of(crawlCandidate(user, landingOutcome)), platformHint);
        }
        for (SafeUrlFetcher.FetchedPage hop : hops) {
            // Static only: a render per followed link would multiply the wait.
            CustomCrawler.Outcome hopOutcome = customCrawler.discoverStatic(hop);
            if (hopOutcome.status() == CustomCrawler.Status.JOBS) {
                return new ResolveResponse(List.of(crawlCandidate(user, hopOutcome)), platformHint);
            }
        }
        if (landingOutcome.status() == CustomCrawler.Status.NO_OPENINGS) {
            return new ResolveResponse(List.of(crawlCandidate(user, landingOutcome)), platformHint);
        }
        String blocked = switch (landingOutcome.status()) {
            case BOT_PROTECTED, ROBOTS_DISALLOWED -> landingOutcome.status().name();
            default -> null;
        };
        log.debug("Crawl of {} found nothing: {}", landing.finalUri(), landingOutcome.describe());
        return new ResolveResponse(List.of(), platformHint, blocked);
    }

    private ResolvedBoardResponse crawlCandidate(User user, CustomCrawler.Outcome outcome) {
        String token = outcome.canonicalUrl();
        BoardPreview preview = new BoardPreview(outcome.siteName(), outcome.jobs().size(),
                outcome.jobs().stream().limit(BoardPreview.SAMPLE_SIZE).map(ExtractedJob::title).toList());
        return toResponse(user, new BoardRef(AtsPlatform.CUSTOM, token), preview, Source.CRAWL,
                SlugCandidates.hostOf(token));
    }

    private boolean looksJsDriven(SafeUrlFetcher.FetchedPage page) {
        if (!customCrawler.canRender()) {
            return false;
        }
        return PageSignals.looksJsDriven(Jsoup.parse(page.body(), page.finalUri().toString()));
    }

    /** What one careers page yielded: confirmed boards, or failing that a hint. */
    private record SniffResult(List<ResolvedBoardResponse> candidates, AtsPlatform platformHint) {
    }

    /**
     * Reads ATS boards out of a page's HTML and confirms each against its ATS.
     *
     * With no usable board, the page may still have named the platform. A board
     * link on a platform we can't watch yet is the strongest evidence; failing
     * that, a bare host mention — Atlan's only mentions Ashby in a CSP header.
     * Worth a great deal: it narrows the probe to one platform.
     */
    private SniffResult sniff(User user, String html) {
        List<ResolvedBoardResponse> sniffed = new ArrayList<>();
        AtsPlatform unwatchable = null;
        for (BoardRef ref : AtsUrlParser.findAll(html)) {
            if (sniffed.size() >= maxSniffedBoards) {
                break;
            }
            if (fetcherRegistry.getFetcher(ref.platform()).isEmpty()) {
                if (unwatchable == null) {
                    unwatchable = ref.platform();
                }
                continue;
            }
            previewCandidate(user, ref, Source.SNIFF, null).ifPresent(sniffed::add);
        }
        if (!sniffed.isEmpty()) {
            return new SniffResult(sniffed, null);
        }
        AtsPlatform hint = unwatchable != null
                ? unwatchable
                : AtsUrlParser.platformHint(html).orElse(null);
        return new SniffResult(List.of(), hint);
    }

    /**
     * Guess the slug, then make the ATS prove it. A hint for a platform whose
     * tokens can't be guessed (Workday's tenant/wdN/site) names the platform but
     * rules probing out entirely. Nothing found is an honest empty answer, with
     * the hint if there is one.
     */
    private ResolveResponse probe(User user, String query, AtsPlatform platformHint) {
        List<String> tokens = platformHint == null || PROBEABLE.contains(platformHint)
                ? SlugCandidates.from(query, maxSlugCandidates)
                : List.of();
        if (!tokens.isEmpty()) {
            List<AtsPlatform> platforms = platformHint == null ? PROBEABLE : List.of(platformHint);
            List<ResolvedBoardResponse> probed = boardProbe.probe(platforms, tokens).stream()
                    .map(hit -> toResponse(user, hit.ref(), hit.preview(), Source.PROBE, null))
                    .toList();
            if (!probed.isEmpty()) {
                return new ResolveResponse(probed, platformHint);
            }
        }
        return new ResolveResponse(List.of(), platformHint);
    }

    /**
     * Catalog hits, ranked. A FAILED board sinks to the bottom rather than being
     * hidden: it may simply be having a bad day, but it must never outrank a
     * healthy board with a similar name.
     */
    private List<Company> searchCatalog(String query) {
        String trimmed = query == null ? "" : query.trim();
        if (trimmed.length() < 2) {
            return List.of();
        }
        List<Company> found = companyRepository.searchByNameOrToken(
                escapeLike(trimmed), PageRequest.of(0, catalogPageSize * 3));

        String lower = trimmed.toLowerCase(Locale.ROOT);
        return found.stream()
                .sorted(Comparator
                        .comparing((Company c) -> c.getLastFetchStatus() == Company.FetchStatus.FAILED)
                        .thenComparing(c -> !c.getDisplayName().toLowerCase(Locale.ROOT).startsWith(lower))
                        .thenComparing(Company::getDisplayName, String.CASE_INSENSITIVE_ORDER))
                .limit(catalogPageSize)
                .toList();
    }

    /**
     * Makes typed text match literally inside the catalog LIKE: without this a
     * bare "%" returns the whole companies table and "_" matches any character.
     * The escape character is escaped first so it can't pair with what follows.
     */
    static String escapeLike(String text) {
        return text.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    /**
     * Catalog candidates prefer stored jobs as their evidence: the board has
     * already been fetched, so its real titles are in Postgres and no ATS call
     * is needed to show them.
     *
     * When there are none, we ask the board itself. A catalog row with no stored
     * jobs is the normal state for a seeded entry and for any board whose
     * watchers have all left, and offering one with "0 open roles" and no titles
     * would be the one thing this whole flow exists to avoid: a candidate with
     * nothing behind it. Falling back to a live preview costs a single request on
     * a path the user has explicitly asked for.
     */
    private List<ResolvedBoardResponse> resolveFromCatalog(User user, String query) {
        List<ResolvedBoardResponse> results = new ArrayList<>();
        for (Company company : searchCatalog(query)) {
            catalogCandidate(user, company).ifPresent(results::add);
        }
        return results;
    }

    /**
     * The evidence for one board picked straight from the typeahead. The pick
     * already names the exact board, so this skips the name search entirely —
     * resolving by name again could return a different board, or several.
     *
     * Empty for an unknown id, and for a board with no stored jobs and no live
     * roles: a catalog row whose company has since moved ATS looks exactly like
     * that, and the caller should fall back to a full resolve rather than offer
     * "0 open roles".
     */
    // Not @Transactional, for the same reason as resolve above: when the board
    // has no stored jobs, catalogCandidate falls back to a live ATS preview.
    public Optional<ResolvedBoardResponse> previewCatalog(User user, UUID companyId) {
        return companyRepository.findById(companyId)
                .flatMap(company -> catalogCandidate(user, company));
    }

    /** Stored jobs when the board has any, otherwise one live preview call. */
    private Optional<ResolvedBoardResponse> catalogCandidate(User user, Company company) {
        long stored = jobRepository.countByCompany(company);
        if (stored > 0) {
            return Optional.of(new ResolvedBoardResponse(
                    Source.CATALOG.name(),
                    company.getAtsPlatform(),
                    company.getBoardToken(),
                    company.getDisplayName(),
                    AtsUrlParser.boardUrl(company.getAtsPlatform(), company.getBoardToken()),
                    (int) stored,
                    jobRepository.findTitlesByCompany(
                            company, PageRequest.of(0, BoardPreview.SAMPLE_SIZE)),
                    watchedCompanyRepository.existsByUserAndCompany(user, company)));
        }

        BoardRef ref = new BoardRef(company.getAtsPlatform(), company.getBoardToken());
        return previewCandidate(user, ref, Source.CATALOG, company.getDisplayName());
    }

    /**
     * Turns a claimed board into a confirmed one by asking the ATS for it.
     * Empty when the board does not exist, cannot be read, or has no live roles
     * — the last of which is the case that matters, because two platforms answer
     * a token that was never theirs with a cheerful empty 200.
     *
     * One exception to "no live roles": see {@link #acceptsEmptyBoard}.
     */
    private Optional<ResolvedBoardResponse> previewCandidate(User user, BoardRef ref,
                                                             Source source, String fallbackName) {
        Optional<AtsFetcher> fetcher = fetcherRegistry.getFetcher(ref.platform());
        if (fetcher.isEmpty()) {
            return Optional.empty();
        }

        Company probe = new Company();
        probe.setAtsPlatform(ref.platform());
        probe.setBoardToken(ref.token());
        probe.setDisplayName(ref.token());

        try {
            BoardPreview preview = fetcher.get().previewBoard(probe);
            if (preview.jobCount() <= 0 && !acceptsEmptyBoard(source, fetcher.get())) {
                return Optional.empty();
            }
            return Optional.of(toResponse(user, ref, preview, source, fallbackName));
        } catch (Exception e) {
            log.debug("No {} board at '{}': {}", ref.platform(), ref.token(), e.toString());
            return Optional.empty();
        }
    }

    /**
     * A board with zero open roles is offered only when both of these hold:
     *
     *  - the token came from the user's own link (URL) or the company's own
     *    careers page (SNIFF), so it names <em>this</em> company. A PROBE or
     *    CATALOG token is a guess or a name match, and a guessed slug that
     *    exists but is empty may belong to a different company. Live roles are
     *    the only evidence a human can check against there.
     *  - the platform 404s an unknown token, so the successful empty preview
     *    proves the board exists. On Workable and SmartRecruiters an empty 200
     *    says nothing.
     */
    static boolean acceptsEmptyBoard(Source source, AtsFetcher fetcher) {
        return (source == Source.URL || source == Source.SNIFF)
                && fetcher.distinguishesMissingBoard();
    }

    /**
     * Display name, best available first: what the board calls itself, then the
     * name Jobx already stores for it, then the domain label or what the user
     * typed. Only Workable and SmartRecruiters name the company in a list
     * response; the other three carry no company name at all.
     */
    private ResolvedBoardResponse toResponse(User user, BoardRef ref, BoardPreview preview,
                                             Source source, String fallbackName) {
        Optional<Company> known = companyRepository
                .findByPlatformAndTokenIgnoreCase(ref.platform(), ref.token());

        String name = preview.displayName();
        if (name == null || name.isBlank()) {
            name = known.map(Company::getDisplayName).orElse(null);
        }
        if (name == null || name.isBlank()) {
            name = fallbackName != null && !fallbackName.isBlank() ? fallbackName : ref.token();
        }

        boolean watched = known
                .map(company -> watchedCompanyRepository.existsByUserAndCompany(user, company))
                .orElse(false);

        return new ResolvedBoardResponse(
                source.name(),
                ref.platform(),
                ref.token(),
                name,
                AtsUrlParser.boardUrl(ref.platform(), ref.token()),
                preview.jobCount(),
                preview.sampleTitles(),
                watched);
    }

    /**
     * Whether URL-mode input is a link at all. A name is a name even with a dot
     * in it; a host is a host. The frontend mirrors this rule client-side.
     *
     * An explicit {@code scheme://} counts too, even a scheme we will not fetch.
     * Somebody who pastes {@code file:///etc/passwd} has unambiguously given us a
     * URL, and telling them plainly that only http and https links are checked is
     * a better answer than quietly treating it as a company name and reporting
     * that no board was found.
     */
    private boolean looksLikeUrl(String query) {
        return SlugCandidates.hostOf(query) != null
                || query.matches("(?i)^[a-z][a-z0-9+.-]*://.*");
    }

}
