package com.jobx.fetcher.successfactors;

import com.jobx.entity.Company;
import com.jobx.entity.Job;
import com.jobx.enums.AtsPlatform;
import com.jobx.fetcher.AtsFetchException;
import com.jobx.fetcher.BoardPreview;
import com.jobx.fetcher.FetchFilter;
import com.jobx.fetcher.FixtureSupport;
import com.jobx.resolve.SafeUrlFetcher;
import com.jobx.resolve.SafeUrlFetcher.ServedPage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Mapping, paging, filter and dead-board tests against real NTT DATA pages
 * captured 2026-11-15: the first list page (25 of 1,362, newest first), an
 * empty search ("There are currently no open positions") and one posting.
 */
class SuccessFactorsFetcherTest {

    private static final String HOST = "careers-inc.nttdata.com";
    private static final Pattern STARTROW = Pattern.compile("startrow=(\\d+)");
    private static final Pattern DETAIL_ID = Pattern.compile("/job/x/(\\d+)/$");
    private static final DateTimeFormatter LIST_DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH);

    private Company company;
    private final List<String> requested = new ArrayList<>();
    private final List<String> detailIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        company = FixtureSupport.company("NTT DATA", AtsPlatform.SUCCESSFACTORS, HOST);
    }

    private static ServedPage page(int status, String url, String body) {
        return new ServedPage(URI.create(url), status, body);
    }

    private SuccessFactorsFetcher fetcher(Function<String, Optional<ServedPage>> answer, boolean robotsAllow,
                                          int maxPages) {
        return new SuccessFactorsFetcher(null, null, maxPages) {
            @Override
            Optional<ServedPage> fetchPage(String url) {
                requested.add(url);
                Matcher detail = DETAIL_ID.matcher(url);
                if (detail.find()) {
                    detailIds.add(detail.group(1));
                }
                return answer.apply(url);
            }

            @Override
            boolean allowedByRobots(String url) {
                return robotsAllow;
            }

            @Override
            void pause() {
            }
        };
    }

    private SuccessFactorsFetcher plain() {
        return fetcher(url -> Optional.empty(), true, 60);
    }

    /**
     * A synthetic board: {@code total} rows, newest first, row i posted
     * {@code i / perDay} days before today. Details are the real posting.
     */
    private static Optional<ServedPage> board(String url, int total, int perDay) {
        if (DETAIL_ID.matcher(url).find()) {
            return Optional.of(page(200, url, FixtureSupport.fixture("successfactors-nttdata-detail.html")));
        }
        Matcher m = STARTROW.matcher(url);
        int offset = m.find() ? Integer.parseInt(m.group(1)) : 0;
        StringBuilder html = new StringBuilder("<html><head><title>NTT DATA  Services Jobs</title>"
                + "<script>j2w.init({ 'q': '' });</script></head><body>"
                + "<span class=\"paginationLabel\">Results <b>1 – 25</b> of <b>" + total + "</b></span><table>");
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        for (int i = offset; i < Math.min(total, offset + SuccessFactorsFetcher.PAGE_SIZE); i++) {
            int id = 1_500_000_000 - i;
            html.append("<tr class=\"data-row\"><td class=\"colTitle\"><a href=\"/job/Pune-Role/").append(id)
                    .append("/\" class=\"jobTitle-link\">Role ").append(id).append("</a></td>")
                    .append("<td class=\"colLocation\"><span class=\"jobLocation\">Pune, MH, IN</span></td>")
                    .append("<td class=\"colDate\"><span class=\"jobDate\">")
                    .append(today.minusDays(i / perDay).format(LIST_DATE)).append("</span></td></tr>");
        }
        return Optional.of(page(200, url, html.append("</table></body></html>").toString()));
    }

    // ------------------------------------------------------------------ list

    @Test
    void readsTheFirstPage() {
        SuccessFactorsFetcher.ListPage list = plain().parseList(
                FixtureSupport.fixture("successfactors-nttdata-list-p0.html"), HOST);

        assertEquals(1362, list.total());
        assertEquals(25, list.rows().size());
        assertEquals("NTT DATA Services", list.siteName());

        SuccessFactorsFetcher.Row first = list.rows().get(0);
        assertEquals("1409577800", first.id());
        assertEquals("AI Strategy & GTM Consultant - Insurance", first.title());

        SuccessFactorsFetcher.Row row = list.rows().stream()
                .filter(r -> r.id().equals("1402389400")).findFirst().orElseThrow();
        assertEquals("Sr. SCM Functional SME NetSuite", row.title());
        assertEquals("Hyderabad, TG, IN", row.location());
        assertEquals(Instant.parse("2026-11-15T00:00:00Z"), row.postedAt());
        assertTrue(list.rows().stream().allMatch(r -> r.postedAt() != null));
    }

    @Test
    void anEmptySearchIsAnEmptyBoard() {
        SuccessFactorsFetcher.ListPage list = plain().parseList(
                FixtureSupport.fixture("successfactors-nttdata-list-empty.html"), HOST);
        assertTrue(list.rows().isEmpty());
    }

    @Test
    void aSitePageWithNoRowsAndNoMarkerFailsLoudly() {
        String html = "<html><script>j2w.init({});</script><body><p>Redesign</p></body></html>";
        assertThrows(AtsFetchException.class, () -> plain().parseList(html, HOST));
    }

    @Test
    void aPageThatIsNotSuccessFactorsIsRefused() {
        assertThrows(AtsFetchException.class, () -> plain().parseList("<html><body>Hello</body></html>", HOST));
    }

    @Test
    void onlyNumericJobLinksBecomeRows() {
        String html = """
                <html><script>j2w.init({});</script><body><table>
                <tr class="data-row"><td><a class="jobTitle-link" href="/job/x/../admin/">a</a></td></tr>
                <tr class="data-row"><td><a class="jobTitle-link" href="https://evil.example.com/job/x/12/">b</a></td></tr>
                <tr class="data-row"><td><a class="jobTitle-link" href="/job/Engineer/42/">Engineer</a></td></tr>
                </table></body></html>""";
        assertEquals(List.of("42"),
                plain().parseList(html, HOST).rows().stream().map(SuccessFactorsFetcher.Row::id).toList());
    }

    @Test
    void listDates() {
        assertEquals(Optional.of(Instant.parse("2026-11-04T00:00:00Z")),
                SuccessFactorsFetcher.parseListDate(" Nov 4, 2026\n "));
        assertEquals(Optional.empty(), SuccessFactorsFetcher.parseListDate("yesterday"));
        assertEquals(Optional.empty(), SuccessFactorsFetcher.parseListDate(""));
    }

    // ---------------------------------------------------------------- detail

    @Test
    void mapsTheDetailPage() {
        Job job = new Job();
        plain().applyDetail(FixtureSupport.fixture("successfactors-nttdata-detail.html"), job);
        assertNotNull(job.getDescription());
        assertTrue(job.getDescription().length() > 200, job.getDescription());
        assertFalse(job.getDescription().contains("<"));
    }

    @Test
    void aDetailPageWithoutADescriptionThrows() {
        assertThrows(AtsFetchException.class, () -> plain().applyDetail("<html><body>Error</body></html>", new Job()));
    }

    // ----------------------------------------------------------------- fetch

    @Test
    void fetchMapsJobsWithRebuiltUrls() {
        SuccessFactorsFetcher fetcher = fetcher(url -> board(url, 10, 100), true, 60);

        List<Job> jobs = fetcher.fetch(company, FetchFilter.none());

        assertEquals(10, jobs.size());
        Job job = jobs.get(0);
        assertEquals(AtsPlatform.SUCCESSFACTORS, job.getAtsPlatform());
        assertEquals("1500000000", job.getExternalId());
        assertEquals("Role 1500000000", job.getTitle());
        assertEquals("Pune, MH, IN", job.getLocation());
        assertEquals("https://careers-inc.nttdata.com/job/x/1500000000/", job.getApplyUrl());
        assertEquals(LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant(), job.getPlatformPostedAt());
        assertNotNull(job.getDescription());
        assertNotNull(job.getFirstSeenAt());
        assertEquals(SuccessFactorsFetcher.listUrl(HOST, 0), requested.get(0));
    }

    @Test
    void pagingStopsAtTheFirstRowPastTheTtlWithNoDetailCallForIt() {
        // 20 a day, 1,000 rows: a 6-day window is 120 rows, about five pages.
        SuccessFactorsFetcher fetcher = fetcher(url -> board(url, 1000, 20), true, 60);
        Instant cutoff = LocalDate.now(ZoneOffset.UTC).minusDays(5).atStartOfDay(ZoneOffset.UTC).toInstant();

        List<Job> jobs = fetcher.fetch(company, new FetchFilter(Set.of(), cutoff));

        assertEquals(120, jobs.size());
        assertEquals(120, detailIds.size(), "nothing past the TTL costs a detail call");
        assertEquals(5 + 120, requested.size(), "five list pages, not forty");
    }

    @Test
    void knownPostingsCostNoDetailCall() {
        Set<String> known = new HashSet<>();
        for (int i = 0; i < 10; i++) {
            known.add(String.valueOf(1_500_000_000 - i));
        }
        SuccessFactorsFetcher fetcher = fetcher(url -> board(url, 12, 100), true, 60);

        List<Job> jobs = fetcher.fetch(company, new FetchFilter(known, Instant.MIN));

        assertEquals(2, jobs.size());
        assertEquals(2, detailIds.size());
    }

    @Test
    void twoFullyKnownPagesStopPaging() {
        Set<String> known = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            known.add(String.valueOf(1_500_000_000 - i));
        }
        SuccessFactorsFetcher fetcher = fetcher(url -> board(url, 1000, 1000), true, 60);

        assertTrue(fetcher.fetch(company, new FetchFilter(known, Instant.MIN)).isEmpty());
        assertTrue(detailIds.isEmpty());
        assertEquals(2, requested.size(), "two quiet pages, then stop: not forty");
    }

    @Test
    void aFailedDetailIsSkippedForRetry() {
        SuccessFactorsFetcher fetcher = fetcher(url -> url.contains("/1499999997/")
                ? Optional.of(page(302, url, ""))
                : board(url, 10, 100), true, 60);

        List<Job> jobs = fetcher.fetch(company, FetchFilter.none());

        assertEquals(9, jobs.size());
        assertTrue(jobs.stream().noneMatch(j -> j.getExternalId().equals("1499999997")));
    }

    @Test
    void thePageCapBoundsPaging() {
        SuccessFactorsFetcher fetcher = fetcher(url -> board(url, 1000, 1000), true, 2);
        assertEquals(50, fetcher.fetch(company, FetchFilter.none()).size());
    }

    // ------------------------------------------------------- dead and refused

    @Test
    void aMissingSiteIsADeadBoard() {
        SuccessFactorsFetcher fetcher = fetcher(url -> Optional.of(page(404, url, "")), true, 60);
        AtsFetchException e = assertThrows(AtsFetchException.class, () -> fetcher.fetch(company, FetchFilter.none()));
        assertTrue(e.getMessage().contains("does not exist"), e.getMessage());
    }

    @Test
    void noAnswerIsAFailedFetchNotAnEmptyBoard() {
        assertThrows(AtsFetchException.class, () -> plain().fetch(company, FetchFilter.none()));
    }

    @Test
    void aRedirectOffTheHostIsRefused() {
        SuccessFactorsFetcher fetcher = fetcher(url -> Optional.of(page(200, "https://elsewhere.example.com/x",
                FixtureSupport.fixture("successfactors-nttdata-list-p0.html"))), true, 60);
        AtsFetchException e = assertThrows(AtsFetchException.class, () -> fetcher.previewBoard(company));
        assertTrue(e.getMessage().contains("redirected off its host"), e.getMessage());
    }

    @Test
    void robotsTxtIsHonouredOnFetchAndAtAddTime() {
        SuccessFactorsFetcher fetcher = fetcher(url -> board(url, 10, 100), false, 60);
        assertThrows(AtsFetchException.class, () -> fetcher.fetch(company, FetchFilter.none()));
        assertThrows(AtsFetchException.class, () -> fetcher.validateBoard(company));
        assertTrue(requested.isEmpty(), "nothing is requested once robots.txt says no");
    }

    @Test
    void aHostileTokenIsRejectedBeforeAnyRequest() {
        SuccessFactorsFetcher fetcher = fetcher(url -> board(url, 10, 100), true, 60);
        for (String token : List.of("127.0.0.1", "localhost", "evil.com#x", "a.com/../x", "a.com:8080", "u@a.com")) {
            Company hostile = FixtureSupport.company("x", AtsPlatform.SUCCESSFACTORS, token);
            assertThrows(AtsFetchException.class, () -> fetcher.previewBoard(hostile), token);
            assertThrows(AtsFetchException.class, () -> fetcher.fetch(hostile, FetchFilter.none()), token);
        }
        assertTrue(requested.isEmpty());
    }

    @Test
    void anAddressSafeUrlFetcherRefusesIsAFailedFetch() {
        SuccessFactorsFetcher fetcher = fetcher(url -> {
            throw new SafeUrlFetcher.UnsafeUrlException("that address is not on the public internet");
        }, true, 60);
        AtsFetchException e = assertThrows(AtsFetchException.class, () -> fetcher.previewBoard(company));
        assertTrue(e.getMessage().contains("not a fetchable address"), e.getMessage());
    }

    // --------------------------------------------------------------- preview

    @Test
    void previewIsOneListRequestWithTheBoardTotal() {
        SuccessFactorsFetcher fetcher = fetcher(url -> Optional.of(page(200, url,
                FixtureSupport.fixture("successfactors-nttdata-list-p0.html"))), true, 60);

        BoardPreview preview = fetcher.previewBoard(company);

        assertEquals(1, requested.size());
        assertEquals(1362, preview.jobCount());
        assertEquals("NTT DATA Services", preview.displayName());
        assertEquals(3, preview.sampleTitles().size());
    }
}
