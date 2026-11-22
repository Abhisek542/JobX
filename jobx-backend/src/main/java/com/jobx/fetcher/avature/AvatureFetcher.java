package com.jobx.fetcher.avature;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobx.crawler.RobotsTxt;
import com.jobx.entity.Company;
import com.jobx.entity.Job;
import com.jobx.enums.AtsPlatform;
import com.jobx.fetcher.AtsFetchException;
import com.jobx.fetcher.AtsFetcher;
import com.jobx.fetcher.BoardPreview;
import com.jobx.fetcher.BoardTokens.AvatureToken;
import com.jobx.fetcher.ExperienceParser;
import com.jobx.fetcher.FetchFilter;
import com.jobx.fetcher.HtmlPage;
import com.jobx.fetcher.JsonLd;
import com.jobx.fetcher.PastTtlMemo;
import com.jobx.resolve.SafeUrlFetcher;
import com.jobx.resolve.SafeUrlFetcher.ServedPage;
import com.jobx.resolve.SlugCandidates;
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
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetcher for Avature career portals — VERIFIED live against Deloitte USI,
 * {@code usijobs.deloitte.com/careersusi} (2026-11-14). HTML TIER, CUSTOMER-OWNED HOST.
 *
 * TWO-CALL DESIGN:
 *   List:   GET https://{host}/{locale}/{portal}/SearchJobs/?jobRecordsPerPage=10&jobOffset=N
 *           → server-rendered {@code article.article--result} cards: a title link to
 *             {@code …/JobDetail/{slug}/{id}} and a subtitle line whose last span is
 *             the location. {@code data-total} on each card is the board total.
 *             Pages are 10, whatever jobRecordsPerPage asks for. Sorted by job id,
 *             highest first, i.e. newest first. A page past the end shows
 *             {@code article.article--result--nojobs} ("No jobs found").
 *   Detail: GET https://{host}/{locale}/{portal}/JobDetail/{id}
 *           → JSON-LD JobPosting: description (HTML), datePosted (date-only).
 *             The slug segment is optional, so the URL is rebuilt from the id.
 *
 * Unknown portal → 404. The locale-less URL ({@code /{portal}/SearchJobs/})
 * 301s to the default locale, which is how the first page learns the locale;
 * the page's own {@code avature.portal.lang} meta then builds every later URL.
 *
 * SECURITY. The token's host is whatever the customer points at Avature, not a
 * fixed suffix — the reason iCIMS was dropped. So:
 *  - every request goes through {@link SafeUrlFetcher}: public addresses only,
 *    checked on every redirect hop, 2 MB body cap, short timeouts;
 *  - a redirect that ends on another host is refused;
 *  - a page that isn't an Avature portal ({@code avature.portal.urlPath} meta
 *    naming this portal) is refused, so the token can't turn Jobx into a
 *    scheduled fetcher of arbitrary public pages;
 *  - robots.txt is honoured on the scheduled fetch, as for CUSTOM boards.
 *
 * PAGING. New postings always land on the first pages (ids only grow), so
 * paging stops after {@link #STALE_PAGES_TO_STOP} pages in a row with nothing
 * new and in date: on a board already being watched that is two list requests
 * a cycle. Known limitation: a posting re-dated without a new id sorts where
 * its old id puts it and is only seen if paging reaches it.
 */
@Component
@Slf4j
public class AvatureFetcher implements AtsFetcher {

    /** Avature's fixed page size; asking for more is ignored. */
    static final int PAGE_SIZE = 10;

    /** Pages in a row with nothing new and in date before paging stops. */
    static final int STALE_PAGES_TO_STOP = 2;

    /** Politeness between requests to a customer's site. robots.txt sets no Crawl-delay. */
    static final long REQUEST_DELAY_MS = 500;

    /** A job link as the list renders it; group 1 is the numeric id. */
    private static final Pattern JOB_HREF = Pattern.compile("/JobDetail/(?:[^/?#]+/)?(\\d{1,12})/?$");

    /** {@code en_US}: what may sit between host and portal in a URL. */
    private static final Pattern LOCALE = Pattern.compile("[a-z]{2}_[A-Z]{2}");

    private final SafeUrlFetcher safeUrlFetcher;
    private final RobotsTxt robotsTxt;
    private final ObjectMapper objectMapper;
    private final int maxPages;

    /** Stale postings already paid for once — see {@link PastTtlMemo}. */
    private final PastTtlMemo pastTtl = new PastTtlMemo();

    public AvatureFetcher(SafeUrlFetcher safeUrlFetcher, RobotsTxt robotsTxt, ObjectMapper objectMapper,
                          @Value("${jobx.fetch.avature.max-pages:70}") int maxPages) {
        this.safeUrlFetcher = safeUrlFetcher;
        this.robotsTxt = robotsTxt;
        this.objectMapper = objectMapper;
        this.maxPages = maxPages;
    }

    @Override
    public AtsPlatform supports() {
        return AtsPlatform.AVATURE;
    }

    /** An unknown portal is a 404, and a non-Avature host fails the fingerprint check. */
    @Override
    public boolean distinguishesMissingBoard() {
        return true;
    }

    /** One list page, never a detail call. robots.txt is left to {@link #validateBoard}. */
    @Override
    public BoardPreview previewBoard(Company company) {
        AvatureToken token = AvatureToken.parse(company.getBoardToken());
        ListPage page = readList(token, null, 0);
        List<String> titles = page.cards().stream()
                .map(Card::title)
                .filter(title -> !title.isBlank())
                .limit(BoardPreview.SAMPLE_SIZE)
                .toList();
        return new BoardPreview(displayName(token), page.total(), titles);
    }

    /**
     * The add-time check also asks robots.txt: a board the site forbids us to
     * poll would otherwise be accepted and then FAIL on every cycle.
     */
    @Override
    public void validateBoard(Company company) {
        AvatureToken token = AvatureToken.parse(company.getBoardToken());
        requireAllowed(firstPageUrl(token));
        AtsFetcher.super.validateBoard(company);
    }

    @Override
    public List<Job> fetch(Company company, FetchFilter filter) {
        AvatureToken token = AvatureToken.parse(company.getBoardToken());
        log.info("Fetching Avature board: {} ({})", company.getDisplayName(), token);

        String first = firstPageUrl(token);
        requireAllowed(first);
        ListPage page = readList(token, null, 0);

        List<Job> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Counts counts = new Counts();
        int stalePages = 0;

        for (int pageIndex = 0; pageIndex < maxPages; pageIndex++) {
            if (pageIndex > 0) {
                // Later pages carry the locale, a different path for robots.txt to judge.
                requireAllowed(pageUrl(token, page.locale(), pageIndex * PAGE_SIZE));
                pause();
                page = readList(token, page.locale(), pageIndex * PAGE_SIZE);
            }
            if (page.cards().isEmpty()) {
                return done(results, company, counts);
            }

            boolean pageHadNews = false;
            for (Card card : page.cards()) {
                if (!seen.add(card.id())) {
                    continue; // postings can shift between pages while we walk them
                }
                pageHadNews |= translate(card, token, page.locale(), company, filter, results, counts);
            }

            int offset = pageIndex * PAGE_SIZE;
            if (offset + PAGE_SIZE >= page.total() || page.cards().size() < PAGE_SIZE) {
                return done(results, company, counts);
            }
            stalePages = pageHadNews ? 0 : stalePages + 1;
            if (stalePages >= STALE_PAGES_TO_STOP) {
                log.debug("Avature board {}: stopping after {} pages, nothing newer below", token, pageIndex + 1);
                return done(results, company, counts);
            }
        }

        log.warn("Avature board {} hit the {}-page cap (jobx.fetch.avature.max-pages) — stopping",
                token, maxPages);
        return done(results, company, counts);
    }

    private List<Job> done(List<Job> results, Company company, Counts counts) {
        log.info("Translated {} new jobs for {} (Avature, {} detail calls, {} skipped pending retry, "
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

    /**
     * One card → maybe one new job, paying a detail call only for a posting the
     * filter and memo don't already rule out.
     *
     * @return true when the card is still news: a new in-date job, or one whose
     *         detail failed and will be retried. Only such cards keep paging going.
     */
    private boolean translate(Card card, AvatureToken token, String locale, Company company,
                              FetchFilter filter, List<Job> results, Counts counts) {
        if (filter.isKnown(card.id()) || pastTtl.contains(token.token(), card.id())) {
            return false;
        }

        Job job = new Job();
        job.setCompany(company);
        job.setAtsPlatform(AtsPlatform.AVATURE);
        job.setExternalId(card.id());
        job.setTitle(card.title());
        job.setLocation(card.location());
        job.setApplyUrl(detailUrl(token, locale, card.id()));

        String detailHtml;
        try {
            pause();
            detailHtml = fetchDetail(token, locale, card.id());
            counts.detailCalls++;
        } catch (Exception e) {
            // Skipped, not stored without a description: a stored job is never revisited.
            log.warn("Avature detail fetch failed for {} ({}) — skipping, will retry next cycle: {}",
                    card.id(), company.getDisplayName(), e.getMessage());
            counts.skipped++;
            return true;
        }

        if (!applyDetail(detailHtml, job)) {
            log.warn("Avature detail for {} ({}) had no JobPosting — skipping, will retry next cycle",
                    card.id(), company.getDisplayName());
            counts.skipped++;
            return true;
        }

        if (filter.isTooOld(job.getPlatformPostedAt())) {
            pastTtl.remember(token.token(), card.id());
            counts.tooOld++;
            return false;
        }

        job.setFirstSeenAt(Instant.now());
        results.add(job);
        return true;
    }

    // ---------------------------------------------------------------- list

    /** One card on a list page. */
    record Card(String id, String title, String location) {
    }

    /** A parsed list page, the locale it was served in, and the board total. */
    record ListPage(String locale, int total, List<Card> cards) {
    }

    static String firstPageUrl(AvatureToken token) {
        return "https://" + token.host() + "/" + token.portal() + "/SearchJobs/?jobOffset=0";
    }

    static String pageUrl(AvatureToken token, String locale, int offset) {
        return "https://" + token.host() + "/" + locale + "/" + token.portal()
                + "/SearchJobs/?jobRecordsPerPage=" + PAGE_SIZE + "&jobOffset=" + offset;
    }

    static String detailUrl(AvatureToken token, String locale, String id) {
        return "https://" + token.host() + "/" + locale + "/" + token.portal() + "/JobDetail/" + id;
    }

    /** @param locale null on the first page, which learns it from the redirect and the page */
    private ListPage readList(AvatureToken token, String locale, int offset) {
        String url = locale == null ? firstPageUrl(token) : pageUrl(token, locale, offset);
        String html = requireBoard(token, url);
        return parseList(html, token);
    }

    /** The body of a 2xx list page on the token's own host, or an exception saying why not. */
    private String requireBoard(AvatureToken token, String url) {
        ServedPage served = served(token, url);
        if (served.status() == 404) {
            throw new AtsFetchException("Avature board '" + token + "' does not exist (HTTP 404)");
        }
        if (served.status() < 200 || served.status() >= 300 || served.body() == null) {
            throw new AtsFetchException("Avature board '" + token + "' answered HTTP " + served.status());
        }
        return served.body();
    }

    private ServedPage served(AvatureToken token, String url) {
        ServedPage served;
        try {
            served = fetchPage(url).orElseThrow(() ->
                    new AtsFetchException("Avature board '" + token + "' could not be reached at " + url));
        } catch (SafeUrlFetcher.UnsafeUrlException e) {
            throw new AtsFetchException("Avature board '" + token + "' is not a fetchable address: "
                    + e.getMessage(), e);
        }
        String finalHost = served.finalUri() == null ? null : served.finalUri().getHost();
        if (finalHost == null || !finalHost.equalsIgnoreCase(token.host())) {
            throw new AtsFetchException("Avature board '" + token + "' redirected off its host to "
                    + served.finalUri());
        }
        return served;
    }

    /**
     * Cards from a list page, after checking it is the Avature portal the token
     * names. Package-private seam for fixture tests.
     */
    ListPage parseList(String html, AvatureToken token) {
        Document document = Jsoup.parse(html);

        String portal = meta(document, "avature.portal.urlPath");
        if (portal == null || !portal.equalsIgnoreCase(token.portal())) {
            throw new AtsFetchException("'" + token + "' is not an Avature portal (portal meta: " + portal + ")");
        }
        String locale = meta(document, "avature.portal.lang");
        if (locale == null || !LOCALE.matcher(locale).matches()) {
            throw new AtsFetchException("Avature board '" + token + "' gave no usable locale: " + locale);
        }

        List<Card> cards = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int total = 0;
        for (Element article : document.select("article.article--result")) {
            Element link = article.selectFirst("a[href*=/JobDetail/]");
            if (link == null) {
                continue;
            }
            Matcher matcher = JOB_HREF.matcher(link.attr("href"));
            if (!matcher.find() || !seen.add(matcher.group(1))) {
                continue;
            }
            total = Math.max(total, parseInt(article.attr("data-total")));
            Element subtitle = article.selectFirst(".article__header__text__subtitle");
            String location = null;
            if (subtitle != null && subtitle.select("span").size() > 0) {
                location = subtitle.select("span").last().text().trim();
            }
            cards.add(new Card(matcher.group(1), link.text().trim(),
                    location == null || location.isEmpty() ? null : location));
        }

        boolean noJobsMarker = document.selectFirst("article.article--result--nojobs") != null;
        HtmlPage.requireCardsOrEmptyMarker(cards, noJobsMarker, "Avature", token.token());
        return new ListPage(locale, Math.max(total, cards.size()), cards);
    }

    private static String meta(Document document, String name) {
        Element meta = document.selectFirst("meta[name=" + name + "]");
        return meta == null ? null : meta.attr("content").trim();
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
    String fetchDetail(AvatureToken token, String locale, String id) {
        String url = detailUrl(token, locale, id);
        requireAllowed(url);
        ServedPage served = served(token, url);
        if (served.status() < 200 || served.status() >= 300 || served.body() == null) {
            throw new AtsFetchException("Avature job " + id + " answered HTTP " + served.status());
        }
        return served.body();
    }

    /**
     * Description and date from the posting's JSON-LD. Package-private seam for
     * fixture tests. Deloitte's {@code jobLocation} is all blanks, so the card's
     * location is kept and JSON-LD only fills a gap.
     *
     * @return false when the page has no JobPosting (a closed posting redirects to an error page)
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

    /**
     * "2026-11-11" (what Deloitte sends) as midnight UTC — the clock the TTL
     * sweep and Workday's date-only dates use — or a full ISO timestamp.
     */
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
            throw new AtsFetchException("Interrupted while pacing Avature requests", e);
        }
    }

    /**
     * The company's name from its own domain ("Deloitte" for
     * usijobs.deloitte.com). Avature pages name the portal ("USI Careers"),
     * never the company, and a portal on avature.net names nothing usable.
     */
    static String displayName(AvatureToken token) {
        if (token.host().endsWith(".avature.net")) {
            return null;
        }
        String domain = SlugCandidates.registrableDomain(token.host());
        if (domain == null || domain.isBlank()) {
            return null;
        }
        String label = domain.split("\\.")[0];
        return label.isEmpty() ? null : label.substring(0, 1).toUpperCase(Locale.ROOT) + label.substring(1);
    }
}
