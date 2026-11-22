package com.jobx.entity;

import com.jobx.enums.AtsPlatform;
import com.jobx.enums.WorkplaceType;
import com.jobx.scorer.CountryHints;
import com.jobx.scorer.LocationNormalizer;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Normalized job entity — ATS-agnostic.
 *
 * The fetcher translation layer absorbs all ATS-specific field name
 * differences before anything reaches this entity. MatchScorer reads:
 * title, description, employmentType, expMin, expMax and the normalized
 * location (countryCodes, cities, workplaceType) — since V16.
 *
 * Field mapping per ATS (handled in fetcher, NOT here):
 *   Greenhouse: title, content(HTML→strip), location.name, absolute_url, first_published
 *   Lever:      text→title, descriptionPlain, categories.location, hostedUrl, createdAt(epochMs)
 *   Ashby:      title, descriptionHtml(→strip), location, jobUrl, publishedAt
 *   Workable:   title, description, location, url, created_at
 */
@Entity
@Table(name = "jobs",
       uniqueConstraints = @UniqueConstraint(columnNames = {"company_id", "external_id"}))
@Getter @Setter @NoArgsConstructor
public class Job {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "company_id", nullable = false)
    private Company company;

    // The ATS's own job ID — used for dedup on re-fetch
    // Greenhouse: integer job id (stored as String for cross-ATS consistency)
    @Column(name = "external_id", nullable = false)
    private String externalId;

    @Enumerated(EnumType.STRING)
    @Column(name = "ats_platform", nullable = false)
    private AtsPlatform atsPlatform;

    // MatchScorer input fields
    @Column(nullable = false)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String description;  // plain text, HTML already stripped by fetcher

    @Column
    private String location;     // display string; scoring reads the normalized fields below

    // Normalized location (V16, audit P0) — derived from `location` by
    // LocationNormalizer in applyNormalizedLocation(). Empty = unknown, never
    // "assume India". Null only on rows stored before V16; the scorer
    // normalizes those on the fly.
    @Column(name = "country_codes", columnDefinition = "text[]")
    private List<String> countryCodes;

    @Column(name = "cities", columnDefinition = "text[]")
    private List<String> cities;

    /**
     * REMOTE/HYBRID/ONSITE/UNKNOWN. A fetcher whose API states the work mode
     * (Lever, Ashby) sets it BEFORE applyNormalizedLocation, which keeps it as
     * the hint; otherwise it is read from the display string.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "workplace_type")
    private WorkplaceType workplaceType;

    // Display only since V8, except employmentType: since V16 an exclude word
    // in it is a hard exclusion, like one in the title. Nullable: not
    // every platform has them, and rows from before V8 were never backfilled.
    // Fetchers set them through JobLabels so spellings stay consistent.
    @Column(columnDefinition = "TEXT")
    private String department;

    @Column(columnDefinition = "TEXT")
    private String team;

    @Column(name = "employment_type", columnDefinition = "TEXT")
    private String employmentType;

    // Soft experience range — nullable if parsing from JD text fails.
    // Since V16 a fully-null range is "unknown" (half credit), not a fit.
    @Column(name = "exp_min")
    private Integer expMin;

    @Column(name = "exp_max")
    private Integer expMax;

    @Column(name = "apply_url", nullable = false)
    private String applyUrl;

    // The ATS's own "posted" timestamp — for display only ("2h ago")
    // NOT used for feed sorting — first_seen_at is used for that
    // Greenhouse: first_published (ISO 8601)
    // Lever: createdAt (epoch ms, converted)
    // Ashby: publishedAt (ISO 8601)
    @Column(name = "platform_posted_at")
    private Instant platformPostedAt;

    // When Jobx first observed this job — used for sorting and new-job alerts
    // Set by the fetcher on first insert, never updated
    @Column(name = "first_seen_at", nullable = false, updatable = false)
    private Instant firstSeenAt = Instant.now();

    // Full original ATS response — escape hatch, never used in matching
    // Stores company-specific metadata (Razorpay's "Job Location",
    // PhonePe's "Requisition Type") without polluting the typed schema
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "raw_json", columnDefinition = "jsonb")
    private String rawJson;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    // Refresh bookkeeping (V16, audit P1). contentHash fingerprints every
    // field a re-fetch may change; FetchScheduler compares it to decide
    // whether a known posting changed. lastCheckedAt drives the per-board
    // refresh budget for detail-call fetchers; lastChangedAt is diagnostics.
    @Column(name = "content_hash")
    private String contentHash;

    @Column(name = "last_checked_at")
    private Instant lastCheckedAt;

    /**
     * Countries the ATS states in a structured field (PR B of the India
     * filter). Set by the fetcher before applyNormalizedLocation, which folds
     * them into countryCodes; never persisted.
     */
    @Transient
    private CountryHints countryHints = CountryHints.NONE;

    @Column(name = "last_changed_at")
    private Instant lastChangedAt;

    /**
     * Derives countryCodes/cities/workplaceType from the display location.
     * Called once per fetched posting, before the fingerprint is taken.
     */
    public void applyNormalizedLocation() {
        LocationNormalizer.Normalized n = LocationNormalizer.normalize(location, workplaceType, countryHints);
        countryCodes = n.countryCodes();
        cities = n.cities();
        workplaceType = n.workplaceType();
    }

    /**
     * The normalized location, computing it for a pre-V16 row that never
     * stored one.
     */
    public LocationNormalizer.Normalized normalizedLocation() {
        if (workplaceType == null) {
            return LocationNormalizer.normalize(location);
        }
        return new LocationNormalizer.Normalized(
                countryCodes != null ? countryCodes : List.of(),
                cities != null ? cities : List.of(),
                workplaceType);
    }

    /**
     * SHA-256 over every field a re-fetch can change. Fields are joined with
     * a separator that can't occur in them, so "ab"+"c" and "a"+"bc" differ.
     * platformPostedAt is left out on purpose: a refresh must never move the
     * TTL clock.
     */
    public String computeContentHash() {
        String joined = String.join("\u0001",
                Objects.toString(title, ""), Objects.toString(description, ""),
                Objects.toString(location, ""), Objects.toString(workplaceType, ""),
                Objects.toString(department, ""), Objects.toString(team, ""),
                Objects.toString(employmentType, ""), Objects.toString(expMin, ""),
                Objects.toString(expMax, ""), Objects.toString(applyUrl, ""));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(joined.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * Copies every refreshable field from a freshly fetched copy of this same
     * posting. Identity, firstSeenAt, createdAt and platformPostedAt (the TTL
     * clock) are kept.
     *
     * @return true when a field the scorer reads changed, so matches need
     *         reconciling; false when only display fields moved.
     */
    public boolean refreshFrom(Job fresh) {
        // Location is compared by its effective normalized value, not the raw
        // columns: a pre-V16 row has them null but is scored by normalizing
        // its display string on the fly, so filling them in on the first
        // refresh is a backfill, not a change (and must not flag every match
        // on the board as stale).
        LocationNormalizer.Normalized before = normalizedLocation();
        LocationNormalizer.Normalized after = fresh.normalizedLocation();
        boolean scoringChanged = !Objects.equals(title, fresh.title)
                || !Objects.equals(description, fresh.description)
                || !Objects.equals(employmentType, fresh.employmentType)
                || !Objects.equals(expMin, fresh.expMin)
                || !Objects.equals(expMax, fresh.expMax)
                || !Objects.equals(before.countryCodes(), after.countryCodes())
                || !Objects.equals(before.cities(), after.cities())
                || before.workplaceType() != after.workplaceType();
        title = fresh.title;
        description = fresh.description;
        location = fresh.location;
        countryCodes = fresh.countryCodes;
        cities = fresh.cities;
        workplaceType = fresh.workplaceType;
        department = fresh.department;
        team = fresh.team;
        employmentType = fresh.employmentType;
        expMin = fresh.expMin;
        expMax = fresh.expMax;
        applyUrl = fresh.applyUrl;
        if (fresh.rawJson != null) {
            rawJson = fresh.rawJson;
        }
        contentHash = fresh.contentHash;
        return scoringChanged;
    }
}
