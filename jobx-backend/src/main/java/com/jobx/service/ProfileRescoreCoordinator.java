package com.jobx.service;

import com.jobx.entity.FilterProfile;
import com.jobx.entity.User;
import com.jobx.repository.FilterProfileRepository;
import com.jobx.repository.JobRepository;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Decides whether a profile save rescores inline or in the background
 * (audit P1, "profile rescoring is synchronous and unbounded").
 *
 * A feed of up to {@code jobx.matching.sync-rescore-max-jobs} jobs (default
 * 2000) is rescored on the request thread, so the response already reflects
 * the new rules, exactly as before. A bigger feed is queued on one background
 * thread, and the client polls GET /profile/filter/rescore until it is IDLE.
 *
 * Per user, rescores are coalesced. A save while one is QUEUED adds nothing,
 * and a save while one is RUNNING schedules exactly one more run, which
 * re-reads the profile so it always uses the latest one. A user with a
 * background rescore in flight also goes to the background on their next
 * save, even a small one, so two rescores of one feed never run at once.
 *
 * In-memory and JVM-local, like the fetch locks: the app is single-instance.
 * A restart loses the queue; the next save or POST /admin/rescore re-queues.
 */
@Component
@Slf4j
public class ProfileRescoreCoordinator {

    public enum State { IDLE, QUEUED, RUNNING }

    /** What PUT /profile/filter reports: DONE (inline, with counts) or QUEUED. */
    public record Outcome(String state, MatchingService.RescoreResult result) {
        public static Outcome done(MatchingService.RescoreResult r) { return new Outcome("DONE", r); }
        public static final Outcome QUEUED = new Outcome("QUEUED", null);
    }

    public record Status(State state, MatchingService.RescoreResult lastResult, Instant lastCompletedAt) {
        static final Status IDLE = new Status(State.IDLE, null, null);
    }

    private final MatchingService matchingService;
    private final FilterProfileRepository filterProfileRepository;
    private final JobRepository jobRepository;
    private final MatchingMetrics metrics;
    private final long syncMaxJobs;

    private final Map<UUID, Status> statuses = new ConcurrentHashMap<>();
    /** Users whose running rescore must run once more when it finishes. */
    private final Map<UUID, Boolean> rerun = new ConcurrentHashMap<>();
    /** Package-private so tests can run tasks inline. */
    ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "profile-rescore");
        t.setDaemon(true);
        return t;
    });

    public ProfileRescoreCoordinator(MatchingService matchingService,
                                     FilterProfileRepository filterProfileRepository,
                                     JobRepository jobRepository,
                                     MatchingMetrics metrics,
                                     @Value("${jobx.matching.sync-rescore-max-jobs:2000}") long syncMaxJobs) {
        this.matchingService = matchingService;
        this.filterProfileRepository = filterProfileRepository;
        this.jobRepository = jobRepository;
        this.metrics = metrics;
        this.syncMaxJobs = syncMaxJobs;
    }

    /** Called right after a profile save. */
    public Outcome rescoreAfterSave(User user, FilterProfile profile) {
        boolean busy = status(user).state() != State.IDLE;
        if (!busy && jobRepository.countJobsOnActiveWatches(user) <= syncMaxJobs) {
            Instant started = Instant.now();
            MatchingService.RescoreResult result = matchingService.rescoreForWatcher(user, profile);
            metrics.rescoreDuration("sync", Duration.between(started, Instant.now()));
            statuses.put(user.getId(), new Status(State.IDLE, result, Instant.now()));
            return Outcome.done(result);
        }
        enqueue(user);
        return Outcome.QUEUED;
    }

    /** Queue a background rescore for a user; coalesces with one already pending. */
    public void enqueue(User user) {
        UUID id = user.getId();
        boolean[] submit = {false};
        statuses.compute(id, (k, current) -> {
            if (current == null || current.state() == State.IDLE) {
                submit[0] = true;
                return new Status(State.QUEUED, current != null ? current.lastResult() : null,
                        current != null ? current.lastCompletedAt() : null);
            }
            if (current.state() == State.RUNNING) {
                rerun.put(id, true);
            }
            return current;
        });
        if (submit[0]) {
            executor.execute(() -> run(user));
        }
    }

    /**
     * Queue a background rescore for every user with a profile — the
     * controlled migration of old (v1) scores to the current scoring version.
     * POST /admin/rescore. Returns how many users were queued.
     */
    public int enqueueAll() {
        int queued = 0;
        for (FilterProfile profile : filterProfileRepository.findAllWithUser()) {
            enqueue(profile.getUser());
            queued++;
        }
        log.info("Queued a background rescore for {} users", queued);
        return queued;
    }

    public Status status(User user) {
        return statuses.getOrDefault(user.getId(), Status.IDLE);
    }

    private void run(User user) {
        UUID id = user.getId();
        MatchingService.RescoreResult result = null;
        try {
            statuses.computeIfPresent(id, (k, s) -> new Status(State.RUNNING, s.lastResult(), s.lastCompletedAt()));
            Optional<FilterProfile> profile = filterProfileRepository.findByUser(user);
            if (profile.isPresent()) {
                Instant started = Instant.now();
                result = matchingService.rescoreForWatcher(user, profile.get());
                metrics.rescoreDuration("async", Duration.between(started, Instant.now()));
            }
        } catch (Exception e) {
            // Nobody is waiting on this thread, so log it or lose it. The status
            // still leaves RUNNING, so the client stops polling and the next
            // save can try again.
            log.error("Background rescore failed for {}", user.getEmail(), e);
        } finally {
            MatchingService.RescoreResult last = result;
            boolean[] again = {false};
            // Same atomic compute as enqueue's: a save that arrived while this
            // run was RUNNING either set `rerun` before this point (so one more
            // run is queued here) or sees IDLE/QUEUED after it and submits its
            // own. It can't be lost in between.
            statuses.compute(id, (k, s) -> {
                MatchingService.RescoreResult keep = last != null ? last : (s != null ? s.lastResult() : null);
                if (rerun.remove(id) != null) {
                    again[0] = true;
                    return new Status(State.QUEUED, keep, Instant.now());
                }
                return new Status(State.IDLE, keep, Instant.now());
            });
            if (again[0]) {
                executor.execute(() -> run(user));
            }
        }
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
