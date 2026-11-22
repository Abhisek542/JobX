package com.jobx.fetcher.cognizant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobx.crawler.RobotsTxt;
import com.jobx.entity.Company;
import com.jobx.entity.Job;
import com.jobx.enums.AtsPlatform;
import com.jobx.fetcher.AtsFetchException;
import com.jobx.fetcher.AtsFetcher;
import com.jobx.fetcher.BoardPreview;
import com.jobx.fetcher.BoardTokens;
import com.jobx.fetcher.BoardTokens.CognizantCountry;
import com.jobx.fetcher.ExperienceParser;
import com.jobx.fetcher.FetchFilter;
import com.jobx.fetcher.HtmlPage;
import com.jobx.fetcher.JobLabels;
import com.jobx.fetcher.JsonLd;
import com.jobx.fetcher.PastTtlMemo;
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
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetcher for Cognizant's own careers site — VERIFIED live 2026-11-15. Not an
 * ATS: one company, one fixed host. The board token is an ISO-2 country
 * ({@code IN}), which {@link BoardTokens#requireCognizantCountry} maps to the
 * site path and the country filter.
 *
 * TWO-CALL DESIGN:
 *   List:   GET https://careers.cognizant.com/{site}/jobs/?cname={name}&ccode={code}&pagesize=50&page=N
 *           → server-rendered {@code div.card-job[data-id]} cards: a title link to
 *             {@code /{site}/jobs/{id}/{slug}/} and a {@code ul.job-meta} whose first
 *             item is the location and second the category.
 *             {@code #js-job-search-results[data-results]} is the total.
 *   Detail: GET https://careers.cognizant.com/{site}/jobs/{id}/{slug}/
 *           → JSON-LD JobPosting: description (HTML), date-only datePosted.
 *
 * Quirks from live recon, each of which shapes the code below:
 *  - {@code page} is 1-based and pages are 50 at most.
 *  - the list is in NO date order and {@code orderby} changes nothing, so
 *    every page is read (India: 558 postings, 12 pages). The list has no
 *    dates either: a new id costs one detail call, and a stale one is
 *    remembered in {@link PastTtlMemo} so it is paid for once.
 *  - without {@code cname} the India site lists global jobs.
 *  - an unknown filter shows "there are no results that match"; a page past
 *    the end shows no cards and no message.
 *  - Cloudflare challenges HTTP/2 clients but not an honest HTTP/1.1 one, which
 *    is what {@link SafeUrlFetcher} is. A challenge is a FAILED fetch, never
 *    worked around.
 *
 * Requests go through {@link SafeUrlFetcher} for its honest User-Agent, size
 * cap and timeouts, and honour robots.txt. Detail URLs are rebuilt from the
 * fixed host, a numeric id and a strictly matched slug.
 */
@Component
@Slf4j
public class CognizantFetcher implements AtsFetcher {

    static final String HOST = "careers.cognizant.com";

    static final int PAGE_SIZE = 50;

    /** Politeness between requests. robots.txt sets no Crawl-delay. */
    static final long REQUEST_DELAY_MS = 300;

    private static final Pattern ID = Pattern.compile("\\d{1,15}");

    /** {@code /india-en/jobs/{id}/{slug}/}: group 1 the id, group 2 the slug. */
    private static final Pattern JOB_HREF = Pattern.compile("^/[a-z]+-[a-z]{2}/jobs/(\\d{1,15})/([a-z0-9-]{1,200})/?$");

    private final SafeUrlFetcher safeUrlFetcher;
    private final RobotsTxt robotsTxt;
    private final ObjectMapper objectMapper;
    private final int maxPages;

    /** Stale postings already paid for once — see {@link PastTtlMemo}. */
    private final PastTtlMemo pastTtl = new PastTtlMemo();

    public CognizantFetcher(SafeUrlFetcher safeUrlFetcher, RobotsTxt robotsTxt, ObjectMapper objectMapper,
                            @Value("${jobx.fetch.cognizant.max-pages:40}") int maxPages) {
        this.safeUrlFetcher = safeUrlFetcher;
        this.robotsTxt = robotsTxt;
        this.objectMapper = objectMapper;
        this.maxPages = maxPages;
    }

    @Override
    public AtsPlatform supports() {
        return AtsPlatform.COGNIZANT;
    }

    /** One list page, never a detail call. */
    @Override
    public BoardPreview previewBoard(Company company) {
        CognizantCountry country = BoardTokens.requireCognizantCountry(company.getBoardToken());
        ListPage page = readList(country, 1);
        List<String> titles = page.cards().stream()
                .map(Card::title)
                .filter(title -> !title.isBlank())
                .limit(BoardPreview.SAMPLE_SIZE)
                .toList();
        return new BoardPreview("Cognizant", page.total(), titles);
    }

    @Override
    public void validateBoard(Company company) {
        CognizantCountry country = BoardTokens.requireCognizantCountry(company.getBoardToken());
        requireAllowed(listUrl(country, 1));
        AtsFetcher.super.validateBoard(company);
    }

    @Override
    public List<Job> fetch(Company company, FetchFilter filter) {
        CognizantCountry country = BoardTokens.requireCognizantCountry(company.getBoardToken());
        log.info("Fetching Cognizant jobs: {} ({})", company.getDisplayName(), country.code());

        List<Job> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Counts counts = new Counts();

        for (int page = 1; page <= maxPages; page++) {
            requireAllowed(listUrl(country, page));
            if (page > 1) {
                pause();
            }
            ListPage list = readList(country, page);
            for (Card card : list.cards()) {
                // Cards can shift between pages while we walk them.
                if (seen.add(card.id())) {
                    translate(card, country, company, filter, results, counts);
                }
            }
            if (list.cards().size() < PAGE_SIZE || page * PAGE_SIZE >= list.total()) {
                return done(results, company, counts);
            }
        }

        log.warn("Cognizant {} hit the {}-page cap (jobx.fetch.cognizant.max-pages) — stopping",
                country.code(), maxPages);
        return done(results, company, counts);
    }

    private static List<Job> done(List<Job> results, Company company, Counts counts) {
        log.info("Translated {} new jobs for {} (Cognizant, {} detail calls, {} skipped pending retry, "
                        + "{} past the TTL)",
                results.size(), company.getDisplayName(), counts.detailCalls, counts.skipped, counts.tooOld);
        return results;
    }

    /** Per-fetch tallies, for the one summary log line. */
    private static final class Counts {
        int detailCalls;
        int skipped;
        int tooOld;
    }

    /** One card → maybe one new job, paying a detail call only for an id nothing rules out. */
    private void translate(Card card, CognizantCountry country, Company company, FetchFilter filter,
                           List<Job> results, Counts counts) {
        if (filter.isKnown(card.id()) || pastTtl.contains(country.code(), card.id())) {
            return;
        }

        Job job = new Job();
        job.setCompany(company);
        job.setAtsPlatform(AtsPlatform.COGNIZANT);
        job.setExternalId(card.id());
        job.setTitle(card.title());
        job.setLocation(card.location());
        job.setTeam(JobLabels.clean(card.category()));
        job.setApplyUrl(detailUrl(country, card.id(), card.slug()));

        String detailHtml;
        try {
            pause();
            detailHtml = fetchDetail(country, card.id(), card.slug());
            counts.detailCalls++;
        } catch (Exception e) {
            // Skipped, not stored without a description: a stored job is never revisited.
            log.warn("Cognizant detail fetch failed for {} — skipping, will retry next cycle: {}",
                    card.id(), e.getMessage());
            counts.skipped++;
            return;
        }

        if (!applyDetail(detailHtml, job)) {
            log.warn("Cognizant detail for {} had no JobPosting — skipping, will retry next cycle", card.id());
            counts.skipped++;
            return;
        }

        if (filter.isTooOld(job.getPlatformPostedAt())) {
            pastTtl.remember(country.code(), card.id());
            counts.tooOld++;
            return;
        }

        job.setFirstSeenAt(Instant.now());
        results.add(job);
    }

    // ---------------------------------------------------------------- list

    /** One card on a list page. */
    record Card(String id, String slug, String title, String location, String category) {
    }

    /** A parsed list page and the total the page reports. */
    record ListPage(int total, List<Card> cards) {
    }

    static String listUrl(CognizantCountry country, int page) {
        return "https://" + HOST + "/" + country.site() + "/jobs/?cname=" + country.name()
                + "&ccode=" + country.code() + "&pagesize=" + PAGE_SIZE + "&page=" + page;
    }

    static String detailUrl(CognizantCountry country, String id, String slug) {
        return "https://" + HOST + "/" + country.site() + "/jobs/" + id + "/" + slug + "/";
    }

    private ListPage readList(CognizantCountry country, int page) {
        ServedPage served = served(listUrl(country, page));
        if (served.status() < 200 || served.status() >= 300 || served.body() == null) {
            throw new AtsFetchException("Cognizant " + country.code() + " list answered HTTP " + served.status());
        }
        return parseList(served.body(), country, page);
    }

    /** Cards from a list page. Package-private seam for fixture tests. */
    ListPage parseList(String html, CognizantCountry country, int page) {
        Document document = Jsoup.parse(html);
        Element results = document.getElementById("js-job-search-results");

        List<Card> cards = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Element div : document.select("div.card-job[data-id]")) {
            Element link = div.selectFirst("a.js-view-job[href]");
            if (link == null) {
                continue;
            }
            Matcher matcher = JOB_HREF.matcher(link.attr("href"));
            if (!matcher.find() || !ID.matcher(div.attr("data-id")).matches()
                    || !matcher.group(1).equals(div.attr("data-id")) || !seen.add(matcher.group(1))) {
                continue;
            }
            List<Element> meta = div.select("ul.job-meta > li");
            cards.add(new Card(matcher.group(1), matcher.group(2), link.text().trim(),
                    meta.isEmpty() ? null : blankToNull(meta.get(0).text()),
                    meta.size() < 2 ? null : blankToNull(meta.get(1).text())));
        }

        int total = results == null ? 0 : parseInt(results.attr("data-results"));
        // Empty is fine on the site's own "no results" page, or on a page past
        // the reported total; anything else means the layout changed.
        boolean emptyMarker = document.text().contains("there are no results that match")
                || (results != null && (page - 1) * PAGE_SIZE >= total);
        HtmlPage.requireCardsOrEmptyMarker(cards, emptyMarker, "Cognizant", country.code());
        return new ListPage(Math.max(total, cards.size()), cards);
    }

    private static String blankToNull(String value) {
        String trimmed = value == null ? "" : value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // -------------------------------------------------------------- detail

    /** The per-posting detail call. Package-private seam so tests can count calls. */
    String fetchDetail(CognizantCountry country, String id, String slug) {
        String url = detailUrl(country, id, slug);
        requireAllowed(url);
        ServedPage served = served(url);
        if (served.status() < 200 || served.status() >= 300 || served.body() == null) {
            throw new AtsFetchException("Cognizant job " + id + " answered HTTP " + served.status());
        }
        return served.body();
    }

    /**
     * Description and date from the posting's JSON-LD. Package-private seam
     * for fixture tests.
     *
     * @return false when the page has no JobPosting
     */
    boolean applyDetail(String detailHtml, Job job) {
        Document document = Jsoup.parse(detailHtml);
        JsonNode posting = JsonLd.find(document, objectMapper, "JobPosting").orElse(null);
        if (posting == null) {
            return false;
        }

        String html = posting.path("description").asText("");
        if (!html.isBlank()) {
            String description = Jsoup.parse(html).text().trim();
            if (!description.isEmpty()) {
                job.setDescription(description);
                ExperienceParser.parse(description, job);
            }
        }

        parseDatePosted(posting.path("datePosted").asText("")).ifPresent(job::setPlatformPostedAt);
        job.setEmploymentType(JobLabels.employmentType(posting.path("employmentType").asText(null)));
        if (job.getLocation() == null) {
            job.setLocation(JsonLd.location(posting));
            job.setCountryHints(JsonLd.countryHints(posting));
        } else {
            // The card's location may name more places than the JSON-LD block.
            job.setCountryHints(JsonLd.countryHints(posting).partial());
        }
        JsonLd.applyExperience(posting, job);
        job.setRawJson(posting.toString());
        return true;
    }

    /** "2026-11-14" as midnight UTC (the TTL's clock for date-only dates), or a full ISO timestamp. */
    static Optional<Instant> parseDatePosted(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(LocalDate.parse(value.trim()).atStartOfDay(ZoneOffset.UTC).toInstant());
        } catch (Exception ignored) {
            // not date-only; try a full timestamp
        }
        try {
            return Optional.of(OffsetDateTime.parse(value.trim()).toInstant());
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    // ------------------------------------------------------------ plumbing

    private ServedPage served(String url) {
        ServedPage served;
        try {
            served = fetchPage(url).orElseThrow(() ->
                    new AtsFetchException("Cognizant could not be reached at " + url));
        } catch (SafeUrlFetcher.UnsafeUrlException e) {
            throw new AtsFetchException("Cognizant is not a fetchable address: " + e.getMessage(), e);
        }
        String finalHost = served.finalUri() == null ? null : served.finalUri().getHost();
        if (finalHost == null || !finalHost.equalsIgnoreCase(HOST)) {
            throw new AtsFetchException("Cognizant redirected off its host to " + served.finalUri());
        }
        if (served.status() == 403 && served.body() != null && served.body().contains("Just a moment")) {
            throw new AtsFetchException("Cognizant answered with a Cloudflare challenge — not retried");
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
            throw new AtsFetchException("Interrupted while pacing Cognizant requests", e);
        }
    }
}
