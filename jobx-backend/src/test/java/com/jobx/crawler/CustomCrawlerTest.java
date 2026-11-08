package com.jobx.crawler;

import com.jobx.enums.CrawlMode;
import com.jobx.resolve.SafeUrlFetcher;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CustomCrawlerTest {

    /** A real SafeUrlFetcher: the guard refuses before any socket is opened. */
    private final CustomCrawler realGuard = CrawlerTestSupport.crawler(new SafeUrlFetcher(1000, 1000));

    @Test
    void neverFetchesANonPublicCareersUrl() {
        for (String url : new String[]{"http://127.0.0.1/careers", "http://169.254.169.254/latest",
                "http://[::1]/jobs", "http://10.0.0.5/careers"}) {
            assertEquals(CustomCrawler.Status.UNSAFE,
                    realGuard.read(url, CrawlMode.STATIC, BrowserRenderer.Lane.BACKGROUND).status(), url);
            assertEquals(CustomCrawler.Status.UNSAFE,
                    realGuard.discover(url, BrowserRenderer.Lane.INTERACTIVE).status(), url);
        }
    }

    @Test
    void aNonWebUrlIsUnsafeWithoutAnyRequest() {
        SafeUrlFetcher fetcher = mock(SafeUrlFetcher.class);
        CustomCrawler crawler = CrawlerTestSupport.crawler(fetcher);

        assertEquals(CustomCrawler.Status.UNSAFE,
                crawler.read("file:///etc/passwd", CrawlMode.STATIC, BrowserRenderer.Lane.BACKGROUND).status());
        verifyNoInteractions(fetcher);
    }

    @Test
    void theBrowserRefusesPrivateTargetsToo() {
        assertFalse(BrowserRenderer.isAllowedTarget("http://127.0.0.1/"));
        assertFalse(BrowserRenderer.isAllowedTarget("http://169.254.169.254/latest/meta-data"));
        assertFalse(BrowserRenderer.isAllowedTarget("file:///etc/passwd"));
        assertFalse(BrowserRenderer.isAllowedTarget("ws://example.com/socket"));
        assertTrue(BrowserRenderer.isAllowedTarget("data:text/html,hi"));
    }

    @Test
    void robotsDisallowStopsTheFetch() {
        SafeUrlFetcher fetcher = mock(SafeUrlFetcher.class);
        when(fetcher.fetchStatus("https://acme.example/robots.txt"))
                .thenReturn(Optional.of(new SafeUrlFetcher.StatusPage(200, "User-agent: *\nDisallow: /careers\n")));
        CustomCrawler crawler = CrawlerTestSupport.crawler(fetcher);

        CustomCrawler.Outcome outcome =
                crawler.read("https://acme.example/careers", CrawlMode.STATIC, BrowserRenderer.Lane.BACKGROUND);

        assertEquals(CustomCrawler.Status.ROBOTS_DISALLOWED, outcome.status());
        verify(fetcher, never()).fetchPage(anyString());
        assertTrue(crawler.fetchDetail("https://acme.example/careers/jobs/1").isEmpty());
    }

    @Test
    void aRenderBoardIsUnreachableWhileRenderingIsOff() {
        SafeUrlFetcher fetcher = mock(SafeUrlFetcher.class);
        CustomCrawler crawler = CrawlerTestSupport.crawler(fetcher);

        assertEquals(CustomCrawler.Status.UNREACHABLE,
                crawler.read("https://acme.example/careers", CrawlMode.RENDER, BrowserRenderer.Lane.BACKGROUND).status());
        verify(fetcher, never()).fetchPage(anyString());
    }

    /** Static shell with a filter empty-state and a "Loading" placeholder; the list arrives in JS. */
    private static final String JS_SHELL = "<!doctype html><html><head><title>Careers | Acme</title></head><body>"
            + "<h1>Open jobs</h1><div id=\"jobs\">Loading</div>"
            + "<p>We do not have any open positions for the filters you've selected.</p></body></html>";

    private static final String NO_OPENINGS_PAGE = "<!doctype html><html><head><title>Careers</title></head><body>"
            + "<h1>Careers</h1><p>There are currently no open positions. Please check back later.</p></body></html>";

    private static CustomCrawler renderingCrawler(SafeUrlFetcher fetcher, BrowserRenderer renderer) {
        return new CustomCrawler(fetcher, new RobotsTxt(fetcher), renderer);
    }

    @Test
    void aStaticNoOpeningsShellIsStillRenderedAndItsJobsWin() {
        SafeUrlFetcher fetcher = mock(SafeUrlFetcher.class);
        URI page = URI.create("https://acme.example/careers");
        when(fetcher.fetchPage("https://acme.example/careers"))
                .thenReturn(Optional.of(new SafeUrlFetcher.FetchedPage(page, JS_SHELL)));
        BrowserRenderer renderer = mock(BrowserRenderer.class);
        when(renderer.isEnabled()).thenReturn(true);
        when(renderer.render(anyString(), any())).thenReturn(Optional.of(new BrowserRenderer.Rendered(
                page, CareerPageExtractorTest.fixture("static-listing.html"))));

        CustomCrawler.Outcome outcome = renderingCrawler(fetcher, renderer)
                .discover("https://acme.example/careers", BrowserRenderer.Lane.INTERACTIVE);

        assertEquals(CustomCrawler.Status.JOBS, outcome.status());
        assertEquals(CrawlMode.RENDER, outcome.mode());
        assertEquals(4, outcome.jobs().size());
    }

    @Test
    void aGenuinelyEmptyPageKeepsItsStaticVerdictAfterTheRender() {
        SafeUrlFetcher fetcher = mock(SafeUrlFetcher.class);
        URI page = URI.create("https://acme.example/careers");
        SafeUrlFetcher.FetchedPage fetched = new SafeUrlFetcher.FetchedPage(page, NO_OPENINGS_PAGE);
        BrowserRenderer renderer = mock(BrowserRenderer.class);
        when(renderer.isEnabled()).thenReturn(true);
        when(renderer.render(anyString(), any()))
                .thenReturn(Optional.of(new BrowserRenderer.Rendered(page, NO_OPENINGS_PAGE)));

        CustomCrawler.Outcome outcome = renderingCrawler(fetcher, renderer)
                .discover(fetched, BrowserRenderer.Lane.INTERACTIVE);

        assertEquals(CustomCrawler.Status.NO_OPENINGS, outcome.status());
        assertEquals(CrawlMode.STATIC, outcome.mode(), "an empty board is polled with a plain GET");
    }

    @Test
    void aFilterEmptyStateIsNotANoOpeningsPage() {
        CustomCrawler.Outcome outcome = CustomCrawler.analyse(
                URI.create("https://acme.example/careers"), JS_SHELL, CrawlMode.STATIC);

        // Unreadable without a browser: fail loudly, never a healthy empty board.
        assertEquals(CustomCrawler.Status.NOTHING_RECOGNISED, outcome.status());
        assertEquals(CustomCrawler.Status.NO_OPENINGS, CustomCrawler.analyse(
                URI.create("https://acme.example/careers"), NO_OPENINGS_PAGE, CrawlMode.STATIC).status());
        // A search box after the sentence ends doesn't turn "not hiring" into a filter state.
        assertEquals(CustomCrawler.Status.NO_OPENINGS, CustomCrawler.analyse(
                URI.create("https://acme.example/careers"),
                "<html><body><p>We have no open positions. Search our blog for news.</p></body></html>",
                CrawlMode.STATIC).status());
    }

    @Test
    void discoverReadsAStaticPage() {
        SafeUrlFetcher fetcher = mock(SafeUrlFetcher.class);
        URI page = URI.create("https://acme.example/careers");
        when(fetcher.fetchPage("https://acme.example/careers")).thenReturn(Optional.of(
                new SafeUrlFetcher.FetchedPage(page, CareerPageExtractorTest.fixture("static-listing.html"))));

        CustomCrawler.Outcome outcome =
                CrawlerTestSupport.crawler(fetcher).discover("https://acme.example/careers", BrowserRenderer.Lane.INTERACTIVE);

        assertEquals(CustomCrawler.Status.JOBS, outcome.status());
        assertEquals(CrawlMode.STATIC, outcome.mode());
        assertEquals(4, outcome.jobs().size());
    }

    private static SafeUrlFetcher robotsRefusing(String path) {
        SafeUrlFetcher fetcher = mock(SafeUrlFetcher.class);
        when(fetcher.fetchStatus("https://acme.example/robots.txt"))
                .thenReturn(Optional.of(new SafeUrlFetcher.StatusPage(200, "User-agent: *\nDisallow: " + path + "\n")));
        return fetcher;
    }

    @Test
    void aStaticReadThatRedirectsOntoADisallowedPathIsRefused() {
        SafeUrlFetcher fetcher = robotsRefusing("/private");
        when(fetcher.fetchPage("https://acme.example/careers")).thenReturn(Optional.of(new SafeUrlFetcher.FetchedPage(
                URI.create("https://acme.example/private/jobs"), CareerPageExtractorTest.fixture("static-listing.html"))));
        CustomCrawler crawler = CrawlerTestSupport.crawler(fetcher);

        assertEquals(CustomCrawler.Status.ROBOTS_DISALLOWED,
                crawler.read("https://acme.example/careers", CrawlMode.STATIC, BrowserRenderer.Lane.BACKGROUND).status());
        assertEquals(CustomCrawler.Status.ROBOTS_DISALLOWED,
                crawler.discover("https://acme.example/careers", BrowserRenderer.Lane.INTERACTIVE).status());
    }

    @Test
    void aRenderedReadThatRedirectsOntoADisallowedPathIsRefused() {
        SafeUrlFetcher fetcher = robotsRefusing("/private");
        BrowserRenderer renderer = mock(BrowserRenderer.class);
        when(renderer.isEnabled()).thenReturn(true);
        when(renderer.render(anyString(), any())).thenReturn(Optional.of(new BrowserRenderer.Rendered(
                URI.create("https://acme.example/private/jobs"), CareerPageExtractorTest.fixture("static-listing.html"))));
        CustomCrawler crawler = renderingCrawler(fetcher, renderer);

        // acme.example does not resolve, so RENDER's own target check would refuse it first;
        // the render-lane redirect check is exercised through render() instead.
        assertTrue(crawler.render(URI.create("https://acme.example/careers"), BrowserRenderer.Lane.INTERACTIVE).isEmpty());
    }

    @Test
    void aDetailPageRobotsRefusesIsReportedAsRefusedAndNeverFetched() {
        SafeUrlFetcher fetcher = robotsRefusing("/careers/jobs/secret");
        CustomCrawler crawler = CrawlerTestSupport.crawler(fetcher);

        assertFalse(crawler.isDetailAllowed("https://acme.example/careers/jobs/secret-1"));
        assertTrue(crawler.isDetailAllowed("https://acme.example/careers/jobs/2"));
        assertTrue(crawler.fetchDetail("https://acme.example/careers/jobs/secret-1").isEmpty());
        verify(fetcher, never()).fetchPage("https://acme.example/careers/jobs/secret-1");
    }
}
