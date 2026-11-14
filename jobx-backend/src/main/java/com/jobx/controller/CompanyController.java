package com.jobx.controller;

import com.jobx.dto.CatalogCompanyResponse;
import com.jobx.dto.CatalogResponse;
import com.jobx.dto.CompanySearchResponse;
import com.jobx.entity.User;
import com.jobx.repository.CompanyRepository;
import com.jobx.repository.WatchedCompanyRepository;
import com.jobx.resolve.CompanyResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The add-company typeahead.
 *
 * Since V4 the companies table is a registry of boards that have been proven
 * real — every row is one somebody successfully added and Jobx has fetched — so
 * searching it is the cheapest and most certain way to add a company: no ATS
 * call, no URL to find, no guessing. It also compounds, because every user who
 * adds a board makes it a one-click add for the next.
 *
 * Deliberately exposes boards across all users. They are public job boards, and
 * the response carries nothing about who watches them beyond whether the caller
 * does.
 */
@RestController
@RequestMapping("/companies")
@RequiredArgsConstructor
public class CompanyController {

    private final CompanyResolver companyResolver;
    private final CompanyRepository companyRepository;
    private final WatchedCompanyRepository watchedCompanyRepository;

    /**
     * Beta mode (beta-company-list.md). Field-injected, like the gate in
     * WatchlistController, so constructor-built tests default to open mode.
     */
    @Value("${jobx.catalog.curated:false}")
    private boolean curated;

    /**
     * Boards whose name or token contains {@code q}. Runs on keystrokes, so it
     * never touches the network; a query shorter than two characters returns
     * nothing rather than the whole table.
     */
    @GetMapping("/search")
    public List<CompanySearchResponse> search(@AuthenticationPrincipal User user,
                                              @RequestParam(name = "q", required = false) String q) {
        return companyResolver.search(user, q);
    }

    /**
     * The featured companies, for the beta "Choose companies" picker, with
     * whether the caller already watches each. Database only, no network.
     * The list is returned in open mode too; {@code curated} tells the
     * dashboard which add flow to show.
     */
    @GetMapping("/catalog")
    public CatalogResponse catalog(@AuthenticationPrincipal User user) {
        Set<UUID> watched = watchedCompanyRepository.findByUser(user).stream()
                .map(w -> w.getCompany().getId())
                .collect(Collectors.toSet());
        List<CatalogCompanyResponse> companies = companyRepository.findByFeaturedTrueOrderByDisplayNameAsc()
                .stream()
                .map(c -> CatalogCompanyResponse.from(c, watched.contains(c.getId())))
                .toList();
        return new CatalogResponse(curated, companies);
    }
}
