package com.jobx.scorer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobx.entity.FilterProfile;
import com.jobx.entity.Job;
import com.jobx.enums.WorkplaceType;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Per-user job matching engine — scoring v2 (job-matching audit, 2026-11-21).
 *
 * v1 was "verified, don't redesign". v2 replaces three of its rules, each
 * explicitly approved by the product owner on 2026-11-21, and adds location:
 *
 *  0. Location (NEW, hard when set). The profile may restrict countries,
 *     cities and work modes. A job whose normalized location contradicts a
 *     set restriction is excluded. A job whose location is UNKNOWN passes
 *     and is labelled "unknown": never silently India, never silently a match.
 *     City restrictions don't apply to remote roles.
 *  1. Exclude words, field-aware (was: anywhere → drop). A hit in the title
 *     or the employment type drops the job. A description-only hit costs
 *     {@value #DESCRIPTION_EXCLUDE_PENALTY} points and the job stays, because
 *     "we mentor our interns" must not veto a senior role.
 *  2. Keywords, OR (unchanged), but scored by strength (was: coverage). The
 *     strongest hit sets the base (title {@value #TITLE_BASE}, description-only
 *     {@value #DESCRIPTION_BASE}), and each extra hit's weight (title 2,
 *     description 1) adds {@value #BONUS_PER_WEIGHT}, capped at
 *     +{@value #BONUS_CAP}. Adding a keyword a job lacks can no longer lower
 *     that job's score. Keywords match their curated aliases (KeywordAliases).
 *  3. Experience, still SOFT. Known overlap = 30; gap = max(0, 30 - 10/yr);
 *     job range unknown = {@value #EXPERIENCE_UNKNOWN} (was 30); profile with
 *     no preference = 30. A null bound is open (min → 0, max → ∞), and a
 *     job range with min > max is read as swapped.
 *  4. Total = keyword + experience - description-exclude penalty, clamped to
 *     0–100.
 *
 * Every result carries an {@link Explanation}, which MatchingService stores
 * on the match with {@link #SCORING_VERSION}. Matching itself (Unicode word
 * boundaries, symbol-edged keywords like C++) lives in TextMatch.
 * landing-scorer.ts mirrors rules 1–4, and shared/scoring-vectors.json pins
 * the two together.
 */
@Service
public class MatchScorer {

    /** Bump whenever a rule here, in TextMatch or in KeywordAliases changes a score. */
    public static final int SCORING_VERSION = 2;

    static final int TITLE_BASE = 60;
    static final int DESCRIPTION_BASE = 40;
    static final int BONUS_PER_WEIGHT = 5;
    static final int BONUS_CAP = 10;
    static final int KEYWORD_MAX = 70;
    static final int EXPERIENCE_MAX = 30;
    static final int EXPERIENCE_UNKNOWN = 15;
    static final int EXPERIENCE_PER_YEAR = 10;
    static final int DESCRIPTION_EXCLUDE_PENALTY = 20;
    /**
     * Description characters scanned. Requirements sit near the top of a
     * posting. The cap keeps one pathological page (a whole careers site
     * pasted into a description) from dominating a rescore.
     */
    static final int MAX_SCANNED_DESCRIPTION = 50_000;

    private static final ObjectMapper JSON = new ObjectMapper();

    // ------------------------------------------------------------ results ----

    /** Where a keyword hit: "title" or "description". matchedAs is the spelling found (an alias, or the keyword itself). */
    public record KeywordHit(String keyword, String field, String matchedAs) {}

    /** An exclude word that fired. hard = it dropped the job (title/employment type); otherwise it cost the penalty. */
    public record ExcludeHit(String word, String field, boolean hard) {}

    /** state: "fit", "gap", "unknown" (job range not known) or "no_preference" (profile has no range). */
    public record ExperienceResult(String state, int gapYears, int points) {}

    /**
     * state: "matched", "unknown" (a restriction is set but the job's location
     * couldn't be read), "no_preference" or "excluded". detail is a human
     * sentence for the UI.
     */
    public record LocationResult(String state, String detail, List<String> countryCodes,
                                 List<String> cities, String workplaceType) {}

    public record Explanation(int scoringVersion, List<KeywordHit> keywordHits, int keywordPoints,
                              List<ExcludeHit> exclusions, int exclusionPenalty,
                              ExperienceResult experience, LocationResult location) {

        public String toJson() {
            try {
                return JSON.writeValueAsString(this);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("cannot serialize match explanation", e);
            }
        }
    }

    /**
     * explanation is null only for an excluded job whose exclusion happened
     * before scoring (location or hard exclude word); reason says why.
     */
    public record ScoredJob(Job job, int score, boolean excluded, String reason,
                            List<String> matchedKeywords, Explanation explanation) {}

    // --------------------------------------------------------- compilation ----

    private record Term(String spelling, Pattern pattern) {}

    private record CompiledKeyword(String keyword, List<Term> spellings) {}

    /**
     * A profile with every regex compiled once (audit P1). Build it with
     * {@link #compile} and reuse it across all the jobs being scored.
     * Immutable and thread-safe.
     */
    public static final class CompiledProfile {
        private final List<CompiledKeyword> keywords;
        private final List<Term> excludes;
        private final Integer expMin;
        private final Integer expMax;
        private final Set<String> countries;
        private final Set<String> cities;
        private final Set<String> workModes;

        private CompiledProfile(FilterProfile profile) {
            List<CompiledKeyword> kws = new ArrayList<>();
            for (String kw : nonNull(profile.getKeywords())) {
                if (kw == null || kw.isBlank()) continue;
                List<Term> spellings = new ArrayList<>();
                for (String spelling : KeywordAliases.expand(kw)) {
                    Pattern p = TextMatch.compile(spelling);
                    if (p != null) spellings.add(new Term(spelling, p));
                }
                kws.add(new CompiledKeyword(kw.trim(), spellings));
            }
            this.keywords = List.copyOf(kws);
            List<Term> ex = new ArrayList<>();
            for (String word : nonNull(profile.getExcludeWords())) {
                Pattern p = TextMatch.compile(word);
                if (p != null) ex.add(new Term(word.trim(), p));
            }
            this.excludes = List.copyOf(ex);
            this.expMin = profile.getExpMin();
            this.expMax = profile.getExpMax();
            this.countries = Set.copyOf(nonNull(profile.getCountries()));
            this.cities = Set.copyOf(nonNull(profile.getCities()));
            this.workModes = Set.copyOf(nonNull(profile.getWorkModes()));
        }

        public ScoredJob score(Job job) {
            // 0. Location — cheapest, and a hard gate when the profile sets it.
            LocationResult location = location(job);
            if ("excluded".equals(location.state())) {
                return excluded(job, "excluded: " + location.detail(), location);
            }

            String titleLc = TextMatch.lower(job.getTitle());
            String description = job.getDescription() != null ? job.getDescription() : "";
            if (description.length() > MAX_SCANNED_DESCRIPTION) {
                description = description.substring(0, MAX_SCANNED_DESCRIPTION);
            }
            String descLc = TextMatch.lower(description);
            String typeLc = TextMatch.lower(job.getEmploymentType());

            // 1. Exclude words, field-aware.
            List<ExcludeHit> exclusions = new ArrayList<>();
            for (Term ex : excludes) {
                String hardField = ex.pattern().matcher(titleLc).find() ? "title"
                        : ex.pattern().matcher(typeLc).find() ? "employment_type" : null;
                if (hardField != null) {
                    return excluded(job, "excluded: " + hardField.replace('_', ' ')
                            + " contains \"" + ex.spelling() + "\"", location);
                }
                if (ex.pattern().matcher(descLc).find()) {
                    exclusions.add(new ExcludeHit(ex.spelling(), "description", false));
                }
            }

            // 2. Keywords, OR, scored by strength.
            List<KeywordHit> hits = new ArrayList<>();
            int weight = 0;
            boolean anyTitle = false;
            for (CompiledKeyword kw : keywords) {
                KeywordHit hit = find(kw, titleLc, "title");
                if (hit == null) hit = find(kw, descLc, "description");
                if (hit == null) continue;
                hits.add(hit);
                boolean inTitle = hit.field().equals("title");
                anyTitle |= inTitle;
                weight += inTitle ? 2 : 1;
            }
            if (hits.isEmpty()) {
                return excluded(job, "excluded: matched none of your keywords", location);
            }
            int strongest = anyTitle ? 2 : 1;
            int base = anyTitle ? TITLE_BASE : DESCRIPTION_BASE;
            int bonus = Math.min(BONUS_CAP, BONUS_PER_WEIGHT * (weight - strongest));
            int keywordPoints = Math.min(KEYWORD_MAX, base + bonus);

            // 3. Experience, soft.
            ExperienceResult experience = experience(job);

            int penalty = DESCRIPTION_EXCLUDE_PENALTY * exclusions.size();
            int total = Math.max(0, Math.min(100, keywordPoints + experience.points() - penalty));

            Explanation explanation = new Explanation(SCORING_VERSION, List.copyOf(hits), keywordPoints,
                    List.copyOf(exclusions), penalty, experience, location);
            List<String> matched = hits.stream().map(KeywordHit::keyword).toList();
            return new ScoredJob(job, total, false, reason(matched, experience, exclusions, location),
                    matched, explanation);
        }

        private static KeywordHit find(CompiledKeyword kw, String textLc, String field) {
            for (Term t : kw.spellings()) {
                if (t.pattern().matcher(textLc).find()) {
                    return new KeywordHit(kw.keyword(), field, t.spelling());
                }
            }
            return null;
        }

        private ExperienceResult experience(Job job) {
            if (expMin == null && expMax == null) {
                return new ExperienceResult("no_preference", 0, EXPERIENCE_MAX);
            }
            Integer jMin = job.getExpMin();
            Integer jMax = job.getExpMax();
            if (jMin == null && jMax == null) {
                return new ExperienceResult("unknown", 0, EXPERIENCE_UNKNOWN);
            }
            if (jMin != null && jMax != null && jMin > jMax) {
                Integer t = jMin;
                jMin = jMax;
                jMax = t;
            }
            int gap = 0;
            if (jMax != null && expMin != null && jMax < expMin) {
                gap = expMin - jMax;
            } else if (jMin != null && expMax != null && jMin > expMax) {
                gap = jMin - expMax;
            }
            return gap == 0
                    ? new ExperienceResult("fit", 0, EXPERIENCE_MAX)
                    : new ExperienceResult("gap", gap, Math.max(0, EXPERIENCE_MAX - gap * EXPERIENCE_PER_YEAR));
        }

        private LocationResult location(Job job) {
            LocationNormalizer.Normalized loc = job.normalizedLocation();
            String type = loc.workplaceType().name();
            if (countries.isEmpty() && cities.isEmpty() && workModes.isEmpty()) {
                return new LocationResult("no_preference", "no location preference",
                        loc.countryCodes(), loc.cities(), type);
            }
            boolean unknown = false;

            if (!workModes.isEmpty()) {
                if (loc.workplaceType() == WorkplaceType.UNKNOWN) {
                    unknown = true;
                } else if (!workModes.contains(type)) {
                    return new LocationResult("excluded", type.toLowerCase() + " roles aren't in your work modes",
                            loc.countryCodes(), loc.cities(), type);
                }
            }
            if (!countries.isEmpty()) {
                if (!loc.hasCountry()) {
                    unknown = true;
                } else if (loc.countryCodes().stream().noneMatch(countries::contains)) {
                    return new LocationResult("excluded",
                            String.join(", ", loc.countryCodes().stream().map(LocationNormalizer::countryName).toList())
                                    + " isn't in your countries",
                            loc.countryCodes(), loc.cities(), type);
                }
            }
            if (!cities.isEmpty() && loc.workplaceType() != WorkplaceType.REMOTE) {
                if (loc.cities().isEmpty()) {
                    unknown = true;
                } else if (loc.cities().stream().noneMatch(cities::contains)) {
                    return new LocationResult("excluded", String.join(", ", loc.cities()) + " isn't in your cities",
                            loc.countryCodes(), loc.cities(), type);
                }
            }
            return unknown
                    ? new LocationResult("unknown", "location couldn't be confirmed against your preferences",
                            loc.countryCodes(), loc.cities(), type)
                    : new LocationResult("matched", "location fits your preferences",
                            loc.countryCodes(), loc.cities(), type);
        }

        private static ScoredJob excluded(Job job, String reason, LocationResult location) {
            Explanation explanation = new Explanation(SCORING_VERSION, List.of(), 0, List.of(), 0, null, location);
            return new ScoredJob(job, 0, true, reason, List.of(), explanation);
        }

        private static String reason(List<String> matched, ExperienceResult exp,
                                     List<ExcludeHit> exclusions, LocationResult location) {
            StringBuilder sb = new StringBuilder("matched [").append(String.join(", ", matched)).append("]");
            switch (exp.state()) {
                case "gap" -> sb.append("; experience ").append(exp.gapYears()).append("yr outside your range (soft penalty)");
                case "unknown" -> sb.append("; experience unknown");
                default -> sb.append("; experience fits");
            }
            if (!exclusions.isEmpty()) {
                sb.append("; description mentions excluded ")
                        .append(String.join(", ", exclusions.stream().map(e -> "\"" + e.word() + "\"").toList()));
            }
            if ("unknown".equals(location.state())) {
                sb.append("; location unknown");
            }
            return sb.toString();
        }
    }

    private static <T> List<T> nonNull(List<T> list) {
        if (list == null) return List.of();
        return list.stream().filter(java.util.Objects::nonNull).toList();
    }

    // -------------------------------------------------------------- API ----

    /** Compile once, score many. */
    public CompiledProfile compile(FilterProfile profile) {
        return new CompiledProfile(profile);
    }

    /** One-off scoring. Loops should {@link #compile} once instead. */
    public ScoredJob score(FilterProfile profile, Job job) {
        return compile(profile).score(job);
    }

    /**
     * Ranks all non-excluded jobs for a user in the feed's canonical order:
     * score DESC, firstSeenAt DESC, id ASC. The tie-breakers make the order
     * deterministic (audit §4). MatchRepository's feed query uses the same order.
     */
    public List<ScoredJob> rank(FilterProfile profile, List<Job> jobs) {
        CompiledProfile compiled = compile(profile);
        Comparator<ScoredJob> order = Comparator
                .comparingInt(ScoredJob::score).reversed()
                .thenComparing(sj -> sj.job().getFirstSeenAt(), Comparator.nullsLast(Comparator.<Instant>reverseOrder()))
                .thenComparing(sj -> sj.job().getId(), Comparator.nullsLast(Comparator.<UUID>naturalOrder()));
        return jobs.stream()
                .map(compiled::score)
                .filter(sj -> !sj.excluded())
                .sorted(order)
                .toList();
    }
}
