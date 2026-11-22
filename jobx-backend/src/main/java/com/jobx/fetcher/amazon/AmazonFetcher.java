package com.jobx.fetcher.amazon;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobx.scorer.CountryHints;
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
import java.util.regex.Pattern;

/**
 * Fetcher for Amazon's own job search, amazon.jobs — VERIFIED live 2026-11-14.
 * Not an ATS: one company, so the board token is the country the search is
 * narrowed to (ISO-3, {@code IND}).
 *
 * ONE-CALL DESIGN — the list carries everything:
 *   GET https://www.amazon.jobs/en/search.json?country={ISO3}&sort=recent
 *       &result_limit=100&offset=N
 *   → { hits, error, jobs: [{ id_icims, title, job_path, normalized_location,
 *       posted_date, description, basic_qualifications,
 *       preferred_qualifications, job_category, job_schedule_type, … }] }
 *
 * Quirks from live recon, each of which shapes the code below:
 *  - result_limit above 100 returns {@code jobs: null}, not a clamp. Pages of 100.
 *  - sort=recent is by creation date, newest first, but {@code posted_date}
 *    jitters around it (a "November 14" after a "November 13"), so paging stops
 *    only after two whole pages past the TTL, as on Workday.
 *  - posted_date is "November 13, 2026", and single-digit days are padded with
 *    a second space ("November  4, 2026").
 *  - an unknown country is {@code 200 {"hits":0,"jobs":[]}}, never a 404, so an
 *    empty preview can't prove the board exists: the default validateBoard
 *    (reject zero live roles) applies.
 *  - India: ~2,100 listed, ~80 inside six days — normally one or two pages.
 */
@Component
@Slf4j
public class AmazonFetcher implements AtsFetcher {

    /** The API's hard cap; asking for more returns no jobs at all. */
    static final int PAGE_SIZE = 100;

    /** Pages in a row entirely past the TTL before we stop paging (date jitter, as on Workday). */
    private static final int STALE_PAGES_TO_STOP = 2;

    static final String BASE_URL = "https://www.amazon.jobs";

    /** What a job_path must look like before it becomes an apply URL on amazon.jobs. */
    private static final Pattern JOB_PATH = Pattern.compile("/[a-z]{2}(?:-[a-z]{2})?/jobs/\\d+(?:/[A-Za-z0-9._~%-]*)?");

    private static final DateTimeFormatter POSTED_DATE = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH);

    private final WebClient.Builder webClientBuilder;
    private final ObjectMapper objectMapper;
    private final int maxPages;

    public AmazonFetcher(WebClient.Builder webClientBuilder, ObjectMapper objectMapper,
                         @Value("${jobx.fetch.amazon.max-pages:25}") int maxPages) {
        this.webClientBuilder = webClientBuilder;
        this.objectMapper = objectMapper;
        this.maxPages = maxPages;
    }

    @Override
    public AtsPlatform supports() {
        return AtsPlatform.AMAZON;
    }


    /** One list call carries every posting in full, so refreshing stored ones is free. */

    @Override

    public boolean refreshesAllStored() {

        return true;

    }

    /** One list call: {@code hits} is the whole country's count. */
    @Override
    public BoardPreview previewBoard(Company company) {
        String country = BoardTokens.requireIso3Country(company.getBoardToken());
        return parsePreview(fetchPage(country, 0));
    }

    // Package-private seam so tests can exercise preview parsing without HTTP.
    BoardPreview parsePreview(String body) {
        JsonNode root = readList(body, "preview");
        List<String> titles = new ArrayList<>();
        for (JsonNode node : root.get("jobs")) {
            String title = node.path("title").asText("").trim();
            if (titles.size() < BoardPreview.SAMPLE_SIZE && !title.isEmpty()) {
                titles.add(title);
            }
        }
        return new BoardPreview("Amazon", root.path("hits").asInt(0), titles);
    }

    @Override
    public List<Job> fetch(Company company, FetchFilter filter) {
        String country = BoardTokens.requireIso3Country(company.getBoardToken());
        log.info("Fetching Amazon jobs: {} ({})", company.getDisplayName(), country);
        List<Job> jobs = fetchAllPages(country, company, filter);
        log.info("Translated {} new jobs for {} (Amazon {})", jobs.size(), company.getDisplayName(), country);
        return jobs;
    }

    /**
     * Walk the newest-first list until it runs out or runs past the TTL.
     * Package-private seam so tests can drive the paging rules.
     */
    List<Job> fetchAllPages(String country, Company company, FetchFilter filter) {
        List<Job> results = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int hits = -1;
        int stalePages = 0;

        for (int page = 0; page < maxPages; page++) {
            int offset = page * PAGE_SIZE;
            JsonNode root = readList(fetchPage(country, offset), country);
            if (page == 0) {
                hits = root.path("hits").asInt(0);
            }
            JsonNode jobs = root.get("jobs");
            if (jobs.isEmpty()) {
                return results;
            }

            boolean wholePageTooOld = true;
            for (JsonNode node : jobs) {
                Optional<Instant> posted = postedAt(node.path("posted_date").asText(null));
                boolean tooOld = posted.isPresent() && filter.isTooOld(posted.get());
                if (!tooOld) {
                    wholePageTooOld = false;
                }
                String id = node.path("id_icims").asText("").trim();
                // Postings can shift between pages while we walk them.
                if (tooOld || id.isEmpty() || !seen.add(id) || filter.isKnown(id)) {
                    continue;
                }
                mapJob(node, company).ifPresent(results::add);
            }

            if (offset + PAGE_SIZE >= hits || jobs.size() < PAGE_SIZE) {
                return results;
            }
            stalePages = wholePageTooOld ? stalePages + 1 : 0;
            if (stalePages >= STALE_PAGES_TO_STOP) {
                log.debug("Amazon {}: stopping after {} pages, the rest is past the TTL", country, page + 1);
                return results;
            }
        }

        log.warn("Amazon {} hit the {}-page cap (jobx.fetch.amazon.max-pages) — stopping at {} of {} postings",
                country, maxPages, maxPages * PAGE_SIZE, hits);
        return results;
    }

    /** One list row → Job, or empty for a row we can't build an apply link for. Package-private for tests. */
    Optional<Job> mapJob(JsonNode node, Company company) {
        String id = node.path("id_icims").asText("").trim();
        String title = node.path("title").asText("").trim();
        String path = node.path("job_path").asText("").trim();
        // The path comes from the remote and becomes a link on amazon.jobs —
        // anything that isn't a plain /en/jobs/{id}/slug path is dropped.
        if (id.isEmpty() || title.isEmpty() || !JOB_PATH.matcher(path).matches() || path.contains("..")) {
            if (!path.isEmpty() && !JOB_PATH.matcher(path).matches()) {
                log.warn("Amazon: ignoring posting {} with unexpected path '{}'", id, path);
            }
            return Optional.empty();
        }

        Job job = new Job();
        job.setCompany(company);
        job.setAtsPlatform(AtsPlatform.AMAZON);
        job.setExternalId(id);
        job.setTitle(title);
        job.setApplyUrl(BASE_URL + path);

        String location = node.path("normalized_location").asText("").trim();
        if (location.isEmpty()) {
            location = node.path("location").asText("").trim();
        }
        job.setLocation(location.isEmpty() ? null : location);
        job.setCountryHints(CountryHints.single(node.path("country_code").asText(null)));

        String description = joinSections(
                section(null, node.path("description").asText("")),
                section("Basic qualifications", node.path("basic_qualifications").asText("")),
                section("Preferred qualifications", node.path("preferred_qualifications").asText("")));
        if (!description.isEmpty()) {
            job.setDescription(description);
            ExperienceParser.parse(description, job);
        }

        postedAt(node.path("posted_date").asText(null)).ifPresent(job::setPlatformPostedAt);
        job.setDepartment(JobLabels.clean(node.path("job_category").asText(null)));
        job.setEmploymentType(JobLabels.employmentType(node.path("job_schedule_type").asText(null)));
        job.setRawJson(node.toString());
        job.setFirstSeenAt(Instant.now());
        return Optional.of(job);
    }

    /**
     * "November 13, 2026" / "November  4, 2026" → that day's midnight UTC, the
     * same clock the scheduler judges the TTL by (see WorkdayPostedOn).
     */
    static Optional<Instant> postedAt(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        try {
            String collapsed = text.trim().replaceAll("\\s+", " ");
            return Optional.of(LocalDate.parse(collapsed, POSTED_DATE).atStartOfDay(ZoneOffset.UTC).toInstant());
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private static String section(String heading, String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        String text = Jsoup.parse(html).text().trim();
        if (text.isEmpty()) {
            return "";
        }
        return heading == null ? text : heading + ": " + text;
    }

    private static String joinSections(String... sections) {
        StringBuilder sb = new StringBuilder();
        for (String s : sections) {
            if (!s.isEmpty()) {
                if (!sb.isEmpty()) {
                    sb.append("\n\n");
                }
                sb.append(s);
            }
        }
        return sb.toString();
    }

    /** One list page. Package-private seam so tests can drive paging without HTTP. */
    String fetchPage(String country, int offset) {
        String url = BASE_URL + "/en/search.json?country=" + country
                + "&sort=recent&result_limit=" + PAGE_SIZE + "&offset=" + offset;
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
            throw new AtsFetchException("Amazon jobs request failed for country " + country, e);
        }
        if (response == null) {
            throw new AtsFetchException("Empty response from Amazon jobs for country " + country);
        }
        return response;
    }

    /** A list page, or AtsFetchException — no jobs array (or an error) means the search failed. */
    private JsonNode readList(String body, String country) {
        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (Exception e) {
            throw new AtsFetchException("Could not parse Amazon jobs response for " + country, e);
        }
        JsonNode error = root.path("error");
        if (!error.isMissingNode() && !error.isNull()) {
            throw new AtsFetchException("Amazon jobs returned an error for " + country + ": " + error);
        }
        JsonNode jobs = root.get("jobs");
        if (jobs == null || !jobs.isArray()) {
            throw new AtsFetchException("No jobs array in Amazon jobs response for " + country);
        }
        return root;
    }
}
