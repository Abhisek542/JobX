package com.jobx.fetcher.cognizant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobx.entity.Company;
import com.jobx.entity.Job;
import com.jobx.enums.AtsPlatform;
import com.jobx.fetcher.AtsFetchException;
import com.jobx.fetcher.BoardPreview;
import com.jobx.fetcher.BoardTokens;
import com.jobx.fetcher.BoardTokens.CognizantCountry;
import com.jobx.fetcher.FetchFilter;
import com.jobx.fetcher.FixtureSupport;
import com.jobx.resolve.SafeUrlFetcher.ServedPage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Mapping, paging, filter and dead-board tests against real Cognizant India
 * pages captured 2026-11-15: list page 1 (50 of 558), the last page (8 cards),
 * the page past the end, a "no results" page and one posting.
 */
class CognizantFetcherTest {

    private static final CognizantCountry IN = BoardTokens.requireCognizantCountry("IN");
    private static final Pattern PAGE = Pattern.compile("[?&]page=(\\d+)");
    private static final Pattern DETAIL_ID = Pattern.compile("/jobs/(\\d+)/[a-z0-9-]+/$");

    private Company company;
    private final List<String> requested = new ArrayList<>();
    private final List<String> detailIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        company = FixtureSupport.company("Cognizant", AtsPlatform.COGNIZANT, "IN");
    }

    private static ServedPage page(int status, String url, String body) {
        return new ServedPage(URI.create(url), status, body);
    }

    private CognizantFetcher fetcher(Function<String, Optional<ServedPage>> answer, boolean robotsAllow, int maxPages) {
        return new CognizantFetcher(null, null, new ObjectMapper(), maxPages) {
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

    private CognizantFetcher plain() {
        return fetcher(url -> Optional.empty(), true, 40);
    }

    /** A synthetic board of {@code total} cards, every detail dated {@code datePosted}. */
    private static Optional<ServedPage> board(String url, int total, String datePosted) {
        if (DETAIL_ID.matcher(url).find()) {
            String html = FixtureSupport.fixture("cognizant-in-detail.html")
                    .replace("\"datePosted\":\"2026-11-14\"", "\"datePosted\":\"" + datePosted + "\"");
            return Optional.of(page(200, url, html));
        }
        Matcher m = PAGE.matcher(url);
        int pageNo = m.find() ? Integer.parseInt(m.group(1)) : 1;
        StringBuilder html = new StringBuilder("<html><body><div class=\"grid job-listing\" "
                + "id=\"js-job-search-results\" data-results=\"" + total + "\">");
        int from = (pageNo - 1) * CognizantFetcher.PAGE_SIZE;
        for (int i = from; i < Math.min(total, from + CognizantFetcher.PAGE_SIZE); i++) {
            String id = String.format("%011d", 70_000_000L + i);
            html.append("<div class=\"card card-job\" data-id=\"").append(id).append("\"><div class=\"card-body\">")
                    .append("<h2 class=\"card-title\"><a class=\"stretched-link js-view-job\" href=\"/india-en/jobs/")
                    .append(id).append("/role-").append(i).append("/\">Role ").append(i).append("</a></h2>")
                    .append("<ul class=\"list-inline job-meta\"><li class=\"list-inline-item\">Pune, Maharashtra, India</li>")
                    .append("<li class=\"list-inline-item\">Digital</li></ul></div></div>");
        }
        return Optional.of(page(200, url, html.append("</div></body></html>").toString()));
    }

    // ------------------------------------------------------------------ list

    @Test
    void readsTheFirstPage() {
        CognizantFetcher.ListPage list = plain().parseList(FixtureSupport.fixture("cognizant-in-list-p1.html"), IN, 1);

        assertEquals(558, list.total());
        assertEquals(50, list.cards().size());

        CognizantFetcher.Card card = list.cards().get(0);
        assertEquals("00070228321", card.id());
        assertEquals("sap-vistex-functional", card.slug());
        assertEquals("SAP Vistex Functional", card.title());
        assertEquals("Hyderabad, Telangana, India", card.location());
        assertEquals("Technology & Engineering", card.category());
    }

    @Test
    void readsTheLastPartialPageAndThePagePastTheEnd() {
        assertEquals(8, plain().parseList(FixtureSupport.fixture("cognizant-in-list-last.html"), IN, 12).cards().size());
        assertTrue(plain().parseList(FixtureSupport.fixture("cognizant-in-list-past.html"), IN, 13).cards().isEmpty());
    }

    @Test
    void theNoResultsPageIsEmpty() {
        assertTrue(plain().parseList(FixtureSupport.fixture("cognizant-in-list-noresults.html"), IN, 1).cards().isEmpty());
    }

    @Test
    void aPageWithNoCardsInsideTheTotalFailsLoudly() {
        // The past-the-end page is only empty because of its page number.
        String past = FixtureSupport.fixture("cognizant-in-list-past.html");
        assertThrows(AtsFetchException.class, () -> plain().parseList(past, IN, 2));
        assertThrows(AtsFetchException.class, () -> plain().parseList("<html><body>Redesign</body></html>", IN, 1));
    }

    @Test
    void onlyWellFormedJobLinksBecomeCards() {
        String html = """
                <html><body><div id="js-job-search-results" data-results="3">
                <div class="card-job" data-id="1"><a class="js-view-job" href="/india-en/jobs/1/../admin/">a</a></div>
                <div class="card-job" data-id="2"><a class="js-view-job" href="https://evil.example.com/india-en/jobs/2/x/">b</a></div>
                <div class="card-job" data-id="9"><a class="js-view-job" href="/india-en/jobs/3/x/">c</a></div>
                <div class="card-job" data-id="42"><a class="js-view-job" href="/india-en/jobs/42/engineer/">Engineer</a></div>
                </div></body></html>""";
        assertEquals(List.of("42"),
                plain().parseList(html, IN, 1).cards().stream().map(CognizantFetcher.Card::id).toList());
    }

    // ---------------------------------------------------------------- detail

    @Test
    void mapsTheDetailPage() {
        Job job = new Job();
        assertTrue(plain().applyDetail(FixtureSupport.fixture("cognizant-in-detail.html"), job));

        assertEquals(Instant.parse("2026-11-14T00:00:00Z"), job.getPlatformPostedAt());
        assertNotNull(job.getDescription());
        assertFalse(job.getDescription().contains("<"));
        assertEquals("Full-time", job.getEmploymentType());
        assertNotNull(job.getRawJson());
    }

    @Test
    void aDetailPageWithoutJobPostingIsNotApplied() {
        assertFalse(plain().applyDetail("<html><body>Error</body></html>", new Job()));
    }

    // ----------------------------------------------------------------- fetch

    @Test
    void fetchReadsEveryPageAndMapsJobs() {
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        CognizantFetcher fetcher = fetcher(url -> board(url, 120, today), true, 40);

        List<Job> jobs = fetcher.fetch(company, FetchFilter.none());

        assertEquals(120, jobs.size());
        Job job = jobs.get(0);
        assertEquals(AtsPlatform.COGNIZANT, job.getAtsPlatform());
        assertEquals("00070000000", job.getExternalId());
        assertEquals("Role 0", job.getTitle());
        assertEquals("Pune, Maharashtra, India", job.getLocation());
        assertEquals("Digital", job.getTeam());
        assertEquals("https://careers.cognizant.com/india-en/jobs/00070000000/role-0/", job.getApplyUrl());
        assertNotNull(job.getFirstSeenAt());
        assertEquals("https://careers.cognizant.com/india-en/jobs/?cname=India&ccode=IN&pagesize=50&page=1",
                requested.get(0));
    }

    @Test
    void knownPostingsCostNoDetailCall() {
        Set<String> known = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            known.add(String.format("%011d", 70_000_000L + i));
        }
        CognizantFetcher fetcher = fetcher(url -> board(url, 120, LocalDate.now(ZoneOffset.UTC).toString()), true, 40);

        List<Job> jobs = fetcher.fetch(company, new FetchFilter(known, Instant.MIN));

        assertEquals(20, jobs.size());
        assertEquals(20, detailIds.size());
        assertEquals(3 + 20, requested.size(), "every list page is read: the list has no date order");
    }

    @Test
    void tooOldPostingsArePaidForOnceAcrossCycles() {
        CognizantFetcher fetcher = fetcher(url -> board(url, 60, "2020-01-01"), true, 40);
        FetchFilter filter = new FetchFilter(Set.of(), Instant.parse("2026-01-01T00:00:00Z"));

        assertTrue(fetcher.fetch(company, filter).isEmpty());
        assertEquals(60, detailIds.size());

        detailIds.clear();
        assertTrue(fetcher.fetch(company, filter).isEmpty());
        assertTrue(detailIds.isEmpty(), "stale postings are paid for once, not every cycle");
    }

    @Test
    void aFailedDetailIsSkippedForRetry() {
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        CognizantFetcher fetcher = fetcher(url -> url.contains("/00070000003/")
                ? Optional.of(page(404, url, "gone"))
                : board(url, 10, today), true, 40);

        List<Job> jobs = fetcher.fetch(company, FetchFilter.none());

        assertEquals(9, jobs.size());
    }

    @Test
    void thePageCapBoundsPaging() {
        CognizantFetcher fetcher = fetcher(url -> board(url, 558, LocalDate.now(ZoneOffset.UTC).toString()), true, 2);
        assertEquals(100, fetcher.fetch(company, FetchFilter.none()).size());
    }

    // ------------------------------------------------------- dead and refused

    @Test
    void aCloudflareChallengeIsAFailedFetch() {
        CognizantFetcher fetcher = fetcher(url -> Optional.of(page(403, url,
                "<html><head><title>Just a moment...</title></head></html>")), true, 40);
        AtsFetchException e = assertThrows(AtsFetchException.class, () -> fetcher.fetch(company, FetchFilter.none()));
        assertTrue(e.getMessage().contains("Cloudflare"), e.getMessage());
    }

    @Test
    void noAnswerIsAFailedFetchNotAnEmptyBoard() {
        assertThrows(AtsFetchException.class, () -> plain().fetch(company, FetchFilter.none()));
    }

    @Test
    void aRedirectOffTheHostIsRefused() {
        CognizantFetcher fetcher = fetcher(url -> Optional.of(page(200, "https://elsewhere.example.com/x",
                FixtureSupport.fixture("cognizant-in-list-p1.html"))), true, 40);
        assertThrows(AtsFetchException.class, () -> fetcher.previewBoard(company));
    }

    @Test
    void robotsTxtIsHonouredOnFetchAndAtAddTime() {
        CognizantFetcher fetcher = fetcher(url -> board(url, 10, "2026-11-14"), false, 40);
        assertThrows(AtsFetchException.class, () -> fetcher.fetch(company, FetchFilter.none()));
        assertThrows(AtsFetchException.class, () -> fetcher.validateBoard(company));
        assertTrue(requested.isEmpty());
    }

    @Test
    void anUnknownCountryIsRejectedBeforeAnyRequest() {
        CognizantFetcher fetcher = fetcher(url -> board(url, 10, "2026-11-14"), true, 40);
        for (String token : List.of("US", "IND", "india-en", "IN&x=1", "")) {
            Company bad = FixtureSupport.company("Cognizant", AtsPlatform.COGNIZANT, token);
            assertThrows(AtsFetchException.class, () -> fetcher.fetch(bad, FetchFilter.none()), token);
        }
        assertTrue(requested.isEmpty());
    }

    // --------------------------------------------------------------- preview

    @Test
    void previewIsOneListRequest() {
        CognizantFetcher fetcher = fetcher(url -> Optional.of(page(200, url,
                FixtureSupport.fixture("cognizant-in-list-p1.html"))), true, 40);

        BoardPreview preview = fetcher.previewBoard(company);

        assertEquals(1, requested.size());
        assertEquals(558, preview.jobCount());
        assertEquals("Cognizant", preview.displayName());
        assertEquals(List.of("SAP Vistex Functional", "SAP Vistex Functional"),
                preview.sampleTitles().subList(0, 2));
    }
}
