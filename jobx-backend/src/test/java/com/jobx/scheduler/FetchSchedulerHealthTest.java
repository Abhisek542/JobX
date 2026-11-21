package com.jobx.scheduler;

import com.jobx.entity.Company;
import com.jobx.entity.Job;
import com.jobx.enums.AtsPlatform;
import com.jobx.fetcher.AtsFetchException;
import com.jobx.fetcher.AtsFetcher;
import com.jobx.fetcher.FetcherRegistry;
import com.jobx.repository.CompanyRepository;
import com.jobx.repository.ExpiredJobRepository;
import com.jobx.repository.JobRepository;
import com.jobx.resolve.BoardRedetector;
import com.jobx.service.MatchingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Fetch health and failure isolation.
 *
 * Before this, every fetcher swallowed its own exception and returned an empty
 * list, so the scheduler stamped last_fetched_at and the watchlist reported a
 * dead board as "checked just now, nothing new".
 *
 * Since V4 the unit under test polls Company rows (one per board), not
 * per-user watch rows — health now lives on Company.
 */
class FetchSchedulerHealthTest {

    private CompanyRepository companyRepository;
    private FetcherRegistry fetcherRegistry;
    private AtsFetcher fetcher;
    private MatchingService matchingService;
    private BoardRedetector boardRedetector;
    private FetchScheduler scheduler;

    private Company company;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        companyRepository = mock(CompanyRepository.class);
        JobRepository jobRepository = mock(JobRepository.class);
        matchingService = mock(MatchingService.class);
        boardRedetector = mock(BoardRedetector.class);
        fetcherRegistry = mock(FetcherRegistry.class);
        fetcher = mock(AtsFetcher.class);
        ExpiredJobRepository expiredJobRepository = mock(ExpiredJobRepository.class);
        when(expiredJobRepository.findExternalIdsByCompany(any())).thenReturn(java.util.Set.of());

        ObjectProvider<FetchScheduler> self = mock(ObjectProvider.class);

        scheduler = new FetchScheduler(companyRepository, jobRepository, expiredJobRepository,
                fetcherRegistry, matchingService, boardRedetector, self, 6);
        when(self.getObject()).thenReturn(scheduler);

        company = new Company();
        company.setId(UUID.randomUUID());
        company.setDisplayName("Apna");
        company.setAtsPlatform(AtsPlatform.WORKABLE);
        company.setBoardToken("apna");

        when(fetcherRegistry.getFetcher(AtsPlatform.WORKABLE)).thenReturn(Optional.of(fetcher));
    }

    @Test
    void unreachableBoardIsRecordedAsFailed() {
        when(fetcher.fetch(eq(company), any())).thenThrow(new AtsFetchException("board request failed",
                new RuntimeException("Connection refused")));

        FetchScheduler.FetchResult result = scheduler.fetchCompany(company, null);

        assertTrue(result.failed());
        assertEquals(0, result.newJobs());
        assertEquals(Company.FetchStatus.FAILED, company.getLastFetchStatus());
        assertNotNull(company.getLastFetchError());
        // Cooldown still applies to failures, so "Check now" can't hammer a dead board
        assertNotNull(company.getLastFetchedAt());
        verify(companyRepository).save(company);
    }

    @Test
    void emptyBoardIsRecordedAsSuccessNotFailure() {
        // The whole point of the split: nothing new is a perfectly good outcome
        when(fetcher.fetch(eq(company), any())).thenReturn(List.of());

        FetchScheduler.FetchResult result = scheduler.fetchCompany(company, null);

        assertFalse(result.failed());
        assertEquals(Company.FetchStatus.SUCCESS, company.getLastFetchStatus());
        assertNull(company.getLastFetchError());
    }

    @Test
    void successClearsAPreviousFailure() {
        company.setLastFetchStatus(Company.FetchStatus.FAILED);
        company.setLastFetchError("404 Not Found");
        when(fetcher.fetch(eq(company), any())).thenReturn(List.of());

        scheduler.fetchCompany(company, null);

        assertEquals(Company.FetchStatus.SUCCESS, company.getLastFetchStatus());
        assertNull(company.getLastFetchError());
    }

    @Test
    void storedErrorIsShortAndHasNoStackTrace() {
        when(fetcher.fetch(eq(company), any()))
                .thenThrow(new AtsFetchException("x".repeat(5000), new RuntimeException("y".repeat(5000))));

        scheduler.fetchCompany(company, null);

        assertTrue(company.getLastFetchError().length() <= 500);
        assertFalse(company.getLastFetchError().contains("at com.jobx"));
    }

    @Test
    void missingFetcherIsRecordedAsFailedRatherThanSilentlySkipped() {
        // e.g. a company added with atsPlatform UNSUPPORTED — previously this
        // logged a warning every cycle and looked identical to a healthy board.
        when(fetcherRegistry.getFetcher(AtsPlatform.WORKABLE)).thenReturn(Optional.empty());

        FetchScheduler.FetchResult result = scheduler.fetchCompany(company, null);

        assertTrue(result.failed());
        assertEquals(Company.FetchStatus.FAILED, company.getLastFetchStatus());
    }

    @Test
    void oneCompanysFailureNeverStopsTheNext() {
        Company healthy = new Company();
        healthy.setId(UUID.randomUUID());
        healthy.setDisplayName("Aspora");
        healthy.setAtsPlatform(AtsPlatform.ASHBY);
        healthy.setBoardToken("aspora");

        AtsFetcher ashby = mock(AtsFetcher.class);
        when(fetcherRegistry.getFetcher(AtsPlatform.ASHBY)).thenReturn(Optional.of(ashby));
        when(ashby.fetch(eq(healthy), any())).thenReturn(List.of());

        // The broken one is first in the cycle, and fails hard
        when(fetcher.fetch(eq(company), any())).thenThrow(new AtsFetchException("board is down"));
        when(companyRepository.findAllWithActiveWatchers()).thenReturn(List.of(company, healthy));

        scheduler.fetchAllCompanies();

        // The healthy board that came after it was still polled
        verify(ashby).fetch(eq(healthy), any());
        assertEquals(Company.FetchStatus.FAILED, company.getLastFetchStatus());
        assertEquals(Company.FetchStatus.SUCCESS, healthy.getLastFetchStatus());
    }

    @Test
    void anUnexpectedErrorMidCycleStillLetsLaterCompaniesRun() {
        Company healthy = new Company();
        healthy.setId(UUID.randomUUID());
        healthy.setDisplayName("Aspora");
        healthy.setAtsPlatform(AtsPlatform.ASHBY);
        healthy.setBoardToken("aspora");

        AtsFetcher ashby = mock(AtsFetcher.class);
        when(fetcherRegistry.getFetcher(AtsPlatform.ASHBY)).thenReturn(Optional.of(ashby));
        when(ashby.fetch(eq(healthy), any())).thenReturn(List.of());

        // Not an AtsFetchException — something the fetch contract didn't anticipate,
        // e.g. a DB error while saving. The cycle must still continue.
        when(fetcher.fetch(eq(company), any())).thenReturn(List.of(new Job()));
        when(companyRepository.save(company)).thenThrow(new RuntimeException("db down"));
        when(companyRepository.findAllWithActiveWatchers()).thenReturn(List.of(company, healthy));

        assertDoesNotThrow(() -> scheduler.fetchAllCompanies());
        verify(ashby).fetch(eq(healthy), any());
    }

    @Test
    void jobsFromAFailedFetchAreNeverScored() {
        when(fetcher.fetch(eq(company), any())).thenThrow(new AtsFetchException("board is down"));

        scheduler.fetchCompany(company, null);

        verify(fetcherRegistry).getFetcher(any());
        // No job lookups happened at all — we bailed before the persist loop
        verifyNoMoreInteractions(fetcherRegistry);
        verifyNoInteractions(matchingService);
    }

    // ---- PR D: failing_since and the redetect hook ----

    @Test
    void firstFailureStartsTheFailingStreakAndLaterOnesKeepIt() {
        when(fetcher.fetch(eq(company), any())).thenThrow(new AtsFetchException("404"));

        scheduler.fetchCompany(company, null);
        java.time.Instant started = company.getFailingSince();
        assertNotNull(started);

        // A later failure must not move the start, or the 12h gate never opens.
        company.setLastFetchedAt(null);
        scheduler.fetchCompany(company, null);
        assertEquals(started, company.getFailingSince());
    }

    @Test
    void successClearsTheStreakAndAFailingMoveProposal() {
        company.setFailingSince(java.time.Instant.now().minusSeconds(86_400));
        company.proposeMove(AtsPlatform.LEVER, "apna", Company.MoveReason.FAILING);
        when(fetcher.fetch(eq(company), any())).thenReturn(List.of());

        scheduler.fetchCompany(company, null);

        assertNull(company.getFailingSince());
        assertFalse(company.hasMoveProposal());
        assertNull(company.getMovedToReason());
    }

    @Test
    void successKeepsANativeAvailableProposal() {
        // Made about a board that works; the better feed is still out there.
        company.proposeMove(AtsPlatform.GREENHOUSE, "apna", Company.MoveReason.NATIVE_AVAILABLE);
        when(fetcher.fetch(eq(company), any())).thenReturn(List.of());

        scheduler.fetchCompany(company, null);

        assertTrue(company.hasMoveProposal());
        assertEquals(Company.MoveReason.NATIVE_AVAILABLE, company.getMovedToReason());
    }

    // ---- lastCompletedAt, read by FetchSchedulerHealthIndicator ----

    @Test
    void completedCycleIsStamped() {
        when(fetcher.fetch(eq(company), any())).thenThrow(new AtsFetchException("board is down"));
        when(companyRepository.findAllWithActiveWatchers()).thenReturn(List.of(company));
        assertTrue(scheduler.lastCompletedAt().isEmpty());

        java.time.Instant before = java.time.Instant.now();
        scheduler.fetchAllCompanies();

        // A failing board is a completed cycle; only the cycle dying counts against health.
        assertTrue(scheduler.lastCompletedAt().isPresent());
        assertFalse(scheduler.lastCompletedAt().get().isBefore(before));
    }

    @Test
    void cycleThatDiesEarlyIsNotStamped() {
        when(companyRepository.findAllWithActiveWatchers()).thenThrow(new RuntimeException("db down"));

        assertThrows(RuntimeException.class, () -> scheduler.fetchAllCompanies());
        assertTrue(scheduler.lastCompletedAt().isEmpty());
    }

    @Test
    void cycleHandsItsBoardsToTheRedetectorAndSurvivesItFailing() {
        when(fetcher.fetch(eq(company), any())).thenReturn(List.of());
        when(companyRepository.findAllWithActiveWatchers()).thenReturn(List.of(company));
        when(boardRedetector.redetectDue(any())).thenThrow(new RuntimeException("boom"));

        assertDoesNotThrow(() -> scheduler.fetchAllCompanies());
        verify(boardRedetector).redetectDue(List.of(company));
    }
}
