package com.jobx.fetcher.avature;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobx.entity.Company;
import com.jobx.entity.Job;
import com.jobx.enums.AtsPlatform;
import com.jobx.fetcher.AtsFetchException;
import com.jobx.fetcher.BoardPreview;
import com.jobx.fetcher.BoardTokens.AvatureToken;
import com.jobx.fetcher.FetchFilter;
import com.jobx.fetcher.FixtureSupport;
import com.jobx.resolve.SafeUrlFetcher;
import com.jobx.resolve.SafeUrlFetcher.ServedPage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Instant;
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
 * Mapping, paging, filter and dead-board tests against real Deloitte USI
 * pages captured 2026-11-14: the first list page (10 of 617), the last page
 * (7 cards), the page past the end ("No jobs found") and one posting.
 */
class AvatureFetcherTest {

    private static final String TOKEN = "usijobs.deloitte.com/careersusi";
    private static final AvatureToken AV = AvatureToken.parse(TOKEN);
    private static final Pattern OFFSET = Pattern.compile("jobOffset=(\\d+)");
    private static final Pattern DETAIL_ID = Pattern.compile("/JobDetail/(\\d+)$");

    /** The first page's ids, newest first, as captured. */
    private static final List<String> PAGE0_IDS = List.of(
            "375347", "375224", "375213", "375212", "375208", "375207", "375189", "375184", "375183", "375181");

    private Company company;
    private final List<String> requested = new ArrayList<>();
    private final List<String> detailIds = new ArrayList<>();

    @BeforeEach
    void setUp() {
        company = FixtureSupport.company("Deloitte USI", AtsPlatform.AVATURE, TOKEN);
    }

    private static ServedPage page(int status, String finalUrl, String body) {
        return new ServedPage(URI.create(finalUrl), status, body);
    }

    private static ServedPage ok(String fixture) {
        return page(200, "https://usijobs.deloitte.com/en_US/careersusi/SearchJobs/",
                FixtureSupport.fixture(fixture));
    }

    /**
     * A fetcher whose HTTP is {@code answer}: list pages by URL, details by id.
     * robots.txt allows everything unless {@code robotsAllow} says otherwise.
     */
    private AvatureFetcher fetcher(Function<String, Optional<ServedPage>> answer, boolean robotsAllow, int maxPages) {
        return new AvatureFetcher(null, null, new ObjectMapper(), maxPages) {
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

    /** Page 0 is the real first page; later pages are synthetic, ids continuing downward. */
    private Optional<ServedPage> board(String url, int total, String datePosted) {
        Matcher detail = DETAIL_ID.matcher(url);
        if (detail.find()) {
            String html = FixtureSupport.fixture("avature-deloitteusi-detail.html")
                    .replace("\"datePosted\": \"2026-11-11\"", "\"datePosted\": \"" + datePosted + "\"");
            return Optional.of(page(200, url, html));
        }
        Matcher offset = OFFSET.matcher(url);
        int n = offset.find() ? Integer.parseInt(offset.group(1)) : 0;
        if (n == 0) {
            return Optional.of(ok("avature-deloitteusi-list-p0.html"));
        }
        return Optional.of(page(200, url, syntheticPage(n, total)));
    }

    private static String syntheticPage(int offset, int total) {
        StringBuilder html = new StringBuilder("""
                <html><head><meta name="avature.portal.urlPath" content="careersUSI"/>
                <meta name="avature.portal.lang" content="en_US"/></head><body>""");
        for (int i = 0; i < AvatureFetcher.PAGE_SIZE && offset + i < total; i++) {
            int id = 370000 - offset - i;
            html.append("<article class=\"article--result \" data-total=\"").append(total).append("\">")
                    .append("<a href=\"https://usijobs.deloitte.com/en_US/careersUSI/JobDetail/Job-").append(id)
                    .append("/").append(id).append("\" class=\"link\">Role ").append(id).append("</a>")
                    .append("<div class=\"article__header__text__subtitle\"><span>Deloitte</span> | ")
                    .append("<span>Pune, India</span></div></article>");
        }
        if (offset >= total) {
            html.append("<article class=\"article article--result--nojobs\">No jobs found</article>");
        }
        return html.append("</body></html>").toString();
    }

    private AvatureFetcher plain() {
        return fetcher(url -> Optional.empty(), true, 70);
    }

    // ------------------------------------------------------------------ list

    @Test
    void readsTheFirstPage() {
        AvatureFetcher.ListPage list = plain().parseList(
                FixtureSupport.fixture("avature-deloitteusi-list-p0.html"), AV);

        assertEquals("en_US", list.locale());
        assertEquals(617, list.total());
        assertEquals(PAGE0_IDS, list.cards().stream().map(AvatureFetcher.Card::id).toList());

        AvatureFetcher.Card card = list.cards().stream().filter(c -> c.id().equals("375189")).findFirst().orElseThrow();
        assertEquals("Specialist- MSA & Pricing- Hyderabad", card.title());
        assertEquals("Hyderabad, Telangana, India", card.location());
    }

    @Test
    void readsTheLastPartialPage() {
        AvatureFetcher.ListPage list = plain().parseList(
                FixtureSupport.fixture("avature-deloitteusi-list-last.html"), AV);
        assertEquals(7, list.cards().size());
    }

    @Test
    void aPageWithTheNoJobsMarkerIsEmpty() {
        AvatureFetcher.ListPage list = plain().parseList(
                FixtureSupport.fixture("avature-deloitteusi-list-nojobs.html"), AV);
        assertTrue(list.cards().isEmpty());
    }

    @Test
    void aPortalPageWithNoCardsAndNoMarkerFailsLoudly() {
        String html = "<html><head><meta name=\"avature.portal.urlPath\" content=\"careersUSI\"/>"
                + "<meta name=\"avature.portal.lang\" content=\"en_US\"/></head><body><p>Redesign</p></body></html>";
        assertThrows(AtsFetchException.class, () -> plain().parseList(html, AV));
    }

    @Test
    void aPageThatIsNotThisAvaturePortalIsRefused() {
        // Any public page could be named by a token; only a real portal is read.
        assertThrows(AtsFetchException.class, () -> plain().parseList("<html><body>Hello</body></html>", AV));
        String otherPortal = FixtureSupport.fixture("avature-deloitteusi-list-p0.html");
        assertThrows(AtsFetchException.class,
                () -> plain().parseList(otherPortal, AvatureToken.parse("usijobs.deloitte.com/careers")));
    }

    @Test
    void onlyNumericJobDetailLinksBecomeCards() {
        String html = """
                <html><head><meta name="avature.portal.urlPath" content="careersUSI"/>
                <meta name="avature.portal.lang" content="en_US"/></head><body>
                <article class="article--result"><a href="https://usijobs.deloitte.com/en_US/careersUSI/JobDetail/x/../admin">a</a></article>
                <article class="article--result"><a href="https://usijobs.deloitte.com/en_US/careersUSI/JobDetail/x/12?y=1">b</a></article>
                <article class="article--result"><a href="https://usijobs.deloitte.com/en_US/careersUSI/JobDetail/Engineer/42">Engineer</a></article>
                </body></html>""";
        assertEquals(List.of("42"), plain().parseList(html, AV).cards().stream().map(AvatureFetcher.Card::id).toList());
    }

    // ---------------------------------------------------------------- detail

    @Test
    void mapsTheDetailPage() {
        Job job = new Job();
        job.setLocation("Hyderabad, Telangana, India");

        assertTrue(plain().applyDetail(FixtureSupport.fixture("avature-deloitteusi-detail.html"), job));

        assertEquals(Instant.parse("2026-11-11T00:00:00Z"), job.getPlatformPostedAt());
        assertTrue(job.getDescription().startsWith("Join Deloitte"), job.getDescription());
        assertFalse(job.getDescription().contains("<"));
        assertEquals("Hyderabad, Telangana, India", job.getLocation()); // the blank JSON-LD address doesn't overwrite
        assertNotNull(job.getRawJson());
    }

    @Test
    void aDetailPageWithoutJobPostingIsNotApplied() {
        assertFalse(plain().applyDetail("<html><body>Error</body></html>", new Job()));
    }

    @Test
    void datePostedForms() {
        assertEquals(Optional.of(Instant.parse("2026-11-11T00:00:00Z")), AvatureFetcher.parseDatePosted("2026-11-11"));
        assertEquals(Optional.of(Instant.parse("2026-11-11T05:30:00Z")),
                AvatureFetcher.parseDatePosted("2026-11-11T11:00:00+05:30"));
        assertEquals(Optional.empty(), AvatureFetcher.parseDatePosted("yesterday"));
        assertEquals(Optional.empty(), AvatureFetcher.parseDatePosted(""));
    }

    // ----------------------------------------------------------------- fetch

    @Test
    void fetchMapsJobsWithRebuiltUrls() {
        String today = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString();
        AvatureFetcher fetcher = fetcher(url -> board(url, 10, today), true, 70);

        List<Job> jobs = fetcher.fetch(company, FetchFilter.none());

        assertEquals(10, jobs.size());
        Job job = jobs.stream().filter(j -> j.getExternalId().equals("375189")).findFirst().orElseThrow();
        assertEquals(AtsPlatform.AVATURE, job.getAtsPlatform());
        assertEquals("Specialist- MSA & Pricing- Hyderabad", job.getTitle());
        assertEquals("https://usijobs.deloitte.com/en_US/careersusi/JobDetail/375189", job.getApplyUrl());
        assertNotNull(job.getFirstSeenAt());
        // The first page learns the locale through the locale-less URL; details use it.
        assertEquals("https://usijobs.deloitte.com/careersusi/SearchJobs/?jobOffset=0", requested.get(0));
    }

    @Test
    void knownPostingsCostNoDetailCallAndTwoQuietPagesStopPaging() {
        String today = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString();
        Set<String> known = new HashSet<>(PAGE0_IDS);
        for (int id = 370000; id > 369980; id--) {
            known.add(String.valueOf(id));
        }
        AvatureFetcher fetcher = fetcher(url -> board(url, 617, today), true, 70);

        List<Job> jobs = fetcher.fetch(company, new FetchFilter(known, Instant.MIN));

        assertTrue(jobs.isEmpty());
        assertTrue(detailIds.isEmpty(), "known postings must not cost a detail call");
        // Page 0 and page 1 are all known: two quiet pages, then stop — not 62 pages.
        assertEquals(2, requested.size(), requested.toString());
    }

    @Test
    void tooOldPostingsStopPagingAndAreRememberedAcrossCycles() {
        AvatureFetcher fetcher = fetcher(url -> board(url, 617, "2020-01-01"), true, 70);
        FetchFilter filter = new FetchFilter(Set.of(), Instant.parse("2026-01-01T00:00:00Z"));

        assertTrue(fetcher.fetch(company, filter).isEmpty());
        assertEquals(20, detailIds.size(), "two stale pages of details, then stop");
        assertEquals(22, requested.size());

        detailIds.clear();
        requested.clear();
        assertTrue(fetcher.fetch(company, filter).isEmpty());
        assertTrue(detailIds.isEmpty(), "stale postings are paid for once, not every cycle");
    }

    @Test
    void aFailedDetailIsSkippedAndKeepsPagingAlive() {
        String today = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString();
        AvatureFetcher fetcher = fetcher(url -> url.endsWith("/375189")
                ? Optional.of(page(500, url, null))
                : board(url, 10, today), true, 70);

        List<Job> jobs = fetcher.fetch(company, FetchFilter.none());

        assertEquals(9, jobs.size());
        assertTrue(jobs.stream().noneMatch(j -> j.getExternalId().equals("375189")));
    }

    @Test
    void thePageCapBoundsPaging() {
        String today = java.time.LocalDate.now(java.time.ZoneOffset.UTC).toString();
        AvatureFetcher fetcher = fetcher(url -> board(url, 617, today), true, 3);

        assertEquals(30, fetcher.fetch(company, FetchFilter.none()).size());
    }

    // ------------------------------------------------------- dead and refused

    @Test
    void anUnknownPortalIsADeadBoard() {
        AvatureFetcher fetcher = fetcher(url -> Optional.of(page(404, url, null)), true, 70);
        AtsFetchException e = assertThrows(AtsFetchException.class, () -> fetcher.fetch(company, FetchFilter.none()));
        assertTrue(e.getMessage().contains("does not exist"), e.getMessage());
        assertThrows(AtsFetchException.class, () -> fetcher.previewBoard(company));
    }

    @Test
    void noAnswerIsAFailedFetchNotAnEmptyBoard() {
        AvatureFetcher fetcher = fetcher(url -> Optional.empty(), true, 70);
        assertThrows(AtsFetchException.class, () -> fetcher.fetch(company, FetchFilter.none()));
    }

    @Test
    void aRedirectOffTheTokensHostIsRefused() {
        AvatureFetcher fetcher = fetcher(url -> Optional.of(page(200, "https://elsewhere.example.com/x",
                FixtureSupport.fixture("avature-deloitteusi-list-p0.html"))), true, 70);
        AtsFetchException e = assertThrows(AtsFetchException.class, () -> fetcher.previewBoard(company));
        assertTrue(e.getMessage().contains("redirected off its host"), e.getMessage());
    }

    @Test
    void robotsTxtIsHonouredOnFetchAndAtAddTime() {
        AvatureFetcher fetcher = fetcher(url -> board(url, 10, "2026-11-11"), false, 70);
        assertThrows(AtsFetchException.class, () -> fetcher.fetch(company, FetchFilter.none()));
        assertThrows(AtsFetchException.class, () -> fetcher.validateBoard(company));
        assertTrue(requested.isEmpty(), "nothing is requested once robots.txt says no");
    }

    @Test
    void aHostileTokenIsRejectedBeforeAnyRequest() {
        AvatureFetcher fetcher = fetcher(url -> board(url, 10, "2026-11-11"), true, 70);
        for (String token : List.of("127.0.0.1/careers", "localhost/careers", "evil.com#/careers", "a.com/../x")) {
            Company hostile = FixtureSupport.company("x", AtsPlatform.AVATURE, token);
            assertThrows(AtsFetchException.class, () -> fetcher.previewBoard(hostile), token);
            assertThrows(AtsFetchException.class, () -> fetcher.fetch(hostile, FetchFilter.none()), token);
        }
        assertTrue(requested.isEmpty());
    }

    @Test
    void anAddressSafeUrlFetcherRefusesIsAFailedFetch() {
        // SafeUrlFetcher's guard (tested in SafeUrlFetcherTest) throws for a
        // private or loopback target; here that must surface as a failed board.
        AvatureFetcher fetcher = fetcher(url -> {
            throw new SafeUrlFetcher.UnsafeUrlException("that address is not on the public internet");
        }, true, 70);
        AtsFetchException e = assertThrows(AtsFetchException.class, () -> fetcher.previewBoard(company));
        assertTrue(e.getMessage().contains("not a fetchable address"), e.getMessage());
    }

    // --------------------------------------------------------------- preview

    @Test
    void previewIsOneListRequestWithTheBoardTotal() {
        AvatureFetcher fetcher = fetcher(url -> board(url, 617, "2026-11-11"), true, 70);

        BoardPreview preview = fetcher.previewBoard(company);

        assertEquals(1, requested.size());
        assertEquals(617, preview.jobCount());
        assertEquals("Deloitte", preview.displayName());
        assertEquals(3, preview.sampleTitles().size());
        assertTrue(fetcher.distinguishesMissingBoard());
    }

    @Test
    void displayNameComesFromTheCustomersDomainOnly() {
        assertEquals("Deloitte", AvatureFetcher.displayName(AV));
        assertNull(AvatureFetcher.displayName(AvatureToken.parse("deloitteus.avature.net/careers")));
    }
}
