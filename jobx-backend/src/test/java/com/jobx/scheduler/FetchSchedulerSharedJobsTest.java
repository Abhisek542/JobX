package com.jobx.scheduler;

import com.jobx.entity.Company;
import com.jobx.entity.ExpiredJob;
import com.jobx.entity.Job;
import com.jobx.entity.User;
import com.jobx.enums.AtsPlatform;
import com.jobx.fetcher.AtsFetcher;
import com.jobx.fetcher.FetchFilter;
import com.jobx.fetcher.FetcherRegistry;
import com.jobx.repository.CompanyRepository;
import com.jobx.repository.ExpiredJobRepository;
import com.jobx.repository.JobRepository;
import com.jobx.repository.StoredJobRef;
import com.jobx.scorer.IndiaLocationFilter;
import com.jobx.service.MatchingMetrics;
import com.jobx.service.MatchingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * The V4 invariant: a posting is stored ONCE per board, no matter how many
 * users watch it. Pre-V4 the scheduler iterated per-user watch rows, so each
 * watcher's row re-inserted its own private copy of every job — the regression
 * these tests exist to prevent.
 */
class FetchSchedulerSharedJobsTest {

    private static final int TTL_DAYS = 6;

    private CompanyRepository companyRepository;
    private JobRepository jobRepository;
    private MatchingService matchingService;
    private AtsFetcher fetcher;
    private ExpiredJobRepository expiredJobRepository;
    private FetcherRegistry fetcherRegistry;
    private FetchScheduler scheduler;

    private Company company;
    private Job posting;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        companyRepository = mock(CompanyRepository.class);
        jobRepository = mock(JobRepository.class);
        matchingService = mock(MatchingService.class);
        fetcherRegistry = mock(FetcherRegistry.class);
        fetcher = mock(AtsFetcher.class);
        expiredJobRepository = mock(ExpiredJobRepository.class);
        when(jobRepository.findStoredRefsByCompany(any())).thenReturn(List.of());
        when(expiredJobRepository.findExternalIdsByCompany(any())).thenReturn(Set.of());
        ObjectProvider<FetchScheduler> self = mock(ObjectProvider.class);

        scheduler = new FetchScheduler(companyRepository, jobRepository, expiredJobRepository,
                fetcherRegistry, matchingService, mock(com.jobx.resolve.BoardRedetector.class), self, TTL_DAYS);
        when(self.getObject()).thenReturn(scheduler);

        company = new Company();
        company.setId(UUID.randomUUID());
        company.setDisplayName("Razorpay");
        company.setAtsPlatform(AtsPlatform.GREENHOUSE);
        company.setBoardToken("razorpay");

        posting = new Job();
        posting.setExternalId("4001");
        posting.setTitle("Senior Backend Engineer (Java)");

        when(fetcherRegistry.getFetcher(AtsPlatform.GREENHOUSE)).thenReturn(Optional.of(fetcher));
        when(fetcher.fetch(eq(company), any())).thenReturn(List.of(posting));
        when(jobRepository.save(posting)).thenReturn(posting);
    }

    @Test
    void aNewPostingIsSavedOnceAndScoredForAllWatchersInOnePass() {
        FetchScheduler.FetchResult result = scheduler.fetchCompany(company, null);

        assertEquals(1, result.newJobs());
        verify(jobRepository, times(1)).save(posting);
        // The fan-out happens exactly once, from the single shared row —
        // MatchingService owns per-watcher scoring
        verify(matchingService, times(1)).scoreNewJobs(company, List.of(posting), null);
    }

    /**
     * BUG_REPORT #6. The fetch is outbound HTTP — a detail call per posting on
     * Workable and SmartRecruiters — and it must be over before the first write,
     * because that is what lets it run with no transaction, and so no pool
     * connection, held. Nothing here loads a Spring context, so the ordering is
     * the part of that invariant a test can see; it is also the part that breaks
     * first if the writes move back around the fetch.
     */
    @Test
    void theBoardIsFetchedBeforeAnythingIsWritten() {
        scheduler.fetchCompany(company, null);

        InOrder inOrder = inOrder(jobRepository, fetcher, companyRepository);
        inOrder.verify(jobRepository).findStoredRefsByCompany(company);    // dedup set
        inOrder.verify(fetcher).fetch(eq(company), any());
        inOrder.verify(jobRepository).findStoredRefsByCompany(company);    // post-fetch re-read
        inOrder.verify(jobRepository).save(posting);
        inOrder.verify(companyRepository).save(company);                   // health stamp
    }

    @Test
    void anExpiredPostingIsNotResurrectedWhileStillLiveOnTheBoard() {
        // The job row is gone (the TTL sweep deleted it), so the jobs-table
        // dedup says "never seen this". Boards keep stale postings listed for
        // weeks, so without the tombstone check this posting would be
        // re-inserted as brand new, re-notify every watcher, and be swept again
        // the next night — forever.
        when(expiredJobRepository.findExternalIdsByCompany(company)).thenReturn(Set.of("4001"));

        FetchScheduler.FetchResult result = scheduler.fetchCompany(company, null);

        assertEquals(0, result.newJobs());
        assertFalse(result.failed());
        verify(jobRepository, never()).save(any(Job.class));
        verifyNoInteractions(matchingService);
    }

    @Test
    void aTombstoneOnlyBlocksItsOwnPosting() {
        // The tombstone set is board-wide, so it must be matched on external id
        // and not allowed to suppress everything else the board returns.
        when(expiredJobRepository.findExternalIdsByCompany(company)).thenReturn(Set.of("9999"));

        FetchScheduler.FetchResult result = scheduler.fetchCompany(company, null);

        assertEquals(1, result.newJobs());
        verify(jobRepository).save(posting);
    }

    @Test
    void anUnchangedKnownPostingIsNeitherReinsertedNorRescored() {
        // Board-wide dedup: pre-V4 this check was scoped to one user's watch
        // row, so a second watcher's first cycle re-inserted the whole board.
        // Since V16 it is compared by fingerprint, and an identical one is only
        // stamped as checked.
        UUID id = UUID.randomUUID();
        when(jobRepository.findStoredRefsByCompany(company)).thenReturn(List.of(ref(id, "4001", hashOf(posting))));

        FetchScheduler.FetchResult result = scheduler.fetchCompany(company, null);

        assertEquals(0, result.newJobs());
        assertFalse(result.failed());
        verify(jobRepository, never()).save(any(Job.class));
        verify(jobRepository).markChecked(eq(List.of(id)), any());
        verifyNoInteractions(matchingService);
    }

    /**
     * Bug #2: the tombstone check used to run only AFTER the fetcher returned,
     * so Workable/SmartRecruiters had already paid a detail call for every
     * tombstoned posting. The fetcher must be handed both halves up front.
     */
    @Test
    void theFetcherIsToldAboutStoredAndTombstonedPostingsBeforeItFetches() {
        when(jobRepository.findStoredRefsByCompany(company)).thenReturn(List.of(ref(UUID.randomUUID(), "stored", "h")));
        when(expiredJobRepository.findExternalIdsByCompany(company)).thenReturn(Set.of("tombstoned"));
        // Return nothing: the filter's set is live and the scheduler adds each
        // saved id to it, which would muddy what the fetcher was handed.
        when(fetcher.fetch(eq(company), any())).thenReturn(List.of());

        Instant before = Instant.now();
        scheduler.fetchCompany(company, null);

        ArgumentCaptor<FetchFilter> filter = ArgumentCaptor.forClass(FetchFilter.class);
        verify(fetcher).fetch(eq(company), filter.capture());
        assertTrue(filter.getValue().knownIds().contains("stored"));
        assertTrue(filter.getValue().isKnown("tombstoned"));
        assertFalse(filter.getValue().isKnown("4001"));

        // The cutoff is the retention TTL, the same clock the sweep uses.
        Instant expectedCutoff = before.minus(Duration.ofDays(TTL_DAYS));
        Instant cutoff = filter.getValue().postedCutoff();
        assertFalse(cutoff.isBefore(expectedCutoff));
        assertTrue(cutoff.isBefore(expectedCutoff.plusSeconds(60)));
    }

    @Test
    void dedupQueriesAreFixedPerBoardNotOnePerPosting() {
        Job second = new Job();
        second.setExternalId("4002");
        Job third = new Job();
        third.setExternalId("4003");
        when(fetcher.fetch(eq(company), any())).thenReturn(List.of(posting, second, third));
        when(jobRepository.save(any(Job.class))).thenAnswer(invocation -> invocation.getArgument(0));

        assertEquals(3, scheduler.fetchCompany(company, null).newJobs());

        // Stored ids: once for the fetcher, once more after the fetch.
        // Tombstones: once. None of it scales with the posting count.
        verify(jobRepository, times(2)).findStoredRefsByCompany(company);
        verify(expiredJobRepository, times(1)).findExternalIdsByCompany(company);
    }

    @Test
    void aPostingStoredByAConcurrentRunDuringTheFetchIsNotReinserted() {
        // The first read (handed to the fetcher) predates the fetch; by the time
        // it returns, a concurrent "Check now" has stored 4001. Saving it again
        // would trip UNIQUE (company_id, external_id) and roll back the board.
        when(jobRepository.findStoredRefsByCompany(company))
                .thenReturn(List.of())
                .thenReturn(List.of(ref(UUID.randomUUID(), "4001", hashOf(posting))));

        FetchScheduler.FetchResult result = scheduler.fetchCompany(company, null);

        assertEquals(0, result.newJobs());
        verify(jobRepository, never()).save(any(Job.class));
    }

    @Test
    void aPostingAlreadyPastTheTtlIsNeverIngested() {
        // A newly added board lists postings months old. Ingesting them would
        // show each as "New" to every watcher, and the sweep would delete them
        // all within a day.
        posting.setPlatformPostedAt(Instant.now().minus(Duration.ofDays(30)));

        FetchScheduler.FetchResult result = scheduler.fetchCompany(company, null);

        assertEquals(0, result.newJobs());
        verify(jobRepository, never()).save(any(Job.class));
        verifyNoInteractions(matchingService);
    }

    @Test
    void aFreshPostingIsIngested() {
        posting.setPlatformPostedAt(Instant.now().minus(Duration.ofDays(2)));

        assertEquals(1, scheduler.fetchCompany(company, null).newJobs());
    }

    @Test
    void aPostingWithNoDateIsIngested() {
        // Not every board publishes a date; the sweep's clock then falls back
        // to first_seen_at, which for a brand-new posting is now.
        posting.setPlatformPostedAt(null);

        assertEquals(1, scheduler.fetchCompany(company, null).newJobs());
    }

    @Test
    void cycleFetchesEachBoardOncePerCycleNotOncePerWatcher() {
        // findAllWithActiveWatchers is DISTINCT over companies — the scheduler
        // sees Razorpay once even with N watch rows on it.
        when(companyRepository.findAllWithActiveWatchers()).thenReturn(List.of(company));

        scheduler.fetchAllCompanies();

        verify(fetcher, times(1)).fetch(eq(company), any());
    }

    /**
     * BUG_REPORT #11: "Check now" landing while the cycle is mid-fetch of the
     * same board. Both used to run off the same pre-fetch dedup set, and the
     * loser tripped UNIQUE (company_id, external_id) and rolled back its board.
     */
    @Test
    void aSecondFetchOfABoardAlreadyMidFetchIsSkipped() throws Exception {
        CountDownLatch inFetch = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(fetcher.fetch(eq(company), any())).thenAnswer(invocation -> {
            inFetch.countDown();
            release.await(5, TimeUnit.SECONDS);
            return List.of(posting);
        });

        ExecutorService cycle = Executors.newSingleThreadExecutor();
        try {
            Future<FetchScheduler.FetchResult> first = cycle.submit(() -> scheduler.fetchCompany(company, null));
            assertTrue(inFetch.await(5, TimeUnit.SECONDS));

            FetchScheduler.FetchResult second = scheduler.fetchCompany(company, new User());

            assertTrue(second.inProgress());
            assertFalse(second.failed());
            assertEquals(0, second.newJobs());

            release.countDown();
            assertEquals(1, first.get(5, TimeUnit.SECONDS).newJobs());
        } finally {
            release.countDown();
            cycle.shutdownNow();
        }

        verify(fetcher, times(1)).fetch(eq(company), any());
        verify(jobRepository, times(1)).save(posting);
        verify(companyRepository, times(1)).save(company);
    }

    @Test
    void theLockIsPerBoardSoOtherBoardsStillFetch() throws Exception {
        Company other = new Company();
        other.setId(UUID.randomUUID());
        other.setDisplayName("Groww");
        other.setAtsPlatform(AtsPlatform.GREENHOUSE);
        other.setBoardToken("groww");
        when(fetcher.fetch(eq(other), any())).thenReturn(List.of());

        CountDownLatch inFetch = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(fetcher.fetch(eq(company), any())).thenAnswer(invocation -> {
            inFetch.countDown();
            release.await(5, TimeUnit.SECONDS);
            return List.of(posting);
        });

        ExecutorService cycle = Executors.newSingleThreadExecutor();
        try {
            Future<FetchScheduler.FetchResult> first = cycle.submit(() -> scheduler.fetchCompany(company, null));
            assertTrue(inFetch.await(5, TimeUnit.SECONDS));

            FetchScheduler.FetchResult result = scheduler.fetchCompany(other, null);

            assertFalse(result.inProgress());
            verify(fetcher).fetch(eq(other), any());

            release.countDown();
            first.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            cycle.shutdownNow();
        }
    }

    @Test
    void theLockIsReleasedWhenTheBoardFails() {
        when(fetcher.fetch(eq(company), any()))
                .thenThrow(new RuntimeException("board down"))
                .thenReturn(List.of(posting));

        assertTrue(scheduler.fetchCompany(company, null).failed());

        FetchScheduler.FetchResult retry = scheduler.fetchCompany(company, null);
        assertFalse(retry.inProgress());
        assertEquals(1, retry.newJobs());
    }

    @Test
    void theLockIsReleasedWhenPersistingThrows() {
        // A DB error mid-persist propagates (fetchAllCompanies catches it); the
        // board must not stay locked for the life of the JVM afterwards.
        when(jobRepository.save(posting))
                .thenThrow(new RuntimeException("db down"))
                .thenReturn(posting);

        assertThrows(RuntimeException.class, () -> scheduler.fetchCompany(company, null));

        FetchScheduler.FetchResult retry = scheduler.fetchCompany(company, null);
        assertFalse(retry.inProgress());
        assertEquals(1, retry.newJobs());
    }

    @Test
    void manualCheckCountsOnlyTheRequestersMatches() {
        User requester = new User();
        requester.setId(UUID.randomUUID());
        when(matchingService.scoreNewJobs(company, List.of(posting), requester)).thenReturn(1);

        FetchScheduler.FetchResult result = scheduler.fetchCompany(company, requester);

        assertEquals(1, result.newMatchesForOwner());
        verify(matchingService).scoreNewJobs(company, List.of(posting), requester);
    }

    // ── V16: refreshing known postings (audit P1) ────────────────────────────

    private static StoredJobRef ref(UUID id, String externalId, String hash) {
        return new StoredJobRef(id, externalId, hash, null, Instant.parse("2026-11-20T00:00:00Z"), false);
    }

    private static String hashOf(Job job) {
        Job copy = new Job();
        copy.setTitle(job.getTitle());
        copy.setDescription(job.getDescription());
        copy.setLocation(job.getLocation());
        copy.setApplyUrl(job.getApplyUrl());
        copy.setExpMin(job.getExpMin());
        copy.setExpMax(job.getExpMax());
        copy.applyNormalizedLocation();
        return copy.computeContentHash();
    }

    private Job stored(UUID id, String title) {
        Job job = new Job();
        job.setId(id);
        job.setCompany(company);
        job.setExternalId("4001");
        job.setTitle(title);
        job.setApplyUrl("https://boards.greenhouse.io/razorpay/jobs/4001");
        job.setFirstSeenAt(Instant.parse("2026-11-18T00:00:00Z"));
        job.setPlatformPostedAt(Instant.parse("2026-11-17T00:00:00Z"));
        return job;
    }

    @Test
    void aChangedKnownPostingIsUpdatedInPlaceAndItsMatchesReconciled() {
        UUID id = UUID.randomUUID();
        Job current = stored(id, "Backend Engineer");
        posting.setApplyUrl(current.getApplyUrl());
        posting.setDescription("Now requires Kafka. 3-5 years of experience.");
        posting.setExpMin(3);
        posting.setExpMax(5);
        when(jobRepository.findStoredRefsByCompany(company)).thenReturn(List.of(ref(id, "4001", "old-hash")));
        when(jobRepository.findAllById(any())).thenReturn(List.of(current));
        when(matchingService.reconcileChangedJobs(any(), any())).thenReturn(MatchingService.RescoreResult.NONE);

        FetchScheduler.FetchResult result = scheduler.fetchCompany(company, null);

        // Same row, new content: no duplicate job, no "new" job.
        assertEquals(0, result.newJobs());
        verify(jobRepository, never()).save(posting);
        verify(jobRepository).save(current);
        assertEquals("Senior Backend Engineer (Java)", current.getTitle());
        assertEquals("Now requires Kafka. 3-5 years of experience.", current.getDescription());
        assertEquals(3, current.getExpMin());
        assertNotNull(current.getLastChangedAt());
        verify(jobRepository, never()).findById(any());
        // Identity and the TTL clock are untouched.
        assertEquals(id, current.getId());
        assertEquals(Instant.parse("2026-11-18T00:00:00Z"), current.getFirstSeenAt());
        assertEquals(Instant.parse("2026-11-17T00:00:00Z"), current.getPlatformPostedAt());
        // Matches follow: rescored, and their denormalized title updated.
        verify(matchingService).reconcileChangedJobs(company, List.of(current));
        verify(matchingService).refreshDenormalizedFields(current);
        verify(matchingService, never()).scoreNewJobs(any(), any(), any());
    }

    @Test
    void aDisplayOnlyChangeUpdatesTheJobWithoutRescoring() {
        UUID id = UUID.randomUUID();
        Job current = stored(id, posting.getTitle());
        posting.setApplyUrl(current.getApplyUrl());
        current.applyNormalizedLocation();
        posting.setDepartment("Engineering"); // display only
        when(jobRepository.findStoredRefsByCompany(company)).thenReturn(List.of(ref(id, "4001", "old-hash")));
        when(jobRepository.findAllById(any())).thenReturn(List.of(current));

        scheduler.fetchCompany(company, null);

        assertEquals("Engineering", current.getDepartment());
        verify(jobRepository).save(current);
        assertNull(current.getLastChangedAt(), "a display-only change must not date the scores");
        verify(matchingService, never()).reconcileChangedJobs(any(), any());
        verify(matchingService, never()).refreshDenormalizedFields(any());
    }

    @Test
    void aListOnlyFetcherIsAskedForEveryStoredPostingAgain() {
        when(fetcher.refreshesAllStored()).thenReturn(true);
        when(jobRepository.findStoredRefsByCompany(company)).thenReturn(List.of(
                ref(UUID.randomUUID(), "a", "h"), ref(UUID.randomUUID(), "b", "h")));
        when(expiredJobRepository.findExternalIdsByCompany(company)).thenReturn(Set.of("gone"));
        when(fetcher.fetch(eq(company), any())).thenReturn(List.of());

        scheduler.fetchCompany(company, null);

        ArgumentCaptor<FetchFilter> filter = ArgumentCaptor.forClass(FetchFilter.class);
        verify(fetcher).fetch(eq(company), filter.capture());
        assertFalse(filter.getValue().isKnown("a"));
        assertFalse(filter.getValue().isKnown("b"));
        // A tombstone is never refreshable.
        assertTrue(filter.getValue().isKnown("gone"));
    }

    @Test
    void aDetailCallFetcherGetsABoundedRefreshBudget() {
        when(fetcher.refreshesAllStored()).thenReturn(false);
        when(jobRepository.findStoredRefsByCompany(company)).thenReturn(List.of(
                new StoredJobRef(UUID.randomUUID(), "fresh", "h", Instant.parse("2026-11-21T00:00:00Z"), Instant.parse("2026-11-01T00:00:00Z"), false),
                new StoredJobRef(UUID.randomUUID(), "stale", "h", Instant.parse("2026-11-02T00:00:00Z"), Instant.parse("2026-11-01T00:00:00Z"), false),
                new StoredJobRef(UUID.randomUUID(), "neverChecked", "h", null, Instant.parse("2026-11-01T12:00:00Z"), false),
                new StoredJobRef(UUID.randomUUID(), "noDescription", "h", Instant.parse("2026-11-21T00:00:00Z"), Instant.parse("2026-11-20T00:00:00Z"), true)));

        java.util.Set<String> budget = FetchScheduler.refreshBudget(
                jobRepository.findStoredRefsByCompany(company), 2);

        // The two least-recently-checked, plus every incomplete one regardless of budget.
        assertEquals(Set.of("stale", "neverChecked", "noDescription"), budget);
    }

    @Test
    void aPreV16RowIsBackfilledWithoutFlaggingItsMatchesStale() {
        // First cycle after the migration: no hash, no normalized location.
        UUID id = UUID.randomUUID();
        Job legacy = stored(id, posting.getTitle());
        legacy.setLocation("Bengaluru, India");
        posting.setLocation("Bengaluru, India");
        posting.setApplyUrl(legacy.getApplyUrl());
        when(jobRepository.findStoredRefsByCompany(company)).thenReturn(List.of(ref(id, "4001", null)));
        when(jobRepository.findAllById(any())).thenReturn(List.of(legacy));

        scheduler.fetchCompany(company, null);

        assertNotNull(legacy.getContentHash());
        assertEquals(List.of("IN"), legacy.getCountryCodes());
        assertNull(legacy.getLastChangedAt());
        verify(matchingService, never()).reconcileChangedJobs(any(), any());
    }

    // ── India-only ingestion (2026-11-22) ────────────────────────────────────

    @Test
    @SuppressWarnings("unchecked")
    void aPostingOutsideIndiaIsTombstonedNotStored() {
        posting.setLocation("London, United Kingdom");
        posting.setPlatformPostedAt(Instant.now().minus(Duration.ofDays(1)));

        FetchScheduler.FetchResult result = scheduler.fetchCompany(company, null);

        assertEquals(0, result.newJobs());
        verify(jobRepository, never()).save(any());
        verify(matchingService, never()).scoreNewJobs(any(), any(), any());
        // Tombstoned, so the next cycle skips it (and its detail call).
        ArgumentCaptor<Iterable<ExpiredJob>> saved = ArgumentCaptor.forClass(Iterable.class);
        verify(expiredJobRepository).saveAll(saved.capture());
        ExpiredJob tombstone = saved.getValue().iterator().next();
        assertEquals("4001", tombstone.getExternalId());
        assertSame(company, tombstone.getCompany());
        assertEquals(posting.getPlatformPostedAt(), tombstone.getPostedAt());
        assertEquals(ExpiredJob.Reason.NON_INDIA, tombstone.getReason());
        assertEquals(IndiaLocationFilter.CLASSIFIER_VERSION, tombstone.getClassifierVersion());
    }

    @Test
    void indianAndUnplaceablePostingsAreStored() {
        posting.setLocation("Bengaluru, Karnataka, India");
        Job remote = new Job();
        remote.setExternalId("4002");
        remote.setTitle("Platform Engineer");
        remote.setLocation("Remote");
        Job blank = new Job();
        blank.setExternalId("4003");
        blank.setTitle("Data Engineer");
        when(fetcher.fetch(eq(company), any())).thenReturn(List.of(posting, remote, blank));
        when(jobRepository.save(remote)).thenReturn(remote);
        when(jobRepository.save(blank)).thenReturn(blank);

        FetchScheduler.FetchResult result = scheduler.fetchCompany(company, null);

        assertEquals(3, result.newJobs());
        verify(expiredJobRepository, never()).saveAll(any());
    }

    @Test
    void onlyTheForeignPostingsOfAMixedBoardAreDropped() {
        posting.setLocation("Pune, Maharashtra, India");
        Job us = new Job();
        us.setExternalId("4002");
        us.setTitle("Backend Engineer");
        us.setLocation("Remote, United States");
        when(fetcher.fetch(eq(company), any())).thenReturn(List.of(posting, us));

        FetchScheduler.FetchResult result = scheduler.fetchCompany(company, null);

        assertEquals(1, result.newJobs());
        verify(jobRepository).save(posting);
        verify(jobRepository, never()).save(us);
        verify(matchingService).scoreNewJobs(company, List.of(posting), null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aStoredPostingThatMovedOutOfIndiaIsRemovedLikeAnExpiredOne() {
        JobRetentionSweeper sweeper = mock(JobRetentionSweeper.class);
        ObjectProvider<FetchScheduler> self = mock(ObjectProvider.class);
        scheduler = new FetchScheduler(companyRepository, jobRepository, expiredJobRepository, fetcherRegistry,
                matchingService, mock(com.jobx.resolve.BoardRedetector.class), self, TTL_DAYS, 10,
                MatchingMetrics.noop(), sweeper);
        when(self.getObject()).thenReturn(scheduler);

        UUID id = UUID.randomUUID();
        Job current = stored(id, "Backend Engineer");
        current.setLocation("Bengaluru");
        posting.setLocation("London, United Kingdom");
        when(jobRepository.findStoredRefsByCompany(company)).thenReturn(List.of(ref(id, "4001", "old-hash")));
        when(jobRepository.findAllById(List.of(id))).thenReturn(List.of(current));

        FetchScheduler.FetchResult result = scheduler.fetchCompany(company, null);

        assertEquals(0, result.newJobs());
        // Removed the TTL way (matches handled, tombstone written), not refreshed.
        verify(sweeper).removeBatch(List.of(current), ExpiredJob.Reason.NON_INDIA);
        verify(jobRepository, never()).save(any());
        verify(matchingService, never()).reconcileChangedJobs(any(), any());
        assertEquals("Backend Engineer", current.getTitle());
    }
}
