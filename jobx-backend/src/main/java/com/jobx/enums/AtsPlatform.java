package com.jobx.enums;

/**
 * Every ATS Jobx can recognise. Recognising a platform is not the same as
 * watching it: only platforms with a registered {@code AtsFetcher} can be
 * watched (see {@code FetcherRegistry}). The next-wave platforms below are
 * recognised by {@code AtsUrlParser} so the add-company flow can name them
 * honestly, and each gains a fetcher in its own PR (jobx-backend/new-ats-add.md).
 */
public enum AtsPlatform {
    GREENHOUSE,
    LEVER,
    ASHBY,
    WORKABLE,
    SMARTRECRUITERS,
    WORKDAY,
    RIPPLING,
    BAMBOOHR,
    JOBVITE,
    JAZZHR,
    ICIMS,
    GUSTO,
    /**
     * Avature career portals, which usually sit on the CUSTOMER's own domain
     * (usijobs.deloitte.com). The token is {@code host/portal}; every request
     * goes through SafeUrlFetcher's address guard (add-missing-companies PR 4).
     */
    AVATURE,
    /**
     * Amazon's own job search (amazon.jobs), not an ATS: one company, one JSON
     * API. The board token is an ISO-3 country code ({@code IND}).
     */
    AMAZON,
    /**
     * Capgemini's own job search API, not an ATS. The board token is a
     * country site code ({@code in-en}).
     */
    CAPGEMINI,
    /**
     * SAP SuccessFactors Recruiting Marketing ("RMK", formerly jobs2web) career
     * sites, on the CUSTOMER's own domain (careers-inc.nttdata.com). The token
     * is the hostname; every request goes through SafeUrlFetcher, as for
     * Avature (add-missing-companies batch 2, PR 6).
     */
    SUCCESSFACTORS,
    /**
     * Cognizant's own careers site, not an ATS. The board token is an ISO-2
     * country ({@code IN}) mapped to its site and filter in BoardTokens
     * (add-missing-companies batch 2, PR 7).
     */
    COGNIZANT,
    /**
     * A careers page on the company's own site, read by the smart crawler
     * (add-company PR E). The board token is the canonical careers URL. Never
     * probed, never offered in the manual form, and labelled "Crawled" in the feed.
     */
    CUSTOM,
    UNSUPPORTED // no recognised platform
}
