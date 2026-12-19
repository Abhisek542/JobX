package com.jobx.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.*;

class RateLimitFilterTest {

    private static final int MAX_ATTEMPTS = 3;
    private static final int RESOLVE_MAX_ATTEMPTS = 5;

    private RateLimitFilter filter;

    @BeforeEach
    void setUp() {
        // Wide window so the test can't straddle a boundary
        // Resolve gets a distinct budget so the per-endpoint tests below can tell
        // the two limiters apart.
        filter = new RateLimitFilter(MAX_ATTEMPTS, 3600, RESOLVE_MAX_ATTEMPTS, 3600);
    }

    private MockHttpServletResponse request(String ip, String path) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setRequestURI(path);
        request.setRemoteAddr(ip);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    void allowsUpToMaxThenRejectsWith429() throws Exception {
        for (int i = 0; i < MAX_ATTEMPTS; i++) {
            assertEquals(200, request("1.2.3.4", "/auth/google").getStatus());
        }

        MockHttpServletResponse rejected = request("1.2.3.4", "/auth/google");
        assertEquals(429, rejected.getStatus());
        assertNotNull(rejected.getHeader("Retry-After"));
        // ApiError-shaped body
        assertTrue(rejected.getContentAsString().contains("\"code\":\"rate_limited\""));
    }

    @Test
    void budgetIsPerIp() throws Exception {
        for (int i = 0; i < MAX_ATTEMPTS; i++) {
            request("1.2.3.4", "/auth/google");
        }
        assertEquals(429, request("1.2.3.4", "/auth/google").getStatus());

        // A different caller is unaffected
        assertEquals(200, request("5.6.7.8", "/auth/google").getStatus());
    }

    @Test
    void budgetIsPerEndpoint() throws Exception {
        for (int i = 0; i < MAX_ATTEMPTS; i++) {
            request("1.2.3.4", "/auth/google");
        }
        assertEquals(429, request("1.2.3.4", "/auth/google").getStatus());

        // Logout has its own budget
        assertEquals(200, request("1.2.3.4", "/auth/logout").getStatus());
    }

    @Test
    void nonAuthPathsAreNeverLimited() throws Exception {
        for (int i = 0; i < MAX_ATTEMPTS * 3; i++) {
            assertEquals(200, request("1.2.3.4", "/matches").getStatus());
        }
    }

    @Test
    void resolveHasItsOwnBudget() throws Exception {
        // Exhausting the auth budget must not touch resolution's.
        for (int i = 0; i < MAX_ATTEMPTS; i++) {
            request("1.2.3.4", "/auth/google");
        }
        assertEquals(429, request("1.2.3.4", "/auth/google").getStatus());

        for (int i = 0; i < RESOLVE_MAX_ATTEMPTS; i++) {
            assertEquals(200, request("1.2.3.4", "/watchlist/resolve").getStatus());
        }
        assertEquals(429, request("1.2.3.4", "/watchlist/resolve").getStatus());
    }

    /**
     * The typeahead-pick preview carries a company id in its path. Keying the
     * window on the full path would give every id a fresh budget of live ATS
     * calls, so every path under /watchlist/resolve spends one shared budget.
     */
    @Test
    void resolveBudgetIsSharedAcrossCompanyIdsAndTheNameResolve() throws Exception {
        for (int i = 0; i < RESOLVE_MAX_ATTEMPTS - 1; i++) {
            assertEquals(200, request("1.2.3.4",
                    "/watchlist/resolve/catalog/00000000-0000-0000-0000-00000000000" + i).getStatus());
        }
        assertEquals(200, request("1.2.3.4", "/watchlist/resolve").getStatus());

        assertEquals(429, request("1.2.3.4",
                "/watchlist/resolve/catalog/11111111-1111-1111-1111-111111111111").getStatus());
        assertEquals(429, request("1.2.3.4", "/watchlist/resolve").getStatus());
        // Still per IP
        assertEquals(200, request("5.6.7.8",
                "/watchlist/resolve/catalog/11111111-1111-1111-1111-111111111111").getStatus());
    }

    @Test
    void otherWatchlistRoutesAreNotLimited() throws Exception {
        // Only /watchlist/resolve makes outbound calls on the caller's behalf.
        // Adding, listing and checking companies must stay unthrottled.
        for (int i = 0; i < RESOLVE_MAX_ATTEMPTS * 3; i++) {
            assertEquals(200, request("1.2.3.4", "/watchlist").getStatus());
        }
    }
}
