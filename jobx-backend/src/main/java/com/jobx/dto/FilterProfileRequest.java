package com.jobx.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.PositiveOrZero;

import java.util.List;

/**
 * PUT /profile/filter body — creates or replaces the caller's filter profile.
 * Lists are normalized server-side (trim, drop blanks, case-insensitive dedupe);
 * at least one keyword must survive normalization. excludeWords may be empty.
 *
 * Location preferences (V16) are optional; null or empty means "no
 * constraint", so a client that doesn't send them keeps today's behavior.
 *  - countries: ISO-2 codes or English names ("IN", "India"); unknown → 400
 *  - cities: free text, canonicalized ("Bangalore" → "bengaluru")
 *  - workModes: REMOTE / HYBRID / ONSITE; anything else → 400
 */
public record FilterProfileRequest(
        // Bounded because every save rescores the user's whole feed, and every
        // keyword is a regex run over every job description.
        @Size(max = 50, message = "at most 50 keywords")
        List<@Size(max = 100, message = "each keyword must be at most 100 characters") String> keywords,
        @Size(max = 50, message = "at most 50 exclude words")
        List<@Size(max = 100, message = "each exclude word must be at most 100 characters") String> excludeWords,
        @PositiveOrZero(message = "expMin must be >= 0") @Max(value = 60, message = "expMin must be <= 60") Integer expMin,
        @PositiveOrZero(message = "expMax must be >= 0") @Max(value = 60, message = "expMax must be <= 60") Integer expMax,
        @Size(max = 20, message = "at most 20 countries")
        List<@Size(max = 60, message = "each country must be at most 60 characters") String> countries,
        @Size(max = 30, message = "at most 30 cities")
        List<@Size(max = 60, message = "each city must be at most 60 characters") String> cities,
        @Size(max = 3, message = "at most 3 work modes")
        List<@Size(max = 10, message = "unknown work mode") String> workModes
) {
    /** Pre-V16 shape: no location preferences. */
    public FilterProfileRequest(List<String> keywords, List<String> excludeWords, Integer expMin, Integer expMax) {
        this(keywords, excludeWords, expMin, expMax, null, null, null);
    }
}
