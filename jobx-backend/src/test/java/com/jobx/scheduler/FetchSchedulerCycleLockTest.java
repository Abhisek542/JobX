package com.jobx.scheduler;

import com.jobx.fetcher.FetcherRegistry;
import com.jobx.repository.CompanyRepository;
import com.jobx.repository.ExpiredJobRepository;
import com.jobx.repository.JobRepository;
import com.jobx.resolve.BoardRedetector;
import com.jobx.service.MatchingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * The cycle-level lock behind POST /admin/fetch: one full cycle at a time,
 * whoever started it. The executor is swapped for one that holds tasks, so
 * "a cycle is running" is a state the test controls rather than a race.
 */
class FetchSchedulerCycleLockTest {

    private CompanyRepository companyRepository;
    private FetchScheduler scheduler;
    private final List<Runnable> held = new ArrayList<>();

    @BeforeEach
    void setUp() {
        companyRepository = mock(CompanyRepository.class);
        when(companyRepository.findAllWithActiveWatchers()).thenReturn(List.of());
        @SuppressWarnings("unchecked")
        ObjectProvider<FetchScheduler> self = mock(ObjectProvider.class);
        scheduler = new FetchScheduler(companyRepository, mock(JobRepository.class),
                mock(ExpiredJobRepository.class), mock(FetcherRegistry.class),
                mock(MatchingService.class), mock(BoardRedetector.class), self, 6);
        scheduler.manualCycleExecutor = held::add;
    }

    @Test
    void manualStartRunsACycleAndReleasesTheLock() {
        assertTrue(scheduler.startCycleInBackground());
        assertTrue(scheduler.isCycleRunning(), "lock is taken before the task runs");

        held.remove(0).run();

        verify(companyRepository).findAllWithActiveWatchers();
        assertFalse(scheduler.isCycleRunning());
    }

    @Test
    void secondManualStartIsRefusedWhileOneRuns() {
        assertTrue(scheduler.startCycleInBackground());
        assertFalse(scheduler.startCycleInBackground());
        assertEquals(1, held.size(), "only one cycle was handed to the executor");
    }

    @Test
    void scheduledTickSkipsWhileAManualCycleRuns() {
        scheduler.startCycleInBackground();

        scheduler.fetchAllCompanies();

        verify(companyRepository, never()).findAllWithActiveWatchers();
    }

    @Test
    void manualStartIsRefusedWhileTheScheduledCycleRuns() {
        boolean[] startedDuringCycle = new boolean[1];
        when(companyRepository.findAllWithActiveWatchers()).thenAnswer(inv -> {
            startedDuringCycle[0] = scheduler.startCycleInBackground();
            return List.of();
        });

        scheduler.fetchAllCompanies();

        assertFalse(startedDuringCycle[0]);
        assertTrue(held.isEmpty());
        assertFalse(scheduler.isCycleRunning(), "released after the scheduled cycle");
    }

    @Test
    void aFailingManualCycleStillReleasesTheLock() {
        when(companyRepository.findAllWithActiveWatchers()).thenThrow(new IllegalStateException("db down"));

        scheduler.startCycleInBackground();
        held.remove(0).run();   // must not throw: nobody is waiting on that thread

        assertFalse(scheduler.isCycleRunning());
        assertTrue(scheduler.startCycleInBackground());
    }

    @Test
    void aFailingScheduledCycleStillReleasesTheLock() {
        when(companyRepository.findAllWithActiveWatchers()).thenThrow(new IllegalStateException("db down"));

        assertThrows(IllegalStateException.class, scheduler::fetchAllCompanies);

        assertFalse(scheduler.isCycleRunning());
    }

    @Test
    void anExecutorThatRefusesReleasesTheLock() {
        scheduler.manualCycleExecutor = task -> {
            throw new RejectedExecutionException("no threads");
        };

        assertThrows(RejectedExecutionException.class, scheduler::startCycleInBackground);

        assertFalse(scheduler.isCycleRunning());
    }
}
