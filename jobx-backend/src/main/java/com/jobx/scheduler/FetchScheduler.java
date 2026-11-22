package com.jobx.scheduler;

import com.jobx.entity.Company;
import com.jobx.entity.ExpiredJob;
import com.jobx.entity.Job;
import com.jobx.entity.User;
import com.jobx.fetcher.AtsFetcher;
import com.jobx.fetcher.FetchFilter;
import com.jobx.fetcher.FetcherRegistry;
import com.jobx.repository.CompanyRepository;
import com.jobx.repository.ExpiredJobRepository;
import com.jobx.repository.JobRepository;
import com.jobx.repository.StoredJobRef;
import com.jobx.resolve.BoardRedetector;
import com.jobx.scorer.IndiaLocationFilter;
import com.jobx.service.MatchingMetrics;
import com.jobx.service.MatchingService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Core polling loop — the engine of Jobx Discovery.
 *
 * Every 30 minutes:
 *   1. Load all companies with at least one ACTIVE watcher — since V4 a board
 *      is fetched ONCE per cycle no matter how many users watch it (pre-V4 it
 *      was fetched once per watch row, storing N duplicate copies of every job)
 *   2. Route each to the correct fetcher, telling it which postings are already
 *      known (stored or tombstoned) and how old is too old
 *   3. For each new job (not seen before by external_id, not past the TTL):
 *      a. India-only (2026-11-22): a posting IndiaLocationFilter places
 *         outside India is tombstoned (NON_INDIA) instead of stored, so it
 *         never reaches a feed and isn't paid for again next cycle. A posting
 *         whose location can't be placed is kept.
 *      b. Save the Job — one shared row per posting
 *      c. MatchingService scores it for every ACTIVE watcher of the company
 *   4. (V16, audit P1) For each STORED job the fetch returned again: compare
 *      its content fingerprint; if it changed, update the stored row in place
 *      (same id, firstSeenAt and TTL clock) and reconcile its matches, so a
 *      changed title, description, location or experience reaches the feed
 *      without a duplicate job or match. A stored job whose refreshed
 *      location is now outside India is removed the way the TTL sweep
 *      removes one (JobRetentionSweeper.removeBatch, reason NON_INDIA).
 */
@Component
@Slf4j
public class FetchScheduler {

    /** Max chars of last_fetch_error kept — a summary for operators, never a stack trace. */
    private static final int MAX_ERROR_LENGTH = 500;

    private final CompanyRepository companyRepository;
    private final JobRepository jobRepository;
    private final ExpiredJobRepository expiredJobRepository;
    private final FetcherRegistry fetcherRegistry;
    private final MatchingService matchingService;
    private final BoardRedetector boardRedetector;
    /** Own proxy, so fetchCompany's writes get real transactions of their own. */
    private final ObjectProvider<FetchScheduler> self;
    /** Same property JobRetentionSweeper reads, so the two can never disagree. */
    private final int ttlDays;
    /**
     * Stored postings re-read per board per cycle on detail-call fetchers
     * (FetchFilter.refreshableIds). Ten per 30-minute cycle re-reads a
     * 2,880-posting board within its six-day life.
     */
    private final int refreshPerBoard;
    private final MatchingMetrics metrics;
    /**
     * Removes stored jobs that moved out of India. Null only in tests built
     * with the short constructors, which never take that path.
     */
    private final JobRetentionSweeper retentionSweeper;
    /**
     * Companies with a fetch running right now — the per-board lock. JVM-local
     * on purpose: a Postgres advisory lock would have to hold a pool connection
     * across the outbound fetch, which is exactly BUG_REPORT #6. The app is
     * single-instance (RateLimitFilter makes the same assumption); running more
     * than one instance would need a distributed lock here.
     */
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();
    /**
     * The cycle-level lock: at most one full cycle at a time, whether it was
     * started by the timer or by POST /admin/fetch. Same JVM-local reasoning as
     * inFlight above. Without it an admin trigger landing mid-cycle would walk
     * every board a second time, each one bouncing off inFlight as "already
     * being fetched" or — worse — re-fetching boards the first cycle had just
     * finished.
     */
    private final AtomicBoolean cycleRunning = new AtomicBoolean();
    /**
     * Where a manually started cycle runs. A fresh thread per cycle is fine
     * because cycleRunning caps it at one. Package-private so tests can run
     * the cycle inline or hold it.
     */
    Executor manualCycleExecutor = task -> new Thread(task, "manual-fetch-cycle").start();
    /**
     * When the last cycle ran to the end, for FetchSchedulerHealthIndicator.
     * In memory on purpose: after a restart the indicator's grace period covers
     * the gap until the first cycle completes.
     */
    private final AtomicReference<Instant> lastCompletedAt = new AtomicReference<>();

    public FetchScheduler(CompanyRepository companyRepository,
                          JobRepository jobRepository,
                          ExpiredJobRepository expiredJobRepository,
                          FetcherRegistry fetcherRegistry,
                          MatchingService matchingService,
                          BoardRedetector boardRedetector,
                          ObjectProvider<FetchScheduler> self,
                          int ttlDays) {
        this(companyRepository, jobRepository, expiredJobRepository, fetcherRegistry, matchingService,
                boardRedetector, self, ttlDays, 10, MatchingMetrics.noop(), null);
    }

    public FetchScheduler(CompanyRepository companyRepository,
                          JobRepository jobRepository,
                          ExpiredJobRepository expiredJobRepository,
                          FetcherRegistry fetcherRegistry,
                          MatchingService matchingService,
                          BoardRedetector boardRedetector,
                          ObjectProvider<FetchScheduler> self,
                          int ttlDays,
                          int refreshPerBoard,
                          MatchingMetrics metrics) {
        this(companyRepository, jobRepository, expiredJobRepository, fetcherRegistry, matchingService,
                boardRedetector, self, ttlDays, refreshPerBoard, metrics, null);
    }

    @Autowired
    public FetchScheduler(CompanyRepository companyRepository,
                          JobRepository jobRepository,
                          ExpiredJobRepository expiredJobRepository,
                          FetcherRegistry fetcherRegistry,
                          MatchingService matchingService,
                          BoardRedetector boardRedetector,
                          ObjectProvider<FetchScheduler> self,
                          @Value("${jobx.retention.job-ttl-days:6}") int ttlDays,
                          @Value("${jobx.fetch.refresh-per-board:10}") int refreshPerBoard,
                          MatchingMetrics metrics,
                          JobRetentionSweeper retentionSweeper) {
        this.retentionSweeper = retentionSweeper;
        this.refreshPerBoard = refreshPerBoard;
        this.metrics = metrics;
        this.companyRepository = companyRepository;
        this.jobRepository = jobRepository;
        this.expiredJobRepository = expiredJobRepository;
        this.fetcherRegistry = fetcherRegistry;
        this.matchingService = matchingService;
        this.boardRedetector = boardRedetector;
        this.self = self;
        this.ttlDays = ttlDays;
    }

    /**
     * Outcome of one company fetch — feeds the manual "Check now" endpoint's
     * user feedback ("Checked just now; 3 new matches" / "No new roles").
     * newMatchesForOwner counts only matches created for the requesting user,
     * not for other users watching the same board.
     *
     * failed distinguishes "the board had nothing new" from "we could not reach
     * the board" — without it both look like newJobs == 0.
     *
     * inProgress means this call did nothing because another fetch of the same
     * board (the cycle, or another watcher's "Check now") was already running.
     * That fetch stores and scores for every ACTIVE watcher, so the caller loses
     * nothing by not running a second one.
     */
    public record FetchResult(int newJobs, int newMatchesForOwner, boolean failed, boolean inProgress) {
        public static final FetchResult EMPTY = new FetchResult(0, 0, false, false);

        public static FetchResult success(int newJobs, int newMatchesForOwner) {
            return new FetchResult(newJobs, newMatchesForOwner, false, false);
        }

        public static FetchResult failure() {
            return new FetchResult(0, 0, true, false);
        }

        public static FetchResult alreadyRunning() {
            return new FetchResult(0, 0, false, true);
        }
    }

    /**
     * Deliberately NOT @Transactional: each company's writes commit on their own
     * (see fetchCompany below), so a failure partway through one company can't
     * roll back the companies already processed, and a long cycle doesn't hold a
     * single DB connection open across every outbound ATS call.
     */
    @Scheduled(fixedDelayString = "${jobx.fetch.interval-ms:1800000}") // 30min default
    public void fetchAllCompanies() {
        if (!cycleRunning.compareAndSet(false, true)) {
            log.info("Fetch cycle already running — skipping this one");
            return;
        }
        try {
            runCycle();
        } finally {
            cycleRunning.set(false);
        }
    }

    /**
     * Start a full cycle in the background, for POST /admin/fetch: the caller
     * gets an answer now instead of waiting out every board.
     *
     * The lock is taken HERE, on the caller's thread, so the answer is honest —
     * true means a cycle really is starting, false means one (scheduled or
     * manual) is already running and nothing was started.
     */
    public boolean startCycleInBackground() {
        if (!cycleRunning.compareAndSet(false, true)) {
            return false;
        }
        try {
            manualCycleExecutor.execute(() -> {
                try {
                    runCycle();
                } catch (Exception e) {
                    // Nobody is waiting on this thread, so log it or lose it.
                    log.error("Manual fetch cycle failed", e);
                } finally {
                    cycleRunning.set(false);
                }
            });
        } catch (RuntimeException | Error e) {
            // The task never started, so its finally never will either.
            cycleRunning.set(false);
            throw e;
        }
        log.info("Manual fetch cycle started");
        return true;
    }

    /** True while a full cycle (scheduled or manual) is running. */
    public boolean isCycleRunning() {
        return cycleRunning.get();
    }

    /** When the last fetch cycle completed, empty until the first one has. */
    public Optional<Instant> lastCompletedAt() {
        return Optional.ofNullable(lastCompletedAt.get());
    }

    private void runCycle() {
        List<Company> companies = companyRepository.findAllWithActiveWatchers();

        log.info("Fetch cycle starting — {} companies with active watchers", companies.size());

        for (Company company : companies) {
            try {
                // fetchCompany is not transactional itself — its writes are — so
                // the per-company isolation this loop needs comes from that split
                // rather than from a proxy hop. A direct call is correct here.
                fetchCompany(company, null);
            } catch (Exception e) {
                // Belt-and-braces: fetchCompany already converts board failures
                // into FAILED health. This catches anything else (a DB error mid
                // company) so the remaining companies still get their turn —
                // "a fetch error for one company never stops the next".
                log.error("Fetch cycle: {} failed, continuing with the rest",
                        company.getDisplayName(), e);
            }
        }

        // PR D: boards that have been failing for a while get a look at where
        // the company's careers page points now. Proposals only; capped per
        // cycle, and never allowed to fail the cycle.
        try {
            int checked = boardRedetector.redetectDue(companies);
            if (checked > 0) {
                log.info("Redetect: checked {} board(s)", checked);
            }
        } catch (Exception e) {
            log.error("Redetect pass failed", e);
        }

        log.info("Fetch cycle complete");
        // Only a cycle that got to the end counts — scheduled or manual. One
        // that died early (the company query threw, say) skips this, so a
        // scheduler that keeps dying ages into DOWN instead of looking busy.
        // Only a cycle that got to the end counts, scheduled or manual. One that
        // died early (the company query threw, say) skips this, so a scheduler
        // that keeps dying ages into DOWN instead of looking busy.
        lastCompletedAt.set(Instant.now());
    }

    /**
     * Fetch one company now — shared by the scheduled cycle above and the
     * manual POST /watchlist/{id}/fetch endpoint (same dedup + scoring flow).
     *
     * Deliberately NOT @Transactional. A board fetch is outbound HTTP, and on
     * Workable or SmartRecruiters it pays a detail call per posting, so a
     * transaction spanning it held one of the ten pool connections for minutes
     * at a time — BUG_REPORT #6. Instead the dedup sets are two plain reads, the
     * fetch itself holds nothing, and every write lands in one short transaction
     * below. Those go through the proxy: self-invocation would skip
     * @Transactional, the same trap fetchAllCompanies documents.
     *
     * @param requester the user behind a manual "Check now", so the result can
     *                  count THEIR new matches; null from the scheduled cycle.
     */
    public FetchResult fetchCompany(Company company, User requester) {
        // One fetch per board at a time (BUG_REPORT #11). Without this, "Check
        // now" landing mid-cycle — or two watchers clicking together — ran two
        // fetches off the same pre-fetch dedup set; the loser tripped
        // UNIQUE (company_id, external_id) and rolled back its whole board.
        // A try-lock, not a wait: the running fetch already stores and scores
        // for every ACTIVE watcher, so a second one would only repeat it.
        if (!inFlight.add(company.getId())) {
            log.info("{} is already being fetched — skipping", company.getDisplayName());
            return FetchResult.alreadyRunning();
        }
        try {
            return fetchLocked(company, requester);
        } finally {
            inFlight.remove(company.getId());
        }
    }

    private FetchResult fetchLocked(Company company, User requester) {
        Optional<AtsFetcher> fetcher = fetcherRegistry.getFetcher(company.getAtsPlatform());

        if (fetcher.isEmpty()) {
            log.warn("No fetcher for {} ({})", company.getDisplayName(), company.getAtsPlatform());
            return self.getObject().markFailed(company,
                    "no fetcher for platform " + company.getAtsPlatform());
        }

        // Everything this board already has, loaded BEFORE the fetch and handed
        // to the fetcher. Two things live in it:
        //  - stored jobs, the ordinary dedup;
        //  - tombstones (V5): postings we dropped on age. Boards keep stale
        //    postings listed long after they stop being worth applying to, so
        //    without these the retention sweep and this loop would fight —
        //    deleted each night, re-added as "new" each morning, forever.
        // It has to reach the fetcher, not just this loop: Workable and
        // SmartRecruiters pay a detail call per posting, and filtering only
        // after they return cost one call per tombstoned posting every cycle.
        // Two set queries per board rather than one existsBy per posting — a
        // board the size of Bosch is thousands of postings.
        List<StoredJobRef> stored = jobRepository.findStoredRefsByCompany(company);
        Set<String> known = stored.stream().map(StoredJobRef::externalId).collect(Collectors.toCollection(HashSet::new));
        known.addAll(expiredJobRepository.findExternalIdsByCompany(company));
        // Since V16 a stored posting isn't skipped forever (audit P1). Which
        // ones are fetched again depends on what a re-read costs: nothing for
        // list-only fetchers, a detail call each for the rest.
        Set<String> refreshable = fetcher.get().refreshesAllStored()
                ? stored.stream().map(StoredJobRef::externalId).collect(Collectors.toSet())
                : refreshBudget(stored, refreshPerBoard);
        FetchFilter filter = new FetchFilter(known, Instant.now().minus(Duration.ofDays(ttlDays)), refreshable);

        List<Job> fetchedJobs;
        try {
            fetchedJobs = fetcher.get().fetch(company, filter);
        } catch (Exception e) {
            // The board is unreachable or unintelligible. Record it as FAILED and
            // return normally: nothing has been written yet, so there is no
            // half-done work to undo, and the caller/cycle carries on.
            log.error("Fetch failed for {} ({}): {}",
                    company.getDisplayName(), company.getAtsPlatform(), e.getMessage(), e);
            return self.getObject().markFailed(company, summarize(e));
        }

        return self.getObject().persistFetched(company, requester, filter, fetchedJobs);
    }

    /**
     * Everything the fetch produced, in one short transaction: the new jobs,
     * their matches and the health stamp commit together or not at all —
     * exactly as they did when the fetch itself was still inside it.
     */
    @Transactional
    public FetchResult persistFetched(Company company, User requester,
                                      FetchFilter filter, List<Job> fetchedJobs) {
        // Re-read stored postings now that the fetch is done. The set was taken
        // before it, and a Workable board's detail calls can take seconds. The
        // per-board lock in fetchCompany keeps a second fetch of this board out
        // of this JVM (BUG_REPORT #11); this re-read is the cheap fallback for
        // anything the lock can't see, so a row stored meanwhile is refreshed
        // instead of tripping UNIQUE (company_id, external_id) and rolling back
        // this whole board. One query, not one per posting. Tombstones only
        // change in the daily sweep, so the pre-fetch set stays valid for them.
        Map<String, StoredJobRef> stored = new HashMap<>();
        for (StoredJobRef ref : jobRepository.findStoredRefsByCompany(company)) {
            stored.put(ref.externalId(), ref);
        }
        Set<String> knownBeforeFetch = filter.knownIds();
        Instant now = Instant.now();

        List<Job> newJobs = new ArrayList<>();
        List<Job> changedJobs = new ArrayList<>();
        List<UUID> unchangedIds = new ArrayList<>();
        Map<UUID, Job> differing = new java.util.LinkedHashMap<>();
        List<UUID> movedAbroad = new ArrayList<>();
        List<ExpiredJob> nonIndia = new ArrayList<>();
        int unknownLocation = 0;
        Set<String> seenThisFetch = new HashSet<>();
        int refreshed = 0;

        for (Job job : fetchedJobs) {
            String externalId = job.getExternalId();
            // A board can list one posting twice (Workable's duplicate
            // shortcodes); the first copy wins.
            if (externalId == null || !seenThisFetch.add(externalId)) {
                continue;
            }
            job.applyNormalizedLocation();
            job.setContentHash(job.computeContentHash());

            StoredJobRef ref = stored.get(externalId);
            if (ref != null) {
                // Known posting, fetched again: refresh it if it changed.
                if (job.getContentHash().equals(ref.contentHash())) {
                    unchangedIds.add(ref.id());
                } else if (!IndiaLocationFilter.classify(job).keep()) {
                    // The employer moved it out of India (or it predates the
                    // filter and its hash moved): it leaves the feed the way
                    // an expired job does.
                    movedAbroad.add(ref.id());
                } else {
                    // Loaded in one batch below. A pre-V16 row (null hash)
                    // lands here once, to get its fingerprint and location.
                    differing.put(ref.id(), job);
                }
                continue;
            }

            // Tombstoned (or stored before the fetch and swept since): never re-added.
            if (knownBeforeFetch.contains(externalId)) {
                continue;
            }

            // Already past the TTL. Without this a newly added board ingests
            // every stale posting it still lists, scores each as "New", and the
            // sweep deletes them all within a day.
            if (filter.isTooOld(job.getPlatformPostedAt())) {
                continue;
            }

            // India-only. Tombstoned rather than skipped, so the next cycle
            // doesn't treat it as new (and pay a detail call) all over again.
            IndiaLocationFilter.Verdict verdict = IndiaLocationFilter.classify(job);
            if (!verdict.keep()) {
                nonIndia.add(nonIndiaTombstone(company, job, now));
                continue;
            }
            if (verdict == IndiaLocationFilter.Verdict.UNKNOWN) {
                unknownLocation++;
            }

            // New job — save it (once, shared by all watchers)
            job.setLastCheckedAt(now);
            newJobs.add(jobRepository.save(job));
        }

        if (!differing.isEmpty()) {
            // One query for every differing row, not one per posting: the first
            // cycle after V16 sees every stored posting here (no hash yet).
            for (Job current : jobRepository.findAllById(differing.keySet())) {
                Job fresh = differing.get(current.getId());
                String oldTitle = current.getTitle();
                String oldApplyUrl = current.getApplyUrl();
                boolean scoringChanged = current.refreshFrom(fresh);
                current.setLastCheckedAt(now);
                if (scoringChanged) {
                    // Only a real scoring change dates existing scores (stale flag).
                    current.setLastChangedAt(now);
                    changedJobs.add(current);
                }
                jobRepository.save(current);
                if (!java.util.Objects.equals(oldTitle, current.getTitle())
                        || !java.util.Objects.equals(oldApplyUrl, current.getApplyUrl())) {
                    matchingService.refreshDenormalizedFields(current);
                }
                refreshed++;
            }
            // A row missing from the result was swept between the two reads;
            // its tombstone keeps it out next cycle.
        }
        if (!unchangedIds.isEmpty()) {
            jobRepository.markChecked(unchangedIds, now);
        }
        if (!nonIndia.isEmpty()) {
            expiredJobRepository.saveAll(nonIndia);
        }
        int removedAbroad = 0;
        if (!movedAbroad.isEmpty()) {
            if (retentionSweeper == null) {
                throw new IllegalStateException("FetchScheduler built without a JobRetentionSweeper");
            }
            List<Job> abroad = jobRepository.findAllById(movedAbroad);
            if (!abroad.isEmpty()) {
                retentionSweeper.removeBatch(abroad, ExpiredJob.Reason.NON_INDIA);
                removedAbroad = abroad.size();
            }
        }
        int newCount = newJobs.size();
        int requesterMatches = newJobs.isEmpty() ? 0 : matchingService.scoreNewJobs(company, newJobs, requester);
        MatchingService.RescoreResult reconciled = changedJobs.isEmpty()
                ? MatchingService.RescoreResult.NONE
                : matchingService.reconcileChangedJobs(company, changedJobs);

        metrics.fetched("new", newCount);
        metrics.fetched("refreshed", refreshed);
        metrics.fetched("unchanged", unchangedIds.size());
        metrics.fetched("dropped_non_india", nonIndia.size());
        metrics.fetched("unknown_location", unknownLocation);
        metrics.fetched("removed_non_india", removedAbroad);

        // Update last fetched timestamp (also the manual-fetch cooldown anchor,
        // now shared by every watcher of the board)
        company.setLastFetchedAt(Instant.now());
        company.setLastFetchStatus(Company.FetchStatus.SUCCESS);
        company.setLastFetchError(null);
        // The board works again, so a "they moved" proposal made while it was
        // failing no longer applies. A NATIVE_AVAILABLE proposal stays: it was
        // made about a working board, and the better feed is still out there.
        company.setFailingSince(null);
        if (company.getMovedToReason() == Company.MoveReason.FAILING) {
            company.clearMoveProposal();
        }
        companyRepository.save(company);

        if (newCount > 0) {
            log.info("New jobs for {}: {}", company.getDisplayName(), newCount);
        }
        if (!nonIndia.isEmpty() || unknownLocation > 0 || removedAbroad > 0) {
            // Per board, so a board where everything got dropped stands out.
            log.info("India filter for {}: kept {} new ({} with no placeable location), "
                            + "dropped {} outside India, removed {} stored that moved abroad",
                    company.getDisplayName(), newCount, unknownLocation, nonIndia.size(), removedAbroad);
        }
        if (refreshed > 0) {
            log.info("Refreshed {} changed postings for {} ({} needed rescoring: {} created, {} updated, {} removed)",
                    refreshed, company.getDisplayName(), changedJobs.size(),
                    reconciled.created(), reconciled.updated(), reconciled.removed());
        }
        return FetchResult.success(newCount, requesterMatches);
    }

    private static ExpiredJob nonIndiaTombstone(Company company, Job job, Instant now) {
        ExpiredJob tombstone = new ExpiredJob();
        tombstone.setCompany(company);
        tombstone.setExternalId(job.getExternalId());
        tombstone.setPostedAt(job.getPlatformPostedAt());
        tombstone.setExpiredAt(now);
        tombstone.setReason(ExpiredJob.Reason.NON_INDIA);
        tombstone.setClassifierVersion(IndiaLocationFilter.CLASSIFIER_VERSION);
        return tombstone;
    }

    /**
     * The stored postings a detail-call fetcher re-reads this cycle: every one
     * with no description (an earlier detail call failed, so it was never
     * enriched), plus the {@code budget} least-recently-checked others.
     */
    static Set<String> refreshBudget(List<StoredJobRef> stored, int budget) {
        Set<String> out = new HashSet<>();
        List<StoredJobRef> rest = new ArrayList<>();
        for (StoredJobRef ref : stored) {
            if (ref.incomplete()) out.add(ref.externalId());
            else rest.add(ref);
        }
        rest.stream()
                .sorted(Comparator.comparing(StoredJobRef::checkedClock, Comparator.nullsFirst(Comparator.naturalOrder())))
                .limit(Math.max(0, budget))
                .forEach(ref -> out.add(ref.externalId()));
        return out;
    }

    /**
     * Stamp a failed attempt. lastFetchedAt still moves so the manual-fetch
     * cooldown applies to failures too — a broken board must not become a way to
     * hammer an ATS by holding down "Check now".
     *
     * Public and transactional because fetchCompany is neither: it reaches this
     * through the proxy, so the stamp still gets a real transaction of its own.
     */
    @Transactional
    public FetchResult markFailed(Company company, String error) {
        company.setLastFetchedAt(Instant.now());
        company.setLastFetchStatus(Company.FetchStatus.FAILED);
        company.setLastFetchError(error);
        // Start of the failing streak, kept across later failures: it is what
        // BoardRedetector's 12h gate measures.
        if (company.getFailingSince() == null) {
            company.setFailingSince(company.getLastFetchedAt());
        }
        companyRepository.save(company);
        return FetchResult.failure();
    }

    /** Short, sanitized cause for last_fetch_error — type + message, never a stack trace. */
    private String summarize(Exception e) {
        String message = e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
        Throwable cause = e.getCause();
        if (cause != null && cause.getMessage() != null) {
            message = message + " (" + cause.getClass().getSimpleName() + ": " + cause.getMessage() + ")";
        }
        return message.length() > MAX_ERROR_LENGTH ? message.substring(0, MAX_ERROR_LENGTH) : message;
    }
}
