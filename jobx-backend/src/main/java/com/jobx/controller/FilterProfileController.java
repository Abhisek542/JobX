package com.jobx.controller;

import com.jobx.dto.FilterProfileRequest;
import com.jobx.dto.FilterProfileResponse;
import com.jobx.entity.FilterProfile;
import com.jobx.entity.User;
import com.jobx.enums.WorkplaceType;
import com.jobx.repository.FilterProfileRepository;
import com.jobx.scorer.LocationNormalizer;
import com.jobx.service.ProfileRescoreCoordinator;
import com.jobx.util.TextLists;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * CRUD for the caller's single filter profile — the largest functional gap from
 * V1_IMPROVEMENTS.md P0: MatchScorer existed but users could only get a profile
 * via manual SQL. One profile per user (DB-enforced unique user_id); PUT upserts.
 *
 * Deleting the profile stops NEW matches from being created (the scheduler skips
 * users without a profile) but keeps existing Match rows.
 */
@RestController
@RequestMapping("/profile/filter")
@RequiredArgsConstructor
public class FilterProfileController {

    private final FilterProfileRepository filterProfileRepository;
    private final ProfileRescoreCoordinator rescoreCoordinator;

    @GetMapping
    public FilterProfileResponse get(@AuthenticationPrincipal User user) {
        return FilterProfileResponse.from(requireProfile(user));
    }

    @PutMapping
    public FilterProfileResponse upsert(@AuthenticationPrincipal User user,
                                        @Valid @RequestBody FilterProfileRequest request) {
        List<String> keywords = TextLists.normalize(request.keywords());
        List<String> excludeWords = TextLists.normalize(request.excludeWords());

        // Matching is OR over keywords — an empty list would mean "match nothing",
        // which reads as a broken feed. Require at least one real keyword.
        if (keywords.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "at least one keyword is required");
        }
        if (request.expMin() != null && request.expMax() != null
                && request.expMin() > request.expMax()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "expMin must be <= expMax");
        }

        List<String> countries = normalizeCountries(request.countries());
        List<String> cities = normalizeCities(request.cities());
        List<String> workModes = normalizeWorkModes(request.workModes());

        FilterProfile profile = filterProfileRepository.findByUser(user)
                .orElseGet(() -> {
                    FilterProfile created = new FilterProfile();
                    created.setUser(user);
                    return created;
                });

        profile.setKeywords(keywords);
        profile.setExcludeWords(excludeWords);
        profile.setExpMin(request.expMin());
        profile.setExpMax(request.expMax());
        profile.setCountries(countries);
        profile.setCities(cities);
        profile.setWorkModes(workModes);
        profile.setUpdatedAt(Instant.now());

        FilterProfile saved = filterProfileRepository.save(profile);

        // Reconcile the existing feed against the new rules — without this, a
        // profile created after a board was already fetched leaves the feed
        // empty until the board happens to post something new. Inline for a
        // normal feed; queued in the background for a large one (audit P1).
        ProfileRescoreCoordinator.Outcome outcome = rescoreCoordinator.rescoreAfterSave(user, saved);

        return FilterProfileResponse.from(saved, FilterProfileResponse.Rescore.from(outcome));
    }

    /**
     * Where a background rescore stands: IDLE (nothing pending; lastResult is
     * the most recent run), QUEUED or RUNNING. The client polls this after a
     * PUT answered rescore.state = QUEUED, and reloads the feed once IDLE.
     */
    @GetMapping("/rescore")
    public Map<String, Object> rescoreStatus(@AuthenticationPrincipal User user) {
        ProfileRescoreCoordinator.Status status = rescoreCoordinator.status(user);
        var last = status.lastResult();
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("state", status.state().name());
        body.put("lastCompletedAt", status.lastCompletedAt());
        body.put("created", last != null ? last.created() : null);
        body.put("updated", last != null ? last.updated() : null);
        body.put("removed", last != null ? last.removed() : null);
        return body;
    }

    private static List<String> normalizeCountries(List<String> raw) {
        Set<String> out = new LinkedHashSet<>();
        for (String c : TextLists.normalize(raw)) {
            String code = LocationNormalizer.countryCode(c);
            if (code == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown country: " + c);
            }
            out.add(code);
        }
        return new ArrayList<>(out);
    }

    private static List<String> normalizeCities(List<String> raw) {
        Set<String> out = new LinkedHashSet<>();
        for (String c : TextLists.normalize(raw)) {
            out.add(LocationNormalizer.canonicalCity(c));
        }
        return new ArrayList<>(out);
    }

    private static List<String> normalizeWorkModes(List<String> raw) {
        Set<String> out = new LinkedHashSet<>();
        for (String m : TextLists.normalize(raw)) {
            String mode = m.toUpperCase(Locale.ROOT).replaceAll("[^A-Z]", "");
            if (mode.equals(WorkplaceType.UNKNOWN.name())
                    || java.util.Arrays.stream(WorkplaceType.values()).noneMatch(t -> t.name().equals(mode))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "unknown work mode: " + m + " (use REMOTE, HYBRID or ONSITE)");
            }
            out.add(mode);
        }
        return new ArrayList<>(out);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal User user) {
        filterProfileRepository.delete(requireProfile(user));
    }

    private FilterProfile requireProfile(User user) {
        return filterProfileRepository.findByUser(user)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "no filter profile yet"));
    }
}
