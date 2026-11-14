package com.jobx.dto;

import java.util.List;

/**
 * GET /companies/catalog. {@code curated} is jobx.catalog.curated, so the
 * dashboard reads the mode from here rather than keeping a copy of the flag.
 */
public record CatalogResponse(boolean curated, List<CatalogCompanyResponse> companies) {
}
