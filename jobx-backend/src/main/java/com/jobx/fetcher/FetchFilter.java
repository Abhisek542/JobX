package com.jobx.fetcher;

import java.time.Instant;
import java.util.Set;

/**
 * What a fetch cycle already knows about a board, handed to the fetcher so it
 * can skip a posting BEFORE paying for it.
 *
 * On Workable and SmartRecruiters "paying" means a per-posting detail call.
 * Pre-fix those fetchers only knew about the jobs table, so once the TTL sweep
 * had moved a board's postings into expired_jobs, every one still listed cost
 * a detail call per cycle, forever — ~4,774 per cycle on Bosch. The scheduler
 * already loaded the tombstone set; it just loaded it too late.
 *
 * Since V16 (audit P1, "known postings are never refreshed") a known posting
 * is no longer skipped forever. {@code refreshableIds} lists the stored
 * postings this cycle should fetch again so changes reach the stored job:
 *  - for fetchers whose list call already carries everything
 *    ({@link AtsFetcher#refreshesAllStored()}), every stored id, which costs
 *    nothing extra;
 *  - for detail-call fetchers, a bounded budget: stored postings with no
 *    description (an earlier detail call failed) plus the few
 *    least-recently-checked ones. Every posting gets re-read within its
 *    six-day life without multiplying a big board's detail calls.
 * Tombstoned postings are never refreshable.
 *
 * @param knownIds       external ids in jobs OR expired_jobs
 * @param postedCutoff   the retention cutoff; a posting dated before it would be
 *                       swept within a day, so it is not worth ingesting at all
 * @param refreshableIds the stored ids to fetch again anyway (subset of knownIds)
 */
public record FetchFilter(Set<String> knownIds, Instant postedCutoff, Set<String> refreshableIds) {

    /** No refresh — every known posting is skipped. Fixture tests and pre-V16 callers. */
    public FetchFilter(Set<String> knownIds, Instant postedCutoff) {
        this(knownIds, postedCutoff, Set.of());
    }

    /** Skips nothing — for fixture tests that exercise mapping only. */
    public static FetchFilter none() {
        return new FetchFilter(Set.of(), Instant.MIN);
    }

    /**
     * True when the fetcher should skip this posting: it is stored or
     * tombstoned, and not due for a refresh this cycle.
     */
    public boolean isKnown(String externalId) {
        // Set.of() rejects contains(null), and a malformed posting can have no id.
        return externalId != null && knownIds.contains(externalId) && !refreshableIds.contains(externalId);
    }

    /**
     * True only when the board gave a date and it is past the TTL. No date is
     * never "too old": the sweep's clock falls back to first_seen_at, which for
     * a posting seen for the first time is now.
     */
    public boolean isTooOld(Instant postedAt) {
        return postedAt != null && postedAt.isBefore(postedCutoff);
    }
}
