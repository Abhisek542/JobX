package com.jobx.dto;

import com.jobx.entity.Company;
import com.jobx.enums.AtsPlatform;

import java.util.UUID;

/**
 * One featured company in the beta "Choose companies" list. Same shape as
 * {@link CompanySearchResponse}, so picking one is an ordinary POST /watchlist
 * with its platform and token.
 */
public record CatalogCompanyResponse(
        UUID companyId,
        String companyName,
        AtsPlatform atsPlatform,
        String boardToken,
        boolean alreadyWatched) {

    public static CatalogCompanyResponse from(Company company, boolean alreadyWatched) {
        return new CatalogCompanyResponse(company.getId(), company.getDisplayName(),
                company.getAtsPlatform(), company.getBoardToken(), alreadyWatched);
    }
}
