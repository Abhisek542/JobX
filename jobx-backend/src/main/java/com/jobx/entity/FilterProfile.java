package com.jobx.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Per-user filter profile — the input to MatchScorer.
 *
 * Rules (scoring v2, see MatchScorer):
 *  - keywords: OR logic; strongest hit sets the base, extra hits a small bonus
 *  - excludeWords: title/employment-type hit drops the job; description-only
 *    hit is a -20 penalty
 *  - expMin/expMax: SOFT filter — out-of-range lowers score, never excludes
 *  - countries/cities/workModes (V16): HARD location filter when set; empty
 *    means no constraint. A job whose location is unknown passes.
 */
@Entity
@Table(name = "filter_profiles")
@Getter @Setter @NoArgsConstructor
public class FilterProfile {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    private User user;

    // Stored as Postgres text array
    @Column(name = "keywords", columnDefinition = "text[]")
    private List<String> keywords;

    @Column(name = "exclude_words", columnDefinition = "text[]")
    private List<String> excludeWords;


    /** ISO-2 codes, e.g. ["IN"]. Empty/null = any country. */
    @Column(name = "countries", columnDefinition = "text[]")
    private List<String> countries;

    /** Canonical city names (LocationNormalizer.canonicalCity). Empty/null = any city. Ignored for remote roles. */
    @Column(name = "cities", columnDefinition = "text[]")
    private List<String> cities;

    /** WorkplaceType names: REMOTE / HYBRID / ONSITE. Empty/null = any. */
    @Column(name = "work_modes", columnDefinition = "text[]")
    private List<String> workModes;

    // Soft experience range — MatchScorer uses these for distance penalty
    @Column(name = "exp_min")
    private Integer expMin;

    @Column(name = "exp_max")
    private Integer expMax;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}
