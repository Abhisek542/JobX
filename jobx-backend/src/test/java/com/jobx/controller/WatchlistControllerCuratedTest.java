package com.jobx.controller;

import com.jobx.dto.MoveWatchRequest;
import com.jobx.dto.ResolveRequest;
import com.jobx.dto.WatchedCompanyRequest;
import com.jobx.dto.WatchedCompanyResponse;
import com.jobx.entity.Company;
import com.jobx.entity.User;
import com.jobx.entity.WatchedCompany;
import com.jobx.enums.AtsPlatform;
import com.jobx.enums.ResolveMode;
import com.jobx.fetcher.AtsFetcher;
import com.jobx.fetcher.FetcherRegistry;
import com.jobx.repository.CompanyRepository;
import com.jobx.repository.MatchRepository;
import com.jobx.repository.UnsupportedBoardRequestRepository;
import com.jobx.repository.WatchedCompanyRepository;
import com.jobx.resolve.CompanyResolver;
import com.jobx.scheduler.FetchScheduler;
import com.jobx.service.MatchingService;
import com.jobx.service.WatchlistService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Beta curated mode (beta-company-list.md step 6): only featured companies can
 * be watched, and resolve, catalog preview and move are closed.
 */
class WatchlistControllerCuratedTest {

    private WatchedCompanyRepository watchedCompanyRepository;
    private CompanyRepository companyRepository;
    private CompanyResolver companyResolver;
    private AtsFetcher fetcher;
    private WatchlistController controller;
    private User user;

    @BeforeEach
    void setUp() {
        watchedCompanyRepository = mock(WatchedCompanyRepository.class);
        companyRepository = mock(CompanyRepository.class);
        companyResolver = mock(CompanyResolver.class);
        MatchRepository matchRepository = mock(MatchRepository.class);
        FetcherRegistry fetcherRegistry = mock(FetcherRegistry.class);
        fetcher = mock(AtsFetcher.class);
        when(fetcherRegistry.getFetcher(any())).thenReturn(Optional.of(fetcher));

        WatchlistService watchlistService = new WatchlistService(companyRepository,
                watchedCompanyRepository, mock(MatchingService.class), matchRepository);
        controller = new WatchlistController(watchedCompanyRepository, companyRepository,
                matchRepository, watchlistService, mock(FetchScheduler.class), fetcherRegistry,
                companyResolver, mock(UnsupportedBoardRequestRepository.class), 300_000);
        ReflectionTestUtils.setField(controller, "curated", true);

        user = new User();
        user.setId(UUID.randomUUID());
        when(watchedCompanyRepository.saveAndFlush(any(WatchedCompany.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    private static Company company(String name, AtsPlatform platform, String token, boolean featured) {
        Company c = new Company();
        c.setId(UUID.randomUUID());
        c.setDisplayName(name);
        c.setAtsPlatform(platform);
        c.setBoardToken(token);
        c.setFeatured(featured);
        return c;
    }

    private static void assertForbidden(Runnable call) {
        ResponseStatusException e = assertThrows(ResponseStatusException.class, call::run);
        assertEquals(HttpStatus.FORBIDDEN, e.getStatusCode());
        assertEquals(WatchlistController.CURATED_ONLY, e.getReason());
    }

    @Test
    void addingAFeaturedCompanyJoinsItWithoutAnAtsCall() throws Exception {
        Company notion = company("Notion", AtsPlatform.ASHBY, "notion", true);
        when(companyRepository.findByAtsPlatformAndBoardToken(AtsPlatform.ASHBY, "notion"))
                .thenReturn(Optional.of(notion));

        WatchedCompanyResponse response = controller.add(user,
                new WatchedCompanyRequest("Notion", AtsPlatform.ASHBY, "notion", null));

        assertEquals("Notion", response.companyName());
        verify(fetcher, never()).validateBoard(any());
        verify(companyRepository, never()).saveAndFlush(any(Company.class));
    }

    @Test
    void featuredLookupFallsBackToOtherCasing() {
        Company sprinto = company("Sprinto", AtsPlatform.LEVER, "Sprinto", true);
        when(companyRepository.findByAtsPlatformAndBoardToken(AtsPlatform.LEVER, "sprinto"))
                .thenReturn(Optional.empty());
        when(companyRepository.findByPlatformAndTokenIgnoreCase(AtsPlatform.LEVER, "sprinto"))
                .thenReturn(Optional.of(sprinto));

        assertEquals("Sprinto", controller.add(user,
                new WatchedCompanyRequest("Sprinto", AtsPlatform.LEVER, "sprinto", null)).companyName());
    }

    @Test
    void addingAKnownButUnfeaturedBoardIsForbidden() throws Exception {
        Company jazz = company("Some JazzHR", AtsPlatform.JAZZHR, "somejazz", false);
        when(companyRepository.findByAtsPlatformAndBoardToken(AtsPlatform.JAZZHR, "somejazz"))
                .thenReturn(Optional.of(jazz));

        assertForbidden(() -> controller.add(user,
                new WatchedCompanyRequest("Some JazzHR", AtsPlatform.JAZZHR, "somejazz", null)));
        verify(fetcher, never()).validateBoard(any());
        verify(watchedCompanyRepository, never()).saveAndFlush(any());
    }

    @Test
    void addingAnUnknownBoardIsForbiddenAndCreatesNothing() throws Exception {
        when(companyRepository.findByAtsPlatformAndBoardToken(any(), any())).thenReturn(Optional.empty());
        when(companyRepository.findByPlatformAndTokenIgnoreCase(any(), any())).thenReturn(Optional.empty());

        assertForbidden(() -> controller.add(user,
                new WatchedCompanyRequest("TCS", AtsPlatform.GREENHOUSE, "tcs", null)));
        verify(fetcher, never()).validateBoard(any());
        verify(companyRepository, never()).saveAndFlush(any(Company.class));
    }

    @Test
    void resolveIsForbidden() {
        assertForbidden(() -> controller.resolve(user, new ResolveRequest(ResolveMode.URL, "http://169.254.169.254")));
        verifyNoInteractions(companyResolver);
    }

    @Test
    void resolveCatalogIsForbidden() {
        assertForbidden(() -> controller.resolveCatalog(user, UUID.randomUUID()));
        verifyNoInteractions(companyResolver);
    }

    @Test
    void moveIsForbidden() {
        assertForbidden(() -> controller.move(UUID.randomUUID(), user,
                new MoveWatchRequest(AtsPlatform.GREENHOUSE, "elsewhere")));
        verifyNoInteractions(watchedCompanyRepository);
    }

    @Test
    void openModeStillCreatesAnUnknownBoard() throws Exception {
        ReflectionTestUtils.setField(controller, "curated", false);
        when(companyRepository.findByAtsPlatformAndBoardToken(any(), any())).thenReturn(Optional.empty());
        when(companyRepository.findByPlatformAndTokenIgnoreCase(any(), any())).thenReturn(Optional.empty());
        when(companyRepository.saveAndFlush(any(Company.class))).thenAnswer(inv -> inv.getArgument(0));

        controller.add(user, new WatchedCompanyRequest("Acme", AtsPlatform.GREENHOUSE, "acme", null));

        verify(fetcher).validateBoard(any());
        verify(companyRepository).saveAndFlush(any(Company.class));
    }
}
