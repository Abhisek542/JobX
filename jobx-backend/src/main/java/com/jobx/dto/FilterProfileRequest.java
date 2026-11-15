package com.jobx.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.PositiveOrZero;

import java.util.List;

/**
 * PUT /profile/filter body — creates or replaces the caller's filter profile.
 * Lists are normalized server-side (trim, drop blanks, case-insensitive dedupe);
 * at least one keyword must survive normalization. excludeWords may be empty.
 */
public record FilterProfileRequest(
        // Bounded because every save rescores the user's whole feed, and every
        // keyword is a regex run over every job description.
        @Size(max = 50, message = "at most 50 keywords")
        List<@Size(max = 100, message = "each keyword must be at most 100 characters") String> keywords,
        @Size(max = 50, message = "at most 50 exclude words")
        List<@Size(max = 100, message = "each exclude word must be at most 100 characters") String> excludeWords,
        @PositiveOrZero(message = "expMin must be >= 0") @Max(value = 60, message = "expMin must be <= 60") Integer expMin,
        @PositiveOrZero(message = "expMax must be >= 0") @Max(value = 60, message = "expMax must be <= 60") Integer expMax
) {
}
