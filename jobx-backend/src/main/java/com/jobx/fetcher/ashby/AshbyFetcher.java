package com.jobx.fetcher.ashby;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobx.scorer.CountryHints;
import com.jobx.entity.Job;
import com.jobx.entity.Company;
import com.jobx.enums.AtsPlatform;
import com.jobx.fetcher.AtsFetchException;
import com.jobx.fetcher.AtsFetcher;
import com.jobx.fetcher.BoardPreview;
import com.jobx.fetcher.ExperienceParser;
import com.jobx.fetcher.FetchFilter;
import com.jobx.fetcher.JobLabels;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Fetcher for Ashby ATS — VERIFIED live against Aspora (2026-08-02).
 *
 * Endpoint: GET https://api.ashbyhq.com/posting-api/job-board/{token}
 * (NOT the jobPosting.list RPC endpoint — that requires an API key)
 * No auth required — public job board API. Root shape: { jobs: [], apiVersion }.
 *
 * Translation decisions (from live recon):
 *  - Filter out unlisted posts: isListed == false → skip
 *  - title            → Job.title
 *  - location         → Job.location (trailing whitespace observed live — trim)
 *  - jobUrl           → Job.applyUrl (the posting page; applyUrl field is the bare form)
 *  - publishedAt (ISO 8601 with offset) → Job.platformPostedAt
 *  - descriptionPlain → Job.description directly — no HTML stripping needed
 *  - id (UUID string) → Job.externalId
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class AshbyFetcher implements AtsFetcher {

    private static final String BASE_URL = "https://api.ashbyhq.com";

    private final WebClient.Builder webClientBuilder;
    private final ObjectMapper objectMapper;

    @Override
    public AtsPlatform supports() {
        return AtsPlatform.ASHBY;
    }


    /** One list call carries every posting in full, so refreshing stored ones is free. */

    @Override

    public boolean refreshesAllStored() {

        return true;

    }

    /**
     * An unknown token is a 404, which previewBoard throws on (verified live
     * 2026-10-31, see docs/ats-api-reference.md). So an empty board is provably
     * real and may be watched.
     */
    @Override
    public boolean distinguishesMissingBoard() {
        return true;
    }

    @Override
    public List<Job> fetch(Company company, FetchFilter filter) {
        // One call returns everything — nothing to save by filtering here.
        // FetchScheduler applies the filter to the result.
        String token = company.getBoardToken();
        String url = BASE_URL + "/posting-api/job-board/" + token;
        log.info("Fetching Ashby board: {} ({})", company.getDisplayName(), token);

        String responseBody;
        try {
            responseBody = webClientBuilder.build()
                    .get()
                    .uri(url)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block();
        } catch (Exception e) {
            throw new AtsFetchException("Ashby board request failed for token " + token, e);
        }

        if (responseBody == null) {
            throw new AtsFetchException("Empty response from Ashby for token " + token);
        }

        try {
            return parse(responseBody, company);
        } catch (AtsFetchException e) {
            throw e;
        } catch (Exception e) {
            throw new AtsFetchException("Could not parse Ashby response for token " + token, e);
        }
    }

    // Package-private seam so fixture tests can exercise the mapping without HTTP.
    List<Job> parse(String responseBody, Company company) throws Exception {
        List<Job> results = new ArrayList<>();

        JsonNode root = objectMapper.readTree(responseBody);
        JsonNode jobs = root.get("jobs");

        // A board with no openings returns an empty array, not a missing one —
        // a missing/!array "jobs" means the payload isn't a board response.
        if (jobs == null || !jobs.isArray()) {
            throw new AtsFetchException(
                    "No jobs array in Ashby response for token " + company.getBoardToken());
        }

        for (JsonNode node : jobs) {

            // Unlisted postings are hidden on the public board — skip them
            if (!node.path("isListed").asBoolean(true)) {
                log.debug("Skipping unlisted Ashby post id={}", node.path("id").asText());
                continue;
            }

            Job job = new Job();
            job.setCompany(company);
            job.setAtsPlatform(AtsPlatform.ASHBY);

            job.setExternalId(node.path("id").asText());
            job.setTitle(node.path("title").asText(""));

            // Live data has trailing whitespace ("Bangalore ") — trim
            String location = node.path("location").asText("");
            if (!location.isBlank()) {
                job.setLocation(location.trim());
            }

            // Structured countries: the primary address plus one per secondary location.
            List<String> countries = new java.util.ArrayList<>();
            countries.add(node.path("address").path("postalAddress").path("addressCountry").asText(""));
            for (JsonNode secondary : node.path("secondaryLocations")) {
                countries.add(secondary.path("address").path("postalAddress").path("addressCountry").asText(""));
            }
            job.setCountryHints(CountryHints.of(countries, true));

            // Ashby states the work mode outright; isRemote is the older flag.
            job.setWorkplaceType(JobLabels.workplaceType(node.path("workplaceType").asText(null)));
            if (job.getWorkplaceType() == null && node.path("isRemote").asBoolean(false)) {
                job.setWorkplaceType(com.jobx.enums.WorkplaceType.REMOTE);
            }

            // Display only. employmentType is an enum spelling ("FullTime").
            job.setDepartment(JobLabels.clean(node.path("department").asText(null)));
            job.setTeam(JobLabels.clean(node.path("team").asText(null)));
            job.setEmploymentType(JobLabels.employmentType(node.path("employmentType").asText(null)));

            job.setApplyUrl(node.path("jobUrl").asText(""));

            // publishedAt: ISO 8601 with offset, e.g. "2026-06-04T12:41:40.046+00:00"
            String publishedAt = node.path("publishedAt").asText("");
            if (!publishedAt.isEmpty()) {
                try {
                    job.setPlatformPostedAt(OffsetDateTime.parse(publishedAt).toInstant());
                } catch (Exception e) {
                    log.debug("Could not parse publishedAt '{}' for job {}", publishedAt, job.getExternalId());
                }
            }

            // descriptionPlain is provided directly — no HTML stripping needed
            String description = node.path("descriptionPlain").asText("");
            if (!description.isEmpty()) {
                job.setDescription(description);
                ExperienceParser.parse(description, job);
            }

            job.setRawJson(node.toString());
            job.setFirstSeenAt(Instant.now());

            results.add(job);
        }

        log.info("Translated {} listed jobs for {} (Ashby)", results.size(), company.getDisplayName());
        return results;
    }

    /**
     * One list call. Ashby's root is {@code {jobs, apiVersion}} with no company
     * name, so the preview carries no display name.
     */
    @Override
    public BoardPreview previewBoard(Company company) {
        String token = company.getBoardToken();
        String url = BASE_URL + "/posting-api/job-board/" + token;

        String responseBody;
        try {
            responseBody = webClientBuilder.build()
                    .get()
                    .uri(url)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block();
        } catch (Exception e) {
            throw new AtsFetchException("Ashby board request failed for token " + token, e);
        }

        if (responseBody == null) {
            throw new AtsFetchException("Empty response from Ashby for token " + token);
        }

        return parsePreview(responseBody, token);
    }

    // Package-private seam so tests can exercise preview parsing without HTTP.
    BoardPreview parsePreview(String responseBody, String token) {
        JsonNode root;
        try {
            root = objectMapper.readTree(responseBody);
        } catch (Exception e) {
            throw new AtsFetchException("Could not parse Ashby response for token " + token, e);
        }

        JsonNode jobs = root.get("jobs");
        if (jobs == null || !jobs.isArray()) {
            throw new AtsFetchException("No jobs array in Ashby response for token " + token);
        }

        List<String> titles = new ArrayList<>();
        int count = 0;
        for (JsonNode node : jobs) {
            // Unlisted postings are invisible on the public board — excluded
            // here too, so the count matches what fetch() would store.
            if (!node.path("isListed").asBoolean(true)) {
                continue;
            }
            count++;
            String title = node.path("title").asText("");
            if (titles.size() < BoardPreview.SAMPLE_SIZE && !title.isBlank()) {
                titles.add(title.trim());
            }
        }

        return new BoardPreview(null, count, titles);
    }
}
