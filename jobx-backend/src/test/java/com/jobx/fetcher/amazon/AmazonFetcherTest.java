package com.jobx.fetcher.amazon;

import com.jobx.scorer.CountryHints;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobx.entity.Company;
import com.jobx.entity.Job;
import com.jobx.enums.AtsPlatform;
import com.jobx.fetcher.AtsFetchException;
import com.jobx.fetcher.BoardPreview;
import com.jobx.fetcher.FetchFilter;
import com.jobx.fetcher.FixtureSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Mapping and paging tests against real amazon.jobs responses (India, captured
 * 2026-11-14). The list fixture is the first four rows of the live page plus
 * one with a single-digit day ("November  6, 2026", two spaces).
 */
class AmazonFetcherTest {

    private static final DateTimeFormatter AMAZON_DATE = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH);

    private final ObjectMapper mapper = new ObjectMapper();
    private Company company;
    private List<Integer> offsets;

    @BeforeEach
    void setUp() {
        company = FixtureSupport.company("Amazon", AtsPlatform.AMAZON, "IND");
        offsets = new ArrayList<>();
    }

    /** A fetcher that serves the fixture (or anything else) for every page. */
    private AmazonFetcher serving(String body) {
        return new AmazonFetcher(null, mapper, 25) {
            @Override
            String fetchPage(String country, int offset) {
                offsets.add(offset);
                return body;
            }
        };
    }

    @Test
    void mapsTheFixtureRows() {
        List<Job> jobs = serving(FixtureSupport.fixture("amazon-ind-list.json"))
                .fetchAllPages("IND", company, FetchFilter.none());

        assertEquals(5, jobs.size());
        Job first = jobs.get(0);
        assertEquals(AtsPlatform.AMAZON, first.getAtsPlatform());
        assertEquals("10604110", first.getExternalId());
        assertEquals("Tax Analyst II, GST Tax Compliance, International Indirect Tax Team", first.getTitle());
        assertEquals("https://www.amazon.jobs/en/jobs/10604110/tax-analyst-ii-gst-tax-compliance-international-indirect-tax-team",
                first.getApplyUrl());
        assertEquals("Bengaluru, Karnataka, IND", first.getLocation());
        assertEquals(new CountryHints(java.util.List.of("IN"), true), first.getCountryHints());
        assertEquals(Instant.parse("2026-11-13T00:00:00Z"), first.getPlatformPostedAt());
        assertEquals("Finance & Accounting", first.getDepartment());
        assertEquals("Full-time", first.getEmploymentType());
        assertNotNull(first.getFirstSeenAt());
        assertNotNull(first.getRawJson());

        // Description + both qualification lists, HTML stripped.
        assertTrue(first.getDescription().contains("Basic qualifications: "));
        assertTrue(first.getDescription().contains("Preferred qualifications: "));
        assertFalse(first.getDescription().contains("<br"));
        // Experience sits in the qualification lists ("3+ years of engineering team…"),
        // which is why they are part of the description.
        assertEquals(3, jobs.get(1).getExpMin());

        for (Job job : jobs) {
            assertTrue(job.getApplyUrl().startsWith("https://www.amazon.jobs/en/jobs/" + job.getExternalId() + "/"));
            assertNotNull(job.getPlatformPostedAt());
        }
    }

    @Test
    void readsSingleDigitDaysWithTheirDoubleSpace() {
        assertEquals(Optional.of(Instant.parse("2026-11-06T00:00:00Z")), AmazonFetcher.postedAt("November  6, 2026"));
        assertEquals(Optional.of(Instant.parse("2026-11-13T00:00:00Z")), AmazonFetcher.postedAt("November 13, 2026"));
        assertTrue(AmazonFetcher.postedAt("13/11/2026").isEmpty());
        assertTrue(AmazonFetcher.postedAt(null).isEmpty());
    }

    @Test
    void previewIsOneCallWithTheCountryCount() {
        BoardPreview preview = serving(FixtureSupport.fixture("amazon-ind-list.json")).previewBoard(company);

        assertEquals(List.of(0), offsets);
        assertEquals(2085, preview.jobCount());
        assertEquals(BoardPreview.SAMPLE_SIZE, preview.sampleTitles().size());
        assertEquals("Tax Analyst II, GST Tax Compliance, International Indirect Tax Team",
                preview.sampleTitles().get(0));
    }

    /** An unknown country is a 200 with zero hits — the default validateBoard must reject it. */
    @Test
    void anUnknownCountryIsRejectedAtAddTime() {
        AmazonFetcher fetcher = serving(FixtureSupport.fixture("amazon-unknown-country.json"));
        Company bogus = FixtureSupport.company("Amazon", AtsPlatform.AMAZON, "ZZZ");

        assertEquals(0, fetcher.previewBoard(bogus).jobCount());
        assertThrows(AtsFetchException.class, () -> fetcher.validateBoard(bogus));
        assertFalse(fetcher.distinguishesMissingBoard());
    }

    @Test
    void anInvalidTokenMakesNoRequest() {
        AmazonFetcher fetcher = serving("{}");

        for (String token : new String[]{"IN", "INDIA", "I/D", "../", ""}) {
            Company bad = FixtureSupport.company("Amazon", AtsPlatform.AMAZON, token);
            assertThrows(AtsFetchException.class, () -> fetcher.fetch(bad, FetchFilter.none()));
        }
        assertTrue(offsets.isEmpty());
    }

    @Test
    void anErrorOrNullJobsIsAFailureNotAnEmptyBoard() {
        // result_limit > 100 answers jobs: null — exactly what a broken request looks like.
        assertThrows(AtsFetchException.class, () -> serving("{\"error\":null,\"hits\":0,\"jobs\":null}")
                .fetchAllPages("IND", company, FetchFilter.none()));
        assertThrows(AtsFetchException.class, () -> serving("{\"error\":\"bad request\",\"jobs\":[]}")
                .fetchAllPages("IND", company, FetchFilter.none()));
        assertThrows(AtsFetchException.class, () -> serving("<html>")
                .fetchAllPages("IND", company, FetchFilter.none()));
    }

    @Test
    void skipsKnownAndTooOldPostings() {
        // Fixture dates run 2026-11-06 .. 2026-11-14; a cutoff of 2026-11-10 drops the 11-06 row.
        FetchFilter filter = new FetchFilter(Set.of("10604005"), Instant.parse("2026-11-10T00:00:00Z"));

        List<String> ids = serving(FixtureSupport.fixture("amazon-ind-list.json"))
                .fetchAllPages("IND", company, filter).stream().map(Job::getExternalId).toList();

        assertEquals(List.of("10604110", "10605163", "10603091"), ids);
    }

    @Test
    void dropsARowWhosePathIsNotAPlainJobPath() throws Exception {
        String row = "{\"id_icims\":\"1\",\"title\":\"T\",\"job_path\":\"https://evil.example/x\"}";
        assertTrue(new AmazonFetcher(null, mapper, 25).mapJob(mapper.readTree(row), company).isEmpty());
        String dots = "{\"id_icims\":\"1\",\"title\":\"T\",\"job_path\":\"/en/jobs/1/../../admin\"}";
        assertTrue(new AmazonFetcher(null, mapper, 25).mapJob(mapper.readTree(dots), company).isEmpty());
    }

    // ---- paging ----

    private static final Instant NOW = Instant.now();
    private static final FetchFilter SIX_DAYS = new FetchFilter(Set.of(), NOW.minus(Duration.ofDays(6)));

    /** A board of {@code hits} rows whose page N is dated {@code daysAgoForPage(N)}. */
    private AmazonFetcher board(int hits, int maxPages, IntFunction<Integer> daysAgoForPage) {
        return new AmazonFetcher(null, mapper, maxPages) {
            @Override
            String fetchPage(String country, int offset) {
                offsets.add(offset);
                int rows = Math.max(0, Math.min(PAGE_SIZE, hits - offset));
                String date = LocalDate.now(ZoneOffset.UTC).minusDays(daysAgoForPage.apply(offset / PAGE_SIZE))
                        .format(AMAZON_DATE);
                StringBuilder sb = new StringBuilder("{\"error\":null,\"hits\":" + hits + ",\"jobs\":[");
                for (int i = 0; i < rows; i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    int id = offset + i;
                    sb.append("{\"id_icims\":\"").append(id).append("\",\"title\":\"T\",\"job_path\":\"/en/jobs/")
                            .append(id).append("/t\",\"posted_date\":\"").append(date).append("\"}");
                }
                return sb.append("]}").toString();
            }
        };
    }

    @Test
    void walksTheWholeBoard() {
        List<Job> jobs = board(250, 25, p -> 0).fetchAllPages("IND", company, SIX_DAYS);

        assertEquals(250, jobs.size());
        assertEquals(List.of(0, 100, 200), offsets);
    }

    @Test
    void stopsAfterTwoPagesEntirelyPastTheTtl() {
        List<Job> jobs = board(2100, 25, p -> p < 2 ? 1 : 30).fetchAllPages("IND", company, SIX_DAYS);

        assertEquals(List.of(0, 100, 200, 300), offsets);
        assertEquals(200, jobs.size());
    }

    @Test
    void oneStalePageBetweenFreshOnesDoesNotStopPaging() {
        board(500, 25, p -> p == 1 ? 30 : 0).fetchAllPages("IND", company, SIX_DAYS);

        assertEquals(List.of(0, 100, 200, 300, 400), offsets);
    }

    @Test
    void stopsAtThePageCap() {
        board(2100, 3, p -> 0).fetchAllPages("IND", company, SIX_DAYS);

        assertEquals(List.of(0, 100, 200), offsets);
    }

    @Test
    void anEmptyBoardIsOneRequest() {
        assertTrue(board(0, 25, p -> 0).fetchAllPages("IND", company, SIX_DAYS).isEmpty());
        assertEquals(List.of(0), offsets);
    }
}
