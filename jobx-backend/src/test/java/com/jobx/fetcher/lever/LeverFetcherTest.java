package com.jobx.fetcher.lever;

import com.jobx.scorer.CountryHints;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobx.entity.Job;
import com.jobx.entity.Company;
import com.jobx.enums.AtsPlatform;
import com.jobx.fetcher.AtsFetchException;
import com.jobx.fetcher.AtsFetchException;
import com.jobx.fetcher.BoardPreview;
import com.jobx.fetcher.FixtureSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Mapping tests against real Lever responses (FamPay + Sprinto, captured
 * 2026-08-02). Exercises the parse seam directly — no HTTP involved.
 */
class LeverFetcherTest {

    private LeverFetcher fetcher;
    private Company company;

    @BeforeEach
    void setUp() {
        fetcher = new LeverFetcher(null, new ObjectMapper());
        company = FixtureSupport.company("FamPay", AtsPlatform.LEVER, "fampay");
    }

    @Test
    void mapsBareArrayRoot() throws Exception {
        List<Job> jobs = fetcher.parse(FixtureSupport.fixture("lever-fampay.json"), company);

        assertEquals(14, jobs.size());
        for (Job job : jobs) {
            assertEquals(AtsPlatform.LEVER, job.getAtsPlatform());
            assertFalse(job.getExternalId().isBlank());
            assertFalse(job.getTitle().isBlank());
            assertFalse(job.getApplyUrl().isBlank());
            // createdAt (epoch ms) must convert to a sane instant, not year 1970
            assertNotNull(job.getPlatformPostedAt());
            assertTrue(job.getPlatformPostedAt().isAfter(Instant.parse("2015-01-01T00:00:00Z")));
        }
    }

    @Test
    void assemblesDescriptionFromListsAndAdditional() throws Exception {
        Job job = fetcher.parse(FixtureSupport.fixture("lever-fampay.json"), company).get(0);

        String description = job.getDescription();
        assertNotNull(description);
        // lists[] section headers and bullet content must be included —
        // descriptionPlain alone is only the intro and misses the requirements
        assertTrue(description.contains("Must Haves"));
        assertTrue(description.contains("3-5 years of experience"));
        // additionalPlain (perks/about section) must be appended
        assertTrue(description.contains("Perks That Go Beyond the Paycheck"));
        // lists[].content is HTML — must be stripped
        assertFalse(description.contains("<li>"));
        // Experience parsed out of the assembled text
        assertNotNull(job.getExpMin());
    }

    @Test
    void mapsSprintoBoardWithSameShape() throws Exception {
        Company sprinto = FixtureSupport.company("Sprinto", AtsPlatform.LEVER, "Sprinto");

        List<Job> jobs = fetcher.parse(FixtureSupport.fixture("lever-sprinto.json"), sprinto);

        assertEquals(29, jobs.size());
        // categories.location is null-safe mapped
        assertEquals("Bengaluru", jobs.get(0).getLocation());
        assertEquals(new CountryHints(java.util.List.of("IN"), true), jobs.get(0).getCountryHints());
    }

    @Test
    void countryIsCompleteOnlyForASingleLocationPosting() throws Exception {
        List<Job> jobs = fetcher.parse("""
                [{"id":"a","text":"One","country":"US","categories":{"location":"Remote","allLocations":["Remote"]}},
                 {"id":"b","text":"Two","country":"SG","categories":{"location":"Singapore","allLocations":["Singapore","Bengaluru"]}}]
                """, company);
        assertEquals(new CountryHints(List.of("US"), true), jobs.get(0).getCountryHints());
        // `country` is only the primary office's: Bengaluru must survive.
        assertEquals(new CountryHints(List.of("SG"), false), jobs.get(1).getCountryHints());
    }

    @Test
    void nonArrayRootIsAFailureNotAnEmptyBoard() {
        // Lever's error shape for a dead/renamed token. Returning an empty list
        // here would report a broken board as "no jobs today" and still stamp
        // last_fetched_at as a success.
        assertThrows(AtsFetchException.class,
                () -> fetcher.parse("{\"error\":\"not found\"}", company));
    }

    @Test
    void emptyBoardIsASuccessfulEmptyResult() throws Exception {
        // The other side of the same coin: a live board with nothing open is
        // an empty ARRAY, and must NOT be treated as a failure.
        assertTrue(fetcher.parse("[]", company).isEmpty());
    }

    @Test
    void previewCountsPostingsAndSamplesRealTitles() {
        BoardPreview preview = fetcher.parsePreview(
                FixtureSupport.fixture("lever-fampay.json"), "fampay");

        assertEquals(14, preview.jobCount());
        assertEquals(BoardPreview.SAMPLE_SIZE, preview.sampleTitles().size());
        preview.sampleTitles().forEach(title -> assertFalse(title.isBlank()));
        // Lever's root is a bare array — no company name to be had.
        assertNull(preview.displayName());
    }

    /**
     * Lever answers a dead or renamed token with an object, not an array. Same
     * rule as parse(): an object root is an error, never an empty board.
     */
    @Test
    void previewTreatsAnObjectRootAsAFailure() {
        assertThrows(AtsFetchException.class,
                () -> fetcher.parsePreview("{\"error\":\"Document not found\"}", "postman"));
    }

    /** Display-only labels (V8). FamPay sets team, never department; one posting has no commitment. */
    @Test
    void mapsTeamAndCommitment() throws Exception {
        List<Job> jobs = fetcher.parse(FixtureSupport.fixture("lever-fampay.json"), company);

        assertEquals("Marketing", jobs.get(0).getTeam());
        assertNull(jobs.get(0).getDepartment());
        assertNull(jobs.get(0).getEmploymentType());
        assertEquals("Business", jobs.get(1).getTeam());
        assertEquals("Full-time", jobs.get(1).getEmploymentType());
    }
}
