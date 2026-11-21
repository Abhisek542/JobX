package com.jobx.dto;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.jobx.entity.Job;
import com.jobx.entity.Match;
import com.jobx.enums.AtsPlatform;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A single alert-feed card: the scored Match plus enough of its job/company
 * to render without the client making a second round trip.
 *
 * Every job field is read off the Match itself, not through match.getJob().
 * Since V5 a match can outlive its posting: the six-day TTL sweep deletes the
 * job but keeps SEEN/APPLIED rows as the user's own history, leaving job null.
 * Those cards must still render, which is what the denormalized columns are
 * for — and {@code expiredAt} is how the UI says so honestly rather than
 * presenting a dead posting as if it were live.
 */
public record MatchResponse(
        UUID id,
        /** Null once the posting has been expired and swept away. */
        UUID jobId,
        String jobTitle,
        /**
         * The board this role came from. companyName is a display string and
         * two distinct boards can carry the same one, so anything grouping or
         * joining by company keys on this id, never on the name. Safe on an
         * expired match: matches.company_id is a real FK that outlives the job
         * row, which is exactly why it is denormalized onto the match.
         */
        UUID companyId,
        String companyName,
        String applyUrl,
        Integer score,
        List<String> matchedKeywords,
        Match.MatchStatus status,
        Instant createdAt,
        /** When Jobx dropped the posting; null while it is still live. */
        Instant expiredAt,
        /*
         * Display-only labels from the posting (since V8). Unlike the fields
         * above these are read through match.getJob(), so all three are null
         * once the posting has expired, as well as whenever the board doesn't
         * publish them. An expired card already shows less; that's accepted.
         */
        String department,
        String team,
        String employmentType,
        /**
         * The board's platform. CUSTOM means the role was read off the
         * company's own careers page by the crawler (PR E), and the card shows
         * a "Crawled" badge. Read through the company, like companyId, so it
         * survives the posting's expiry.
         */
        AtsPlatform atsPlatform,
        /** The posting's display location (V16). Null once expired, or when the board gives none. */
        String location,
        /** REMOTE / HYBRID / ONSITE / UNKNOWN, from the normalized location. Null once expired. */
        String workplaceType,
        /**
         * MatchScorer.Explanation (V16): which keywords hit in which field,
         * description-only exclude hits, experience state (fit / gap /
         * unknown / no_preference) and location state. Null on rows scored
         * before V16 that haven't been rescored yet.
         */
        @JsonRawValue String explanation,
        /** 1 = scored before V16; MatchScorer.SCORING_VERSION for current rows. */
        Integer scoringVersion,
        Instant scoredAt,
        /**
         * True when this score is a historical snapshot rather than the
         * current recommendation: scored by an older scoring version, before
         * the profile's last save, or before the posting last changed.
         * Typically a SEEN/APPLIED/DISMISSED row the profile no longer
         * matches, which is kept as the user's history.
         */
        boolean stale
) {
    public static MatchResponse from(Match match) {
        return from(match, null);
    }

    /**
     * @param profileUpdatedAt the owner's FilterProfile.updatedAt, or null
     *                         when unknown (then only version and job changes
     *                         count toward {@code stale})
     */
    public static MatchResponse from(Match match, Instant profileUpdatedAt) {
        Job job = match.getJob();
        return new MatchResponse(
                match.getId(),
                job != null ? job.getId() : null,
                match.getJobTitle(),
                match.getCompany().getId(),
                match.getCompany().getDisplayName(),
                match.getApplyUrl(),
                match.getScore(),
                match.getMatchedKeywords(),
                match.getStatus(),
                match.getCreatedAt(),
                match.getJobExpiredAt(),
                job != null ? job.getDepartment() : null,
                job != null ? job.getTeam() : null,
                job != null ? job.getEmploymentType() : null,
                match.getCompany().getAtsPlatform(),
                job != null ? job.getLocation() : null,
                job != null ? job.normalizedLocation().workplaceType().name() : null,
                match.getExplanation(),
                match.getScoringVersion(),
                match.getScoredAt(),
                isStale(match, job, profileUpdatedAt)
        );
    }

    static boolean isStale(Match match, Job job, Instant profileUpdatedAt) {
        if (!java.util.Objects.equals(match.getScoringVersion(), com.jobx.scorer.MatchScorer.SCORING_VERSION)) {
            return true;
        }
        Instant scoredAt = match.getScoredAt();
        if (scoredAt == null) return true;
        if (profileUpdatedAt != null && scoredAt.isBefore(profileUpdatedAt)) return true;
        return job != null && job.getLastChangedAt() != null && scoredAt.isBefore(job.getLastChangedAt());
    }
}
