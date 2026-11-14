package com.jobx.fetcher.capgemini;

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

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Mapping and paging tests against real Capgemini job-search responses
 * (in-en, captured 2026-11-14). The list fixture is five rows of the live
 * first page, one from each brand present first.
 */
class CapgeminiFetcherTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private Company company;
    private List<Integer> pages;

    @BeforeEach
    void setUp() {
        company = FixtureSupport.company("Capgemini", AtsPlatform.CAPGEMINI, "in-en");
        pages = new ArrayList<>();
    }

    private CapgeminiFetcher serving(String body) {
        return new CapgeminiFetcher(null, mapper, 20) {
            @Override
            String fetchPage(String site, int page) {
                pages.add(page);
                return body;
            }
        };
    }

    @Test
    void mapsTheFixtureRows() {
        List<Job> jobs = serving(FixtureSupport.fixture("capgemini-in-en-list.json"))
                .fetchAllPages("in-en", company, FetchFilter.none());

        assertEquals(5, jobs.size());
        Job first = jobs.get(0);
        assertEquals(AtsPlatform.CAPGEMINI, first.getAtsPlatform());
        assertEquals("569641-en_GB_SAPBTP", first.getExternalId());
        assertEquals("SAP MM Functional Consultant", first.getTitle());
        assertTrue(first.getApplyUrl().startsWith("https://careers.capgemini.com/job/"));
        assertEquals("Mumbai (ex Bombay), Gandhinagar, Pune, Bangalore", first.getLocation());
        assertEquals(Instant.parse("2026-09-30T14:37:37Z"), first.getPlatformPostedAt());
        assertEquals("Capgemini", first.getDepartment());
        assertTrue(first.getDescription().startsWith("Choosing Capgemini"));
        assertFalse(first.getRawJson().contains("\"description\":"), "HTML description is dropped from raw JSON");
        assertTrue(first.getRawJson().contains("description_stripped"));

        assertEquals(List.of("Capgemini", "Capgemini Engineering", "Capgemini Invent", "Capgemini", "Capgemini"),
                jobs.stream().map(Job::getDepartment).toList());
    }

    @Test
    void previewIsOneCallOnPageOne() {
        BoardPreview preview = serving(FixtureSupport.fixture("capgemini-in-en-list.json")).previewBoard(company);

        assertEquals(List.of(1), pages);
        assertEquals(708, preview.jobCount());
        assertEquals("SAP MM Functional Consultant", preview.sampleTitles().get(0));
    }

    @Test
    void anUnknownSiteIsRejectedAtAddTime() {
        CapgeminiFetcher fetcher = serving(FixtureSupport.fixture("capgemini-unknown-country.json"));
        Company bogus = FixtureSupport.company("Capgemini", AtsPlatform.CAPGEMINI, "zz-zz");

        assertEquals(0, fetcher.previewBoard(bogus).jobCount());
        assertThrows(AtsFetchException.class, () -> fetcher.validateBoard(bogus));
        // And once watched, an empty site is an ordinary empty fetch.
        assertTrue(fetcher.fetchAllPages("zz-zz", bogus, FetchFilter.none()).isEmpty());
    }

    @Test
    void anInvalidTokenMakesNoRequest() {
        CapgeminiFetcher fetcher = serving("{}");
        for (String token : new String[]{"in", "in-en-x", "in/en", "in-en&x=1", ""}) {
            Company bad = FixtureSupport.company("Capgemini", AtsPlatform.CAPGEMINI, token);
            assertThrows(AtsFetchException.class, () -> fetcher.fetch(bad, FetchFilter.none()));
        }
        assertTrue(pages.isEmpty());
    }

    @Test
    void aMissingDataArrayIsAFailure() {
        assertThrows(AtsFetchException.class, () -> serving("{\"error\":\"boom\"}")
                .fetchAllPages("in-en", company, FetchFilter.none()));
        assertThrows(AtsFetchException.class, () -> serving("not json")
                .fetchAllPages("in-en", company, FetchFilter.none()));
    }

    @Test
    void skipsKnownAndTooOldPostings() {
        // indexed_at in the fixture: 09-30, 08-21, 10-26, 10-16, 10-01.
        FetchFilter filter = new FetchFilter(Set.of("579796-en_GB_SAPBTP"), Instant.parse("2026-10-10T00:00:00Z"));

        List<String> ids = serving(FixtureSupport.fixture("capgemini-in-en-list.json"))
                .fetchAllPages("in-en", company, filter).stream().map(Job::getExternalId).toList();

        assertEquals(List.of("544988-en_GB_SAPBTP"), ids);
    }

    @Test
    void onlyKeepsHttpsCapgeminiApplyLinks() {
        assertNotNull(CapgeminiFetcher.safeApplyUrl("https://careers.capgemini.com/job/x/1/?feedId=1"));
        assertNotNull(CapgeminiFetcher.safeApplyUrl("https://www.capgemini.com/in-en/jobs/1/"));
        assertNull(CapgeminiFetcher.safeApplyUrl("http://careers.capgemini.com/job/x/1/"));
        assertNull(CapgeminiFetcher.safeApplyUrl("https://evil.example/capgemini.com"));
        assertNull(CapgeminiFetcher.safeApplyUrl("https://notcapgemini.com/job"));
        assertNull(CapgeminiFetcher.safeApplyUrl("https://careers.capgemini.com@evil.example/"));
        assertNull(CapgeminiFetcher.safeApplyUrl("javascript:alert(1)"));
        assertNull(CapgeminiFetcher.safeApplyUrl(""));
    }

    @Test
    void aDeletedRowIsSkipped() throws Exception {
        String row = "{\"id\":\"1\",\"title\":\"T\",\"apply_job_url\":\"https://careers.capgemini.com/job/1/\","
                + "\"deleted_at\":\"2026-11-01T00:00:00.000Z\"}";
        assertTrue(new CapgeminiFetcher(null, mapper, 20).mapJob(mapper.readTree(row), company).isEmpty());
    }

    // ---- paging ----

    /** A site of {@code count} rows, all fresh, 1-based pages. */
    private CapgeminiFetcher board(int count, int maxPages) {
        return new CapgeminiFetcher(null, mapper, maxPages) {
            @Override
            String fetchPage(String site, int page) {
                pages.add(page);
                int offset = (page - 1) * PAGE_SIZE;
                int rows = Math.max(0, Math.min(PAGE_SIZE, count - offset));
                StringBuilder sb = new StringBuilder("{\"count\":" + count + ",\"data\":[");
                for (int i = 0; i < rows; i++) {
                    if (i > 0) {
                        sb.append(',');
                    }
                    sb.append("{\"id\":\"").append(offset + i)
                            .append("\",\"title\":\"T\",\"apply_job_url\":\"https://careers.capgemini.com/job/")
                            .append(offset + i).append("/\",\"indexed_at\":\"").append(Instant.now()).append("\"}");
                }
                return sb.append("]}").toString();
            }
        };
    }

    @Test
    void readsEveryPageStartingFromOne() {
        List<Job> jobs = board(708, 20).fetchAllPages("in-en", company, FetchFilter.none());

        assertEquals(708, jobs.size());
        assertEquals(List.of(1, 2, 3, 4, 5, 6, 7, 8), pages);
    }

    @Test
    void anExactMultipleOfThePageSizeStopsWithoutAnEmptyPage() {
        board(200, 20).fetchAllPages("in-en", company, FetchFilter.none());

        assertEquals(List.of(1, 2), pages);
    }

    @Test
    void stopsAtThePageCap() {
        List<Job> jobs = board(5000, 3).fetchAllPages("in-en", company, FetchFilter.none());

        assertEquals(List.of(1, 2, 3), pages);
        assertEquals(300, jobs.size());
    }
}
