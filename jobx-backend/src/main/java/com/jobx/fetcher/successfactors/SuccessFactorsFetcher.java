package com.jobx.fetcher.successfactors;

import com.jobx.crawler.RobotsTxt;
import com.jobx.entity.Company;
import com.jobx.entity.Job;
import com.jobx.enums.AtsPlatform;
import com.jobx.fetcher.AtsFetchException;
import com.jobx.fetcher.AtsFetcher;
import com.jobx.fetcher.BoardPreview;
import com.jobx.fetcher.BoardTokens;
import com.jobx.fetcher.ExperienceParser;
import com.jobx.fetcher.FetchFilter;
import com.jobx.fetcher.HtmlPage;
import com.jobx.resolve.SafeUrlFetcher;
import com.jobx.resolve.SafeUrlFetcher.ServedPage;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetcher for SAP SuccessFactors Recruiting Marketing ("RMK", formerly
 * jobs2web) career sites — VERIFIED live against NTT DATA,
 * {@code careers-inc.nttdata.com} (2026-11-15). HTML TIER, CUSTOMER-OWNED HOST.
 *
 * TWO-CALL DESIGN:
 *   List:   GET https://{host}/search/?q=&sortColumn=referencedate&sortDirection=desc&startrow=N
 *           → server-rendered {@code tr.data-row} rows: {@code a.jobTitle-link} to
 *             {@code /job/{slug}/{id}/}, {@code span.jobLocation}, {@code span.jobDate}
 *             ("Nov 15, 2026"). The pagination label reads "Results 1 – 25 of 1356".
 *             25 rows a page, newest first. A search with no hits says "There are
 *             currently no open positions".
 *   Detail: GET https://{host}/job/x/{id}/ (the slug is ignored, so the URL is
 *           rebuilt from the id) → schema.org microdata, {@code [itemprop=description]}.
 *           An unknown id is a 302 to {@code /errorpage/}.
 *
 * The list's date is the posting date, so the TTL check runs BEFORE the
 * detail call, and the newest-first order lets paging stop at the first row
 * past the TTL, or after {@link #STALE_PAGES_TO_STOP} pages with nothing new.
 * Known limitation (as Avature's): a posting re-dated in place sorts by its
 * new date and is found; one inserted below two fully-known pages is not.
 *
 * SECURITY is Avature's: the host is the customer's own domain, so every
 * request goes through {@link SafeUrlFetcher}, a redirect off the host is
 * refused, a page without the {@code j2w.init} fingerprint is refused, and
 * robots.txt is honoured at add time and on every poll.
 */
@Component
@Slf4j
public class SuccessFactorsFetcher implements AtsFetcher {

    /** RMK's fixed page size. */
    static final int PAGE_SIZE = 25;

    /**
     * Pages in a row with nothing new before paging stops. New postings land
     * on the first pages (newest first), so on a board already being watched
     * this is two list requests a cycle instead of every page down to the TTL.
     */
    static final int STALE_PAGES_TO_STOP = 2;

    /** Politeness between requests to a customer's site. robots.txt sets no Crawl-delay. */
    static final long REQUEST_DELAY_MS = 500;

    /** A job link as the list renders it; group 1 is the numeric id. */
    private static final Pattern JOB_HREF = Pattern.compile("^/job/[^/?#]+/(\\d{1,15})/?$");

    /** "Results 1 – 25 of 1356": group 1 is the board total. */
    private static final Pattern TOTAL = Pattern.compile("of\\s+([0-9][0-9,]*)");

    private static final Pattern FINGERPRINT = Pattern.compile("\\bj2w\\.init\\(");

    /** "Nov 15, 2026" — English month abbreviations, as RMK renders them for en_US. */
    private static final DateTimeFormatter LIST_DATE = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH);

    private final SafeUrlFetcher safeUrlFetcher;
    private final RobotsTxt robotsTxt;
    private final int maxPages;

    public SuccessFactorsFetcher(SafeUrlFetcher safeUrlFetcher, RobotsTxt robotsTxt,
                                 @Value("${jobx.fetch.successfactors.max-pages:60}") int maxPages) {
        this.safeUrlFetcher = safeUrlFetcher;
        this.robotsTxt = robotsTxt;
        this.maxPages = maxPages;
    }

    @Override
    public AtsPlatform supports() {
        return AtsPlatform.SUCCESSFACTORS;
    }

    /** One list page, never a detail call. robots.txt is left to {@link #validateBoard}. */
    @Override
    public BoardPreview previewBoard(Company company) {
        String host = BoardTokens.requireHostname(company.getBoardToken());
        ListPage page = readList(host, 0);
        List<String> titles = page.rows().stream()
                .map(Row::title)
                .filter(title -> !title.isBlank())
                .limit(BoardPreview.SAMPLE_SIZE)
                .toList();
        return new BoardPreview(page.siteName(), page.total(), titles);
    }

    /** The add-time check also asks robots.txt, so a forbidden board is refused up front. */
    @Override
    public void validateBoard(Company company) {
        String host = BoardTokens.requireHostname(company.getBoardToken());
        requireAllowed(listUrl(host, 0));
        AtsFetcher.super.validateBoard(company);
    }

    @Override
    public List<Job> fetch(Company company, FetchFilter filter) {
        String host = BoardTokens.requireHostname(company.getBoardToken());
        log.info("Fetching SuccessFactors board: {} ({})", company.getDisplayName(), host);

        List<Job> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int detailCalls = 0;
        int skipped = 0;
        int stalePages = 0;

        for (int pageIndex = 0; pageIndex < maxPages; pageIndex++) {
            int offset = pageIndex * PAGE_SIZE;
            requireAllowed(listUrl(host, offset));
            if (pageIndex > 0) {
                pause();
            }
            ListPage page = readList(host, offset);
            boolean pageHadNews = false;

            for (Row row : page.rows()) {
                if (filter.isTooOld(row.postedAt())) {
                    // Newest first: everything below this row is older still.
                    return done(results, company, detailCalls, skipped);
                }
                if (!seen.add(row.id()) || filter.isKnown(row.id())) {
                    continue;
                }
                pageHadNews = true; // new and in date, whether or not its detail call works
                Job job = newJob(row, host, company);
                try {
                    pause();
                    detailCalls++;
                    applyDetail(fetchDetail(host, row.id()), job);
                } catch (Exception e) {
                    // Skipped, not stored without a description: a stored job is never revisited.
                    log.warn("SuccessFactors detail fetch failed for {} ({}) — skipping, will retry next cycle: {}",
                            row.id(), company.getDisplayName(), e.getMessage());
                    skipped++;
                    continue;
                }
                results.add(job);
            }

            if (page.rows().size() < PAGE_SIZE || offset + PAGE_SIZE >= page.total()) {
                return done(results, company, detailCalls, skipped);
            }
            stalePages = pageHadNews ? 0 : stalePages + 1;
            if (stalePages >= STALE_PAGES_TO_STOP) {
                log.debug("SuccessFactors board {}: stopping after {} pages, nothing newer below", host, pageIndex + 1);
                return done(results, company, detailCalls, skipped);
            }
        }

        log.warn("SuccessFactors board {} hit the {}-page cap (jobx.fetch.successfactors.max-pages) — stopping",
                host, maxPages);
        return done(results, company, detailCalls, skipped);
    }

    private static List<Job> done(List<Job> results, Company company, int detailCalls, int skipped) {
        log.info("Translated {} new jobs for {} (SuccessFactors, {} detail calls, {} skipped pending retry)",
                results.size(), company.getDisplayName(), detailCalls, skipped);
        return results;
    }

    private static Job newJob(Row row, String host, Company company) {
        Job job = new Job();
        job.setCompany(company);
        job.setAtsPlatform(AtsPlatform.SUCCESSFACTORS);
        job.setExternalId(row.id());
        job.setTitle(row.title());
        job.setLocation(row.location());
        job.setApplyUrl(detailUrl(host, row.id()));
        job.setPlatformPostedAt(row.postedAt());
        job.setFirstSeenAt(Instant.now());
        return job;
    }

    // ---------------------------------------------------------------- list

    /** One row of the list. {@code postedAt} is null when the date can't be read. */
    record Row(String id, String title, String location, Instant postedAt) {
    }

    /** A parsed list page, the board total, and the site's own name (may be null). */
    record ListPage(int total, String siteName, List<Row> rows) {
    }

    static String listUrl(String host, int offset) {
        return "https://" + host + "/search/?q=&sortColumn=referencedate&sortDirection=desc&startrow=" + offset;
    }

    static String detailUrl(String host, String id) {
        return "https://" + host + "/job/x/" + id + "/";
    }

    private ListPage readList(String host, int offset) {
        ServedPage served = served(host, listUrl(host, offset));
        if (served.status() == 404) {
            throw new AtsFetchException("SuccessFactors board '" + host + "' does not exist (HTTP 404)");
        }
        if (served.status() < 200 || served.status() >= 300 || served.body() == null) {
            throw new AtsFetchException("SuccessFactors board '" + host + "' answered HTTP " + served.status());
        }
        return parseList(served.body(), host);
    }

    /**
     * Rows from a list page, after checking it is a SuccessFactors site.
     * Package-private seam for fixture tests.
     */
    ListPage parseList(String html, String host) {
        if (!FINGERPRINT.matcher(html).find()) {
            throw new AtsFetchException("'" + host + "' is not a SuccessFactors career site (no j2w.init)");
        }
        Document document = Jsoup.parse(html);

        List<Row> rows = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Element tr : document.select("tr.data-row")) {
            Element link = tr.selectFirst("a.jobTitle-link[href]");
            if (link == null) {
                continue;
            }
            Matcher matcher = JOB_HREF.matcher(link.attr("href"));
            if (!matcher.find() || !seen.add(matcher.group(1))) {
                continue;
            }
            // The row repeats location and date for phones; the desktop cells are enough.
            Element location = tr.selectFirst("td.colLocation span.jobLocation");
            if (location == null) {
                location = tr.selectFirst("span.jobLocation");
            }
            Element date = tr.selectFirst("td.colDate span.jobDate");
            if (date == null) {
                date = tr.selectFirst("span.jobDate");
            }
            String where = location == null ? "" : location.text().trim();
            rows.add(new Row(matcher.group(1), link.text().trim(),
                    where.isEmpty() ? null : where,
                    date == null ? null : parseListDate(date.text()).orElse(null)));
        }

        boolean noOpenings = document.text().contains("There are currently no open positions");
        HtmlPage.requireCardsOrEmptyMarker(rows, noOpenings, "SuccessFactors", host);
        return new ListPage(Math.max(parseTotal(document), rows.size()), siteName(document), rows);
    }

    private static int parseTotal(Document document) {
        Element label = document.selectFirst(".paginationLabel");
        if (label == null) {
            return 0;
        }
        Matcher matcher = TOTAL.matcher(label.text());
        if (!matcher.find()) {
            return 0;
        }
        try {
            return Integer.parseInt(matcher.group(1).replace(",", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** "NTT DATA  Services Jobs" → "NTT DATA Services"; a filtered title ("India - …") is cut too. */
    static String siteName(Document document) {
        String title = document.title().replaceAll("\\s+", " ").trim();
        int dash = title.lastIndexOf(" - ");
        if (dash >= 0) {
            title = title.substring(dash + 3);
        }
        if (title.endsWith(" Jobs")) {
            title = title.substring(0, title.length() - " Jobs".length()).trim();
        }
        return title.isEmpty() ? null : title;
    }

    /** "Nov 15, 2026" as midnight UTC, the clock the TTL sweep uses for date-only dates. */
    static Optional<Instant> parseListDate(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(LocalDate.parse(value.trim().replaceAll("\\s+", " "), LIST_DATE)
                    .atStartOfDay(ZoneOffset.UTC).toInstant());
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    // -------------------------------------------------------------- detail

    /** The per-posting detail call. Package-private seam so tests can count calls. */
    String fetchDetail(String host, String id) {
        String url = detailUrl(host, id);
        requireAllowed(url);
        ServedPage served = served(host, url);
        if (served.status() < 200 || served.status() >= 300 || served.body() == null) {
            throw new AtsFetchException("SuccessFactors job " + id + " answered HTTP " + served.status());
        }
        return served.body();
    }

    /**
     * The description from the posting's microdata. Package-private seam for
     * fixture tests.
     *
     * @throws AtsFetchException when the page has no description (a closed
     *         posting lands on an error page)
     */
    void applyDetail(String detailHtml, Job job) {
        Document document = Jsoup.parse(detailHtml);
        Element body = document.selectFirst("[itemprop=description]");
        String description = body == null ? "" : body.text().trim();
        if (description.isEmpty()) {
            throw new AtsFetchException("SuccessFactors job " + job.getExternalId() + " has no description");
        }
        job.setDescription(description);
        ExperienceParser.parse(description, job);
    }

    // ------------------------------------------------------------ plumbing

    private ServedPage served(String host, String url) {
        ServedPage served;
        try {
            served = fetchPage(url).orElseThrow(() ->
                    new AtsFetchException("SuccessFactors board '" + host + "' could not be reached at " + url));
        } catch (SafeUrlFetcher.UnsafeUrlException e) {
            throw new AtsFetchException("SuccessFactors board '" + host + "' is not a fetchable address: "
                    + e.getMessage(), e);
        }
        String finalHost = served.finalUri() == null ? null : served.finalUri().getHost();
        if (finalHost == null || !finalHost.equalsIgnoreCase(host)) {
            throw new AtsFetchException("SuccessFactors board '" + host + "' redirected off its host to "
                    + served.finalUri());
        }
        return served;
    }

    /** Package-private seam so tests can stand in for HTTP. */
    Optional<ServedPage> fetchPage(String url) {
        return safeUrlFetcher.fetchServed(url);
    }

    /** Package-private seam so tests can stand in for robots.txt. */
    boolean allowedByRobots(String url) {
        return robotsTxt.isAllowed(URI.create(url));
    }

    private void requireAllowed(String url) {
        if (!allowedByRobots(url)) {
            throw new AtsFetchException("robots.txt disallows " + url);
        }
    }

    /** Politeness between requests. Package-private seam so tests don't sleep. */
    void pause() {
        try {
            Thread.sleep(REQUEST_DELAY_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AtsFetchException("Interrupted while pacing SuccessFactors requests", e);
        }
    }
}
