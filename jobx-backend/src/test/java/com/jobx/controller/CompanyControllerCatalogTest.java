package com.jobx.controller;

import com.jobx.dto.CatalogCompanyResponse;
import com.jobx.dto.CatalogResponse;
import com.jobx.entity.Company;
import com.jobx.entity.User;
import com.jobx.entity.WatchedCompany;
import com.jobx.enums.AtsPlatform;
import com.jobx.repository.CompanyRepository;
import com.jobx.repository.WatchedCompanyRepository;
import com.jobx.resolve.CompanyResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** GET /companies/catalog: the featured list, the mode flag, and alreadyWatched. */
class CompanyControllerCatalogTest {

    private CompanyRepository companyRepository;
    private WatchedCompanyRepository watchedCompanyRepository;
    private CompanyResolver companyResolver;
    private CompanyController controller;
    private User user;

    @BeforeEach
    void setUp() {
        companyRepository = mock(CompanyRepository.class);
        watchedCompanyRepository = mock(WatchedCompanyRepository.class);
        companyResolver = mock(CompanyResolver.class);
        controller = new CompanyController(companyResolver, companyRepository, watchedCompanyRepository);
        user = new User();
        user.setId(UUID.randomUUID());
    }

    private static Company company(String name, AtsPlatform platform, String token) {
        Company c = new Company();
        c.setId(UUID.randomUUID());
        c.setDisplayName(name);
        c.setAtsPlatform(platform);
        c.setBoardToken(token);
        c.setFeatured(true);
        return c;
    }

    @Test
    void listsFeaturedCompaniesAndMarksTheOnesTheCallerWatches() {
        Company atlan = company("Atlan", AtsPlatform.ASHBY, "atlan");
        Company groww = company("Groww", AtsPlatform.GREENHOUSE, "groww");
        when(companyRepository.findByFeaturedTrueOrderByDisplayNameAsc()).thenReturn(List.of(atlan, groww));
        WatchedCompany watch = new WatchedCompany();
        watch.setUser(user);
        watch.setCompany(groww);
        when(watchedCompanyRepository.findByUser(user)).thenReturn(List.of(watch));
        ReflectionTestUtils.setField(controller, "curated", true);

        CatalogResponse response = controller.catalog(user);

        assertTrue(response.curated());
        assertEquals(List.of(
                new CatalogCompanyResponse(atlan.getId(), "Atlan", AtsPlatform.ASHBY, "atlan", false),
                new CatalogCompanyResponse(groww.getId(), "Groww", AtsPlatform.GREENHOUSE, "groww", true)),
                response.companies());
        verifyNoInteractions(companyResolver);
    }

    @Test
    void reportsOpenModeByDefault() {
        when(companyRepository.findByFeaturedTrueOrderByDisplayNameAsc()).thenReturn(List.of());
        when(watchedCompanyRepository.findByUser(user)).thenReturn(List.of());

        CatalogResponse response = controller.catalog(user);

        assertFalse(response.curated());
        assertTrue(response.companies().isEmpty());
    }
}
