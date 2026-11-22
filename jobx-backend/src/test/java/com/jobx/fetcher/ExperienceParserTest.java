package com.jobx.fetcher;

import com.jobx.entity.Job;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ExperienceParserTest {

    private Job parse(String text) {
        Job job = new Job();
        ExperienceParser.parse(text, job);
        return job;
    }

    @Test
    void parsesRange() {
        Job job = parse("We need 3-5 years of experience in campaign management");
        assertEquals(3, job.getExpMin());
        assertEquals(5, job.getExpMax());
    }

    @Test
    void parsesEnDashRangeAndYrsAbbreviation() {
        Job job = parse("Looking for 2–4 yrs in backend work");
        assertEquals(2, job.getExpMin());
        assertEquals(4, job.getExpMax());
    }

    @Test
    void parsesPlusAsMinOnly() {
        Job job = parse("Requires 5+ years building distributed systems");
        assertEquals(5, job.getExpMin());
        assertNull(job.getExpMax());
    }

    @Test
    void parsesMinimumKeyword() {
        Job job = parse("Minimum 2 years of professional experience");
        assertEquals(2, job.getExpMin());
        assertNull(job.getExpMax());
    }

    @Test
    void rangeWinsOverPlus() {
        // "X-Y years" is most specific and is tried first
        Job job = parse("1-3 years preferred; 5+ years is a bonus");
        assertEquals(1, job.getExpMin());
        assertEquals(3, job.getExpMax());
    }

    @Test
    void noMatchLeavesBothNull() {
        Job job = parse("A great role for curious engineers");
        assertNull(job.getExpMin());
        assertNull(job.getExpMax());
    }

    // ── v2 (audit P2): more forms, context-aware choice ──────────────────────

    @Test
    void parsesToRanges() {
        Job job = parse("You bring 2 to 4 years of backend experience");
        assertEquals(2, job.getExpMin());
        assertEquals(4, job.getExpMax());
    }

    @Test
    void parsesEveryDashVariant() {
        for (String dash : new String[]{"-", "–", "—", "‐", "‑", "−"}) {
            Job job = parse("Requires 3" + dash + "6 years of experience");
            assertEquals(3, job.getExpMin(), "dash " + dash);
            assertEquals(6, job.getExpMax(), "dash " + dash);
        }
    }

    @Test
    void parsesMinimumWrittenAfterTheNumber() {
        Job job = parse("Experience: 2 years minimum in a product company");
        assertEquals(2, job.getExpMin());
        assertNull(job.getExpMax());
    }

    @Test
    void parsesYearsOfExperienceAsAMinimum() {
        Job job = parse("3 years of hands-on Java experience");
        assertEquals(3, job.getExpMin());
        assertNull(job.getExpMax());
    }

    @Test
    void aRangeWrittenMaxFirstIsSwapped() {
        Job job = parse("Needs 6-3 years of experience");
        assertEquals(3, job.getExpMin());
        assertEquals(6, job.getExpMax());
    }

    @Test
    void companyHistoryIsNotARequirement() {
        // v1 returned the first "N+ years" anywhere — here, the company's age.
        Job job = parse("Founded 25+ years ago, we are a leader in payments. "
                + "Requirements: 3-5 years of experience with Java.");
        assertEquals(3, job.getExpMin());
        assertEquals(5, job.getExpMax());
    }

    @Test
    void historyOnItsOwnYieldsNothing() {
        Job job = parse("We have been building products for 15 years. Join a 10 year old team.");
        assertNull(job.getExpMin());
        assertNull(job.getExpMax());
    }

    @Test
    void theRequirementsSectionWinsOverAnEarlierMention() {
        Job job = parse("Our tech leads average 10+ years in the industry. "
                + "Qualifications\n- 2-4 years of experience building APIs");
        assertEquals(2, job.getExpMin());
        assertEquals(4, job.getExpMax());
    }

    @Test
    void implausibleNumbersAreIgnored() {
        Job job = parse("Celebrating 100+ years of engineering");
        assertNull(job.getExpMin());
    }

    @Test
    void structuredMonthsOverrideFreeText() {
        Job job = parse("1-2 years of experience");
        ExperienceParser.applyMonths(60, job);
        assertEquals(5, job.getExpMin());
        assertNull(job.getExpMax());
    }

    @Test
    void jsonLdExperienceRequirementsAreApplied() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        Job months = new Job();
        JsonLd.applyExperience(mapper.readTree(
                "{\"experienceRequirements\":{\"@type\":\"OccupationalExperienceRequirements\",\"monthsOfExperience\":36}}"),
                months);
        assertEquals(3, months.getExpMin());

        Job sentence = new Job();
        JsonLd.applyExperience(mapper.readTree("{\"experienceRequirements\":\"4+ years in data engineering\"}"), sentence);
        assertEquals(4, sentence.getExpMin());

        Job none = new Job();
        none.setExpMin(2);
        JsonLd.applyExperience(mapper.readTree("{\"title\":\"x\"}"), none);
        assertEquals(2, none.getExpMin()); // untouched
    }
}
