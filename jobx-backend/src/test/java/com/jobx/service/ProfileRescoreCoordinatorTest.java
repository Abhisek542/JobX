package com.jobx.service;

import com.jobx.entity.FilterProfile;
import com.jobx.entity.User;
import com.jobx.repository.FilterProfileRepository;
import com.jobx.repository.JobRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Audit P1: a profile save rescored the whole feed on the request thread
 * with no bound. Small feeds still rescore inline; big ones go to the
 * background, coalesced per user.
 */
class ProfileRescoreCoordinatorTest {

    private MatchingService matchingService;
    private FilterProfileRepository profiles;
    private JobRepository jobs;
    private ProfileRescoreCoordinator coordinator;
    private HeldExecutor held;
    private User user;
    private FilterProfile profile;

    /** Collects tasks so a test decides when "the background thread" runs. */
    static final class HeldExecutor extends AbstractExecutorService {
        final List<Runnable> tasks = new ArrayList<>();
        @Override public void execute(Runnable command) { tasks.add(command); }
        void runNext() { tasks.remove(0).run(); }
        @Override public void shutdown() {}
        @Override public List<Runnable> shutdownNow() { return List.of(); }
        @Override public boolean isShutdown() { return false; }
        @Override public boolean isTerminated() { return false; }
        @Override public boolean awaitTermination(long t, TimeUnit u) { return true; }
    }

    @BeforeEach
    void setUp() {
        matchingService = mock(MatchingService.class);
        profiles = mock(FilterProfileRepository.class);
        jobs = mock(JobRepository.class);
        coordinator = new ProfileRescoreCoordinator(matchingService, profiles, jobs, MatchingMetrics.noop(), 100);
        held = new HeldExecutor();
        coordinator.executor = held;

        user = new User();
        user.setId(UUID.randomUUID());
        user.setEmail("big@jobx.dev");
        profile = new FilterProfile();
        profile.setUser(user);
        when(profiles.findByUser(user)).thenReturn(Optional.of(profile));
        when(matchingService.rescoreForWatcher(any(), any())).thenReturn(new MatchingService.RescoreResult(1, 0, 0));
    }

    @Test
    void aSmallFeedIsRescoredInlineAndReported() {
        when(jobs.countJobsOnActiveWatches(user)).thenReturn(100L);

        ProfileRescoreCoordinator.Outcome outcome = coordinator.rescoreAfterSave(user, profile);

        assertEquals("DONE", outcome.state());
        assertEquals(1, outcome.result().created());
        assertTrue(held.tasks.isEmpty());
        assertEquals(ProfileRescoreCoordinator.State.IDLE, coordinator.status(user).state());
    }

    @Test
    void aLargeFeedIsQueuedOffTheRequestThread() {
        when(jobs.countJobsOnActiveWatches(user)).thenReturn(101L);

        assertEquals("QUEUED", coordinator.rescoreAfterSave(user, profile).state());
        verify(matchingService, never()).rescoreForWatcher(any(), any());
        assertEquals(ProfileRescoreCoordinator.State.QUEUED, coordinator.status(user).state());

        held.runNext();

        verify(matchingService).rescoreForWatcher(user, profile);
        assertEquals(ProfileRescoreCoordinator.State.IDLE, coordinator.status(user).state());
        assertEquals(1, coordinator.status(user).lastResult().created());
    }

    @Test
    void savesWhileQueuedCoalesceIntoOneRun() {
        when(jobs.countJobsOnActiveWatches(user)).thenReturn(5000L);

        coordinator.rescoreAfterSave(user, profile);
        coordinator.rescoreAfterSave(user, profile);
        coordinator.rescoreAfterSave(user, profile);

        assertEquals(1, held.tasks.size());
    }

    @Test
    void aSaveDuringARunTriggersExactlyOneMoreRunWithTheLatestProfile() {
        when(jobs.countJobsOnActiveWatches(user)).thenReturn(5000L);
        coordinator.rescoreAfterSave(user, profile);
        // While the background run is in rescoreForWatcher, two more saves land.
        when(matchingService.rescoreForWatcher(any(), any())).thenAnswer(inv -> {
            coordinator.enqueue(user);
            coordinator.enqueue(user);
            return MatchingService.RescoreResult.NONE;
        }).thenReturn(MatchingService.RescoreResult.NONE);

        held.runNext();
        assertEquals(1, held.tasks.size(), "exactly one follow-up run queued");
        assertEquals(ProfileRescoreCoordinator.State.QUEUED, coordinator.status(user).state());

        held.runNext();
        assertTrue(held.tasks.isEmpty());
        verify(profiles, times(2)).findByUser(user); // re-read each time
        assertEquals(ProfileRescoreCoordinator.State.IDLE, coordinator.status(user).state());
    }

    @Test
    void aSmallSaveWhileABackgroundRunIsPendingAlsoQueues() {
        when(jobs.countJobsOnActiveWatches(user)).thenReturn(5000L).thenReturn(1L);
        coordinator.rescoreAfterSave(user, profile);

        // Never two rescores of one feed at once, even for a now-small feed.
        assertEquals("QUEUED", coordinator.rescoreAfterSave(user, profile).state());
        verify(matchingService, never()).rescoreForWatcher(any(), any());
    }

    @Test
    void aFailedBackgroundRunStillReturnsToIdle() {
        when(jobs.countJobsOnActiveWatches(user)).thenReturn(5000L);
        when(matchingService.rescoreForWatcher(any(), any())).thenThrow(new RuntimeException("db down"));
        coordinator.rescoreAfterSave(user, profile);

        held.runNext();

        assertEquals(ProfileRescoreCoordinator.State.IDLE, coordinator.status(user).state());
    }

    @Test
    void enqueueAllQueuesEveryProfileOwner() {
        User other = new User();
        other.setId(UUID.randomUUID());
        FilterProfile otherProfile = new FilterProfile();
        otherProfile.setUser(other);
        when(profiles.findAllWithUser()).thenReturn(List.of(profile, otherProfile));

        assertEquals(2, coordinator.enqueueAll());
        assertEquals(2, held.tasks.size());
    }
}
