package com.jobx.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.jobx.entity.FilterProfile;
import com.jobx.service.ProfileRescoreCoordinator;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record FilterProfileResponse(
        UUID id,
        List<String> keywords,
        List<String> excludeWords,
        Integer expMin,
        Integer expMax,
        List<String> countries,
        List<String> cities,
        List<String> workModes,
        Instant updatedAt,
        /**
         * Only on PUT: what happened to the feed. state DONE carries the
         * counts (rescored inline); QUEUED means a large feed is being
         * rescored in the background, so poll GET /profile/filter/rescore.
         */
        @JsonInclude(JsonInclude.Include.NON_NULL)
        Rescore rescore
) {
    public record Rescore(String state, Integer created, Integer updated, Integer removed) {
        public static Rescore from(ProfileRescoreCoordinator.Outcome outcome) {
            var r = outcome.result();
            return new Rescore(outcome.state(),
                    r != null ? r.created() : null, r != null ? r.updated() : null, r != null ? r.removed() : null);
        }
    }

    public static FilterProfileResponse from(FilterProfile profile) {
        return from(profile, null);
    }

    public static FilterProfileResponse from(FilterProfile profile, Rescore rescore) {
        return new FilterProfileResponse(
                profile.getId(),
                profile.getKeywords(),
                profile.getExcludeWords(),
                profile.getExpMin(),
                profile.getExpMax(),
                orEmpty(profile.getCountries()),
                orEmpty(profile.getCities()),
                orEmpty(profile.getWorkModes()),
                profile.getUpdatedAt(),
                rescore
        );
    }

    private static List<String> orEmpty(List<String> list) {
        return list != null ? list : List.of();
    }
}
