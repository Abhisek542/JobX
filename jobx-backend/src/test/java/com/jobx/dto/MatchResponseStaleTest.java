package com.jobx.dto;

import com.jobx.entity.Company;
import com.jobx.entity.Job;
import com.jobx.entity.Match;
import com.jobx.scorer.MatchScorer;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Audit §5: SEEN/APPLIED/DISMISSED rows the profile no longer matches keep
 * their old score, so the API has to say when a score is a historical
 * snapshot rather than a current recommendation.
 */
class MatchResponseStaleTest {

    private static final Instant T0 = Instant.parse("2026-11-20T10:00:00Z");

    private Match match(int version, Instant scoredAt, Job job) {
        Company company = new Company();
        Match m = new Match();
        m.setCompany(company);
        m.setJob(job);
        m.setJobTitle("Java Developer");
        m.setApplyUrl("https://example.com");
        m.setScore(90);
        m.setScoringVersion(version);
        m.setScoredAt(scoredAt);
        m.setExplanation("{\"scoringVersion\":2}");
        return m;
    }

    @Test
    void aCurrentScoreIsNotStale() {
        assertFalse(MatchResponse.from(match(MatchScorer.SCORING_VERSION, T0, new Job()), T0.minusSeconds(60)).stale());
    }

    @Test
    void aV1ScoreIsStale() {
        assertTrue(MatchResponse.from(match(1, T0, new Job()), null).stale());
    }

    @Test
    void aScoreOlderThanTheProfileIsStale() {
        assertTrue(MatchResponse.from(match(MatchScorer.SCORING_VERSION, T0, new Job()), T0.plusSeconds(1)).stale());
    }

    @Test
    void aScoreOlderThanThePostingsLastChangeIsStale() {
        Job job = new Job();
        job.setLastChangedAt(T0.plusSeconds(1));
        assertTrue(MatchResponse.from(match(MatchScorer.SCORING_VERSION, T0, job), null).stale());
    }

    @Test
    void theExplanationIsPassedThroughAndLocationIsExposed() {
        Job job = new Job();
        job.setLocation("Bengaluru");
        MatchResponse r = MatchResponse.from(match(MatchScorer.SCORING_VERSION, T0, job), null);
        assertEquals("{\"scoringVersion\":2}", r.explanation());
        assertEquals("Bengaluru", r.location());
        assertEquals("ONSITE", r.workplaceType());
    }
}
