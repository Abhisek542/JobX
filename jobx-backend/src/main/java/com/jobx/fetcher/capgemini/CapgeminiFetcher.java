package com.jobx.fetcher.capgemini;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jobx.entity.Company;
import com.jobx.entity.Job;
import com.jobx.enums.AtsPlatform;
import com.jobx.fetcher.AtsFetchException;
import com.jobx.fetcher.AtsFetcher;
import com.jobx.fetcher.BoardPreview;
import com.jobx.fetcher.BoardTokens;
import com.jobx.fetcher.ExperienceParser;
import com.jobx.fetcher.FetchFilter;
import com.jobx.fetcher.JobLabels;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Fetcher for Capgemini's own job search API — VERIFIED live 2026-11-14.
 * Not an ATS: one company (Capgemini, Capgemini Engineering, Capgemini Invent,
 * Sogeti…), so the board token is the country site code ({@code in-en}) from
 * {@code capgemini.com/in-en/careers}.
 *
 * ONE-CALL DESIGN — the list carries everything:
 *   GET https://cg-jobstream-api.azurewebsites.net/api/job-search
 *       ?page=N&size=100&country_code={site}
 *   → { count, total, data: [{ id, title, brand, location, apply_job_url,
 *       description (HTML), description_stripped, indexed_at, updated_at,
 *       contract_type, deleted_at, … }] }
 *
 * Quirks from live recon, each of which shapes the code below:
 *  - {@code page} is 1-based; page=0 silently returns page 1. So paging starts
 *    at 1, or the first page would be read twice.
 *  - the order is NOT by date (roughly by updated_at, which is restamped on
 *    re-sync), and no sort parameter changes it. So there is no early stop:
 *    every page is read. India is ~710 rows, 8 pages.
 *  - there is no posting date. {@code indexed_at} is when the posting first
 *    entered the feed: it spreads over months with ~10 a day, while
 *    {@code updated_at} is restamped in bulk. The careers site's own
 *    {@code datePosted} is no better (it showed today for a posting indexed a
 *    month earlier). So indexed_at is used as platformPostedAt; at worst it is
 *    a little later than the real date, which keeps a posting slightly longer.
 *  - an unknown site code is {@code 200 {"count":0,"data":[]}}, never a 404:
 *    the default validateBoard (reject zero live roles) applies.
 *  - the host is fixed; the token only ever goes into a query parameter.
 */
@Component
@Slf4j
public class CapgeminiFetcher implements AtsFetcher {

    static final int PAGE_SIZE = 100;

    static final String API_URL = "https://cg-jobstream-api.azurewebsites.net/api/job-search";

    private final WebClient.Builder webClientBuilder;
    private final ObjectMapper objectMapper;
    private final int maxPages;

    public CapgeminiFetcher(WebClient.Builder webClientBuilder, ObjectMapper objectMapper,
                            @Value("${jobx.fetch.capgemini.max-pages:20}") int maxPages) {
        this.webClientBuilder = webClientBuilder;
        this.objectMapper = objectMapper;
        this.maxPages = maxPages;
    }

    @Override
    public AtsPlatform supports() {
        return AtsPlatform.CAPGEMINI;
    }


    /** One list call carries every posting in full, so refreshing stored ones is free. */

    @Override

    public boolean refreshesAllStored() {

        return true;

    }

    /** One list call: {@code count} is the whole site's count. */
    @Override
    public BoardPreview previewBoard(Company company) {
        String site = BoardTokens.requireCapgeminiSite(company.getBoardToken());
        return parsePreview(fetchPage(site, 1), site);
    }

    // Package-private seam so tests can exercise preview parsing without HTTP.
    BoardPreview parsePreview(String body, String site) {
        JsonNode root = readList(body, site);
        List<String> titles = new ArrayList<>();
        for (JsonNode node : root.get("data")) {
            String title = node.path("title").asText("").trim();
            if (titles.size() < BoardPreview.SAMPLE_SIZE && !title.isEmpty()) {
                titles.add(title);
            }
        }
        return new BoardPreview("Capgemini", root.path("count").asInt(0), titles);
    }

    @Override
    public List<Job> fetch(Company company, FetchFilter filter) {
        String site = BoardTokens.requireCapgeminiSite(company.getBoardToken());
        log.info("Fetching Capgemini jobs: {} ({})", company.getDisplayName(), site);
        List<Job> jobs = fetchAllPages(site, company, filter);
        log.info("Translated {} new jobs for {} (Capgemini {})", jobs.size(), company.getDisplayName(), site);
        return jobs;
    }

    /**
     * Every page, since the list isn't in date order. Package-private seam so
     * tests can drive the paging rules.
     */
    List<Job> fetchAllPages(String site, Company company, FetchFilter filter) {
        List<Job> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int count = -1;

        for (int page = 1; page <= maxPages; page++) {
            JsonNode root = readList(fetchPage(site, page), site);
            if (page == 1) {
                count = root.path("count").asInt(0);
            }
            JsonNode data = root.get("data");
            for (JsonNode node : data) {
                String id = node.path("id").asText("").trim();
                // Rows can shift between pages while we walk them.
                if (id.isEmpty() || !seen.add(id) || filter.isKnown(id)) {
                    continue;
                }
                Optional<Job> job = mapJob(node, company);
                if (job.isPresent() && !filter.isTooOld(job.get().getPlatformPostedAt())) {
                    results.add(job.get());
                }
            }
            if (data.size() < PAGE_SIZE || page * PAGE_SIZE >= count) {
                return results;
            }
        }

        log.warn("Capgemini {} hit the {}-page cap (jobx.fetch.capgemini.max-pages) — read {} of {} postings",
                site, maxPages, maxPages * PAGE_SIZE, count);
        return results;
    }

    /** One list row → Job, or empty for a row we can't use. Package-private for tests. */
    Optional<Job> mapJob(JsonNode node, Company company) {
        String id = node.path("id").asText("").trim();
        String title = node.path("title").asText("").trim();
        String applyUrl = safeApplyUrl(node.path("apply_job_url").asText(""));
        if (id.isEmpty() || title.isEmpty() || !node.path("deleted_at").asText("").isBlank()) {
            return Optional.empty();
        }
        if (applyUrl == null) {
            log.warn("Capgemini: ignoring posting {} with unexpected apply URL '{}'",
                    id, node.path("apply_job_url").asText(""));
            return Optional.empty();
        }

        Job job = new Job();
        job.setCompany(company);
        job.setAtsPlatform(AtsPlatform.CAPGEMINI);
        job.setExternalId(id);
        job.setTitle(title);
        job.setApplyUrl(applyUrl);

        String location = node.path("location").asText("").trim();
        job.setLocation(location.isEmpty() ? null : location);

        String description = node.path("description_stripped").asText("").trim();
        if (description.isEmpty()) {
            String html = node.path("description").asText("");
            description = html.isBlank() ? "" : Jsoup.parse(html).text().trim();
        }
        if (!description.isEmpty()) {
            job.setDescription(description);
            ExperienceParser.parse(description, job);
        }

        String indexedAt = node.path("indexed_at").asText("");
        if (!indexedAt.isBlank()) {
            try {
                job.setPlatformPostedAt(Instant.parse(indexedAt));
            } catch (Exception e) {
                log.debug("Could not parse indexed_at '{}' for Capgemini job {}", indexedAt, id);
            }
        }

        // Capgemini / Capgemini Engineering / Capgemini Invent / Sogeti.
        job.setDepartment(JobLabels.clean(node.path("brand").asText(null)));
        job.setEmploymentType(JobLabels.employmentType(node.path("contract_type").asText(null)));
        job.setRawJson(withoutHtmlDescription(node));
        job.setFirstSeenAt(Instant.now());
        return Optional.of(job);
    }

    /**
     * The apply link comes from the remote and is shown to users as-is, so it
     * must be an https link on a capgemini.com host.
     */
    static String safeApplyUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(raw.trim());
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getUserInfo() != null) {
                return null;
            }
            host = host.toLowerCase(Locale.ROOT);
            return host.equals("capgemini.com") || host.endsWith(".capgemini.com") ? uri.toString() : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The row minus its HTML description, which duplicates description_stripped at 2x the size. */
    private static String withoutHtmlDescription(JsonNode node) {
        if (node.isObject() && node.has("description")) {
            ObjectNode copy = node.deepCopy();
            return copy.without("description").toString();
        }
        return node.toString();
    }

    /** One list page (1-based). Package-private seam so tests can drive paging without HTTP. */
    String fetchPage(String site, int page) {
        String url = API_URL + "?page=" + page + "&size=" + PAGE_SIZE + "&country_code=" + site;
        String response;
        try {
            response = webClientBuilder.build()
                    .get()
                    .uri(url)
                    .accept(MediaType.APPLICATION_JSON)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block();
        } catch (Exception e) {
            throw new AtsFetchException("Capgemini jobs request failed for site " + site, e);
        }
        if (response == null) {
            throw new AtsFetchException("Empty response from Capgemini jobs for site " + site);
        }
        return response;
    }

    /** A list page, or AtsFetchException — a missing data array means the search failed. */
    private JsonNode readList(String body, String site) {
        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (Exception e) {
            throw new AtsFetchException("Could not parse Capgemini jobs response for " + site, e);
        }
        JsonNode data = root.get("data");
        if (data == null || !data.isArray()) {
            throw new AtsFetchException("No data array in Capgemini jobs response for " + site);
        }
        return root;
    }
}
