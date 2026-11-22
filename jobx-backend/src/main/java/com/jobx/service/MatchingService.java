package com.jobx.service;

import com.jobx.entity.*;
import com.jobx.repository.FilterProfileRepository;
import com.jobx.repository.JobRepository;
import com.jobx.repository.MatchRepository;
import com.jobx.repository.WatchedCompanyRepository;
import com.jobx.scorer.MatchScorer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Match creation and reconciliation — the one place a Match row is ever born.
 *
 * Extracted from FetchScheduler in the V4 (shared companies) rework because
 * several flows need identical score-and-save semantics:
 *  - the fetch cycle fanning NEW jobs out to every active watcher;
 *  - POST /watchlist backfilling a NEW WATCHER against jobs that already
 *    exist (without it a second watcher's feed stays empty forever);
 *  - a profile save reconciling the user's whole feed;
 *  - (V16) a REFRESHED job, one whose stored content changed on the board,
 *    being reconciled for every active watcher.
 *
 * Every path compiles each profile ONCE and reuses it for all the jobs it
 * scores, and loads watchers' profiles in one query (audit P1). Every match
 * written carries the scoring version, the time it was scored and a JSON
 * explanation (audit P3).
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class MatchingService {

    private final WatchedCompanyRepository watchedCompanyRepository;
    private final FilterProfileRepository filterProfileRepository;
    private final MatchRepository matchRepository;
    private final JobRepository jobRepository;
    private final MatchScorer matchScorer;
    private final MatchingMetrics metrics;

    public record RescoreResult(int created, int updated, int removed) {
        public static final RescoreResult NONE = new RescoreResult(0, 0, 0);

        public boolean changedAnything() { return created + updated + removed > 0; }

        RescoreResult plus(Outcome outcome) {
            return switch (outcome) {
                case CREATED -> new RescoreResult(created + 1, updated, removed);
                case UPDATED -> new RescoreResult(created, updated + 1, removed);
                case REMOVED -> new RescoreResult(created, updated, removed + 1);
                case NONE -> this;
            };
        }

        RescoreResult plus(RescoreResult other) {
            return new RescoreResult(created + other.created, updated + other.updated, removed + other.removed);
        }
    }

    enum Outcome { CREATED, UPDATED, REMOVED, NONE }

    /** A watcher with their profile compiled once for a whole batch of jobs. */
    private record Watcher(User user, MatchScorer.CompiledProfile profile) {}

    // -------------------------------------------------------- new jobs ----

    /**
     * Score one new job for every ACTIVE watcher of its company. Returns how
     * many of the created matches belong to {@code owner} (the manual
     * "Check now" caller; null from the scheduled cycle).
     */
    public int scoreForActiveWatchers(Company company, Job job, User owner) {
        return scoreNewJobs(company, List.of(job), owner);
    }

    /**
     * Score a batch of brand-new jobs for every ACTIVE watcher: one watcher
     * query and one profile query per board, not per job and watcher. No
     * existence check either, because a job inserted in this same transaction
     * can't have a match yet.
     */
    public int scoreNewJobs(Company company, List<Job> jobs, User owner) {
        if (jobs.isEmpty()) return 0;
        List<Watcher> watchers = activeWatchers(company);
        int ownerMatches = 0;
        int created = 0;
        for (Job job : jobs) {
            for (Watcher w : watchers) {
                MatchScorer.ScoredJob result = w.profile().score(job);
                if (result.excluded()) continue;
                saveNewMatch(w.user(), job, result);
                created++;
                if (owner != null && w.user().getId().equals(owner.getId())) ownerMatches++;
            }
        }
        metrics.scanned("new_jobs", jobs.size() * watchers.size());
        metrics.matches("new_jobs", "created", created);
        return ownerMatches;
    }

    // -------------------------------------------------- refreshed jobs ----

    /**
     * Reconcile jobs whose scoring-relevant content just changed on the board
     * (audit P1). Same per-row rules as a profile save, for every ACTIVE
     * watcher: create if it newly passes, refresh the score if it still passes,
     * delete a NEW match that no longer passes, and leave the user's
     * SEEN/APPLIED/DISMISSED history alone. Status and createdAt are kept, so
     * the match is the same match, not a duplicate.
     */
    public RescoreResult reconcileChangedJobs(Company company, List<Job> jobs) {
        if (jobs.isEmpty()) return RescoreResult.NONE;
        List<Watcher> watchers = activeWatchers(company);
        Map<UUID, Map<UUID, Match>> byJobThenUser = new HashMap<>();
        for (Match m : matchRepository.findByJob_IdIn(jobs.stream().map(Job::getId).toList())) {
            byJobThenUser.computeIfAbsent(m.getJob().getId(), k -> new HashMap<>()).put(m.getUser().getId(), m);
        }
        RescoreResult total = RescoreResult.NONE;
        for (Job job : jobs) {
            Map<UUID, Match> existing = byJobThenUser.getOrDefault(job.getId(), Map.of());
            for (Watcher w : watchers) {
                total = total.plus(reconcile(w.profile(), w.user(), job, existing.get(w.user().getId())));
            }
        }
        metrics.scanned("refresh", jobs.size() * watchers.size());
        record("refresh", total);
        return total;
    }

    /** Push a refreshed job's title and apply URL onto every match of it (they are denormalized). */
    public void refreshDenormalizedFields(Job job) {
        matchRepository.updateDenormalizedJobFields(job.getId(), job.getTitle(), job.getApplyUrl());
    }

    // -------------------------------------------------------- backfill ----

    /**
     * Score every stored job of a board for one user. Called when a watch is
     * added to a company that already has jobs, so the new watcher gets a feed
     * at once instead of only from postings that appear later.
     *
     * A user with no FilterProfile yet gets nothing here; saving a profile
     * later triggers {@link #rescoreForWatcher}, which reconciles the feed.
     *
     * Returns the number of matches created.
     */
    @Transactional
    public int backfillForWatcher(User user, Company company) {
        Optional<FilterProfile> profile = filterProfileRepository.findByUser(user);
        if (profile.isEmpty()) return 0;
        MatchScorer.CompiledProfile compiled = matchScorer.compile(profile.get());

        // One query for the dedup set, not one existsBy per job.
        Set<UUID> alreadyMatched = matchRepository.findJobIdsByUserAndCompany(user, company);
        List<Job> jobs = jobRepository.findByCompany(company);
        int created = 0;
        for (Job job : jobs) {
            if (alreadyMatched.contains(job.getId())) continue;
            MatchScorer.ScoredJob result = compiled.score(job);
            if (result.excluded()) continue;
            saveNewMatch(user, job, result);
            created++;
        }
        metrics.scanned("backfill", jobs.size());
        metrics.matches("backfill", "created", created);
        if (created > 0) {
            log.info("Backfilled {} matches for user {} on {}", created, user.getEmail(), company.getDisplayName());
        }
        return created;
    }

    /**
     * Score one job for one user and persist a Match if it isn't excluded.
     * Idempotent per (user, job): the existsBy guard plus the DB's
     * UNIQUE (user_id, job_id). One-off path; batches use the methods above.
     */
    public boolean scoreAndSave(FilterProfile profile, User user, Job job) {
        if (matchRepository.existsByUserAndJob_Id(user, job.getId())) return false;

        MatchScorer.ScoredJob result = matchScorer.score(profile, job);
        if (result.excluded()) return false;

        saveNewMatch(user, job, result);
        return true;
    }

    // ---------------------------------------------------- profile save ----

    /**
     * Reconcile one user's entire feed against a just-saved FilterProfile.
     * This closes the "PUT /profile/filter doesn't rescore" gap, found live
     * 2026-08-23: a profile created after a board was fetched left the feed
     * frozen.
     *
     * Per job of each ACTIVE watch:
     *  - passes now, no match yet   → create (same as backfill)
     *  - passes now, match exists   → refresh score, keywords, explanation;
     *                                 keep status and createdAt
     *  - fails now, match is NEW    → delete; the user never engaged with it
     *  - fails now, user touched it → keep untouched. SEEN/APPLIED/DISMISSED
     *                                 rows are the user's own history; the API
     *                                 marks them stale (scoredAt predates the
     *                                 profile) rather than erasing them.
     *
     * PAUSED watches are skipped entirely, same rule as the fetch fan-out.
     * Large feeds run off the request thread via ProfileRescoreCoordinator.
     */
    @Transactional
    public RescoreResult rescoreForWatcher(User user, FilterProfile profile) {
        Instant started = Instant.now();
        MatchScorer.CompiledProfile compiled = matchScorer.compile(profile);
        RescoreResult total = RescoreResult.NONE;
        int scanned = 0;

        for (WatchedCompany watch : watchedCompanyRepository.findByUser(user)) {
            if (watch.getStatus() != WatchedCompany.CompanyStatus.ACTIVE) continue;
            Company company = watch.getCompany();

            // Expired matches (job already swept away) are skipped: there is no
            // job left to rescore against, and they are kept precisely because
            // they are the user's own saved/applied history, not live results.
            Map<UUID, Match> existingByJobId =
                    matchRepository.findByUserAndCompany(user, company).stream()
                            .filter(m -> m.getJob() != null)
                            .collect(Collectors.toMap(m -> m.getJob().getId(), Function.identity()));

            for (Job job : jobRepository.findByCompany(company)) {
                scanned++;
                total = total.plus(reconcile(compiled, user, job, existingByJobId.get(job.getId())));
            }
        }

        Duration took = Duration.between(started, Instant.now());
        metrics.scanned("profile_save", scanned);
        record("profile_save", total);
        if (total.changedAnything() || took.toMillis() > 1000) {
            log.info("Rescored feed for {} after profile save: {} jobs in {} ms — {} created, {} updated, {} removed",
                    user.getEmail(), scanned, took.toMillis(), total.created(), total.updated(), total.removed());
        }
        return total;
    }

    // --------------------------------------------------------- shared ----

    /** The per-row rule shared by profile rescoring and job refresh. */
    private Outcome reconcile(MatchScorer.CompiledProfile profile, User user, Job job, Match match) {
        MatchScorer.ScoredJob result = profile.score(job);
        if (result.excluded()) {
            if (match != null && match.getStatus() == Match.MatchStatus.NEW) {
                matchRepository.delete(match);
                return Outcome.REMOVED;
            }
            return Outcome.NONE;
        }
        if (match == null) {
            saveNewMatch(user, job, result);
            return Outcome.CREATED;
        }
        String explanation = result.explanation().toJson();
        boolean changed = !Objects.equals(match.getScore(), result.score())
                || !Objects.equals(match.getMatchedKeywords(), result.matchedKeywords())
                || !Objects.equals(match.getScoringVersion(), MatchScorer.SCORING_VERSION)
                || !sameJson(match.getExplanation(), explanation);
        // Re-stamped even when nothing moved: the row has now been checked
        // against the current profile, so it is no longer a stale snapshot.
        match.setScoredAt(Instant.now());
        if (changed) {
            match.setScore(result.score());
            match.setMatchedKeywords(result.matchedKeywords());
            match.setScoringVersion(MatchScorer.SCORING_VERSION);
            match.setExplanation(explanation);
        }
        matchRepository.save(match);
        return changed ? Outcome.UPDATED : Outcome.NONE;
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * Structural, not textual: Postgres jsonb hands the explanation back with
     * its keys reordered and whitespace dropped, so a string compare would
     * call every stored match "changed" on every rescore.
     */
    static boolean sameJson(String stored, String fresh) {
        if (stored == null || fresh == null) return Objects.equals(stored, fresh);
        try {
            return JSON.readTree(stored).equals(JSON.readTree(fresh));
        } catch (Exception e) {
            return false;
        }
    }

    private List<Watcher> activeWatchers(Company company) {
        List<User> users = watchedCompanyRepository.findActiveUsersByCompany(company);
        if (users.isEmpty()) return List.of();
        Map<UUID, User> byId = new LinkedHashMap<>();
        users.forEach(u -> byId.put(u.getId(), u));
        Map<UUID, FilterProfile> profiles = filterProfileRepository.findByUserIn(users).stream()
                .collect(Collectors.toMap(p -> p.getUser().getId(), Function.identity(), (a, b) -> a));
        List<Watcher> watchers = new ArrayList<>();
        for (User user : byId.values()) {
            FilterProfile profile = profiles.get(user.getId());
            if (profile != null) watchers.add(new Watcher(user, matchScorer.compile(profile)));
        }
        return watchers;
    }

    private void record(String trigger, RescoreResult r) {
        metrics.matches(trigger, "created", r.created());
        metrics.matches(trigger, "updated", r.updated());
        metrics.matches(trigger, "removed", r.removed());
    }

    private void saveNewMatch(User user, Job job, MatchScorer.ScoredJob result) {
        Match match = new Match();
        match.setUser(user);
        match.setJob(job);
        // Denormalized at creation (V5): the six-day TTL sweep deletes the job
        // but keeps SEEN/APPLIED matches, and a card still has to render after
        // that. Copying three fields is cheaper than keeping whole postings
        // alive just so their titles survive.
        match.setCompany(job.getCompany());
        match.setJobTitle(job.getTitle());
        match.setApplyUrl(job.getApplyUrl());
        match.setScore(result.score());
        match.setMatchedKeywords(result.matchedKeywords());
        match.setScoringVersion(MatchScorer.SCORING_VERSION);
        match.setScoredAt(Instant.now());
        match.setExplanation(result.explanation().toJson());
        match.setStatus(Match.MatchStatus.NEW);
        matchRepository.save(match);
    }
}
