package com.jobx.fetcher;

import com.jobx.entity.Job;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Best-effort extraction of an experience range from JD free text, shared by
 * every AtsFetcher.
 *
 * Sets expMin and/or expMax on the job. Both stay null when nothing credible
 * is found, which MatchScorer reports as "experience unknown" (half credit)
 * rather than a fit. Experience never hard-excludes.
 *
 * v2 (audit P2). v1 returned the FIRST "N years" anywhere in the text, so
 * "Founded 15+ years ago" or "20 days of leave" style numbers could become
 * the requirement. Now every candidate is collected with its context and one
 * is chosen:
 *  - a candidate whose surroundings say company history, leave, notice period
 *    or age ("founded", "years ago", "year-old") is discarded;
 *  - candidates near requirement language ("experience", "required",
 *    "minimum", "must") or inside a requirements section ("Requirements",
 *    "Qualifications", "What you'll need"…) outrank the rest;
 *  - ties go to the more specific form (a range beats a minimum), then to the
 *    earliest.
 *
 * Forms handled: "3-5 years" (any dash: - – — ‐ ‑ −), "3 to 5 years",
 * "5+ years", "minimum 2 years", "at least 2 years", "2 years minimum",
 * "2 years or more", "3 years of experience". A range written max-first is
 * swapped, and anything above 40 years is ignored as not a requirement.
 *
 * Structured data beats free text. A JSON-LD posting's
 * experienceRequirements.monthsOfExperience goes through
 * {@link #applyMonths}. The JSON APIs (SmartRecruiters, Workable) publish
 * only a seniority label, not years, so they have nothing structured to use.
 */
public final class ExperienceParser {

    private static final String YEARS = "\\s*\\+?\\s*(?:years?|yrs?)(?![a-z])";
    private static final String DASH_CHARS = "\\-–—‐‑−";
    private static final String DASH = "[" + DASH_CHARS + "]";

    private static final Pattern RANGE = Pattern.compile(
            "(?<!\\d)(\\d{1,2})\\s*(?:" + DASH + "|to)\\s*(\\d{1,2})" + YEARS, Pattern.CASE_INSENSITIVE);
    private static final Pattern PLUS = Pattern.compile(
            "(?<![\\d" + DASH_CHARS + "])(\\d{1,2})\\s*\\+\\s*(?:years?|yrs?)(?![a-z])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern MIN_PREFIX = Pattern.compile(
            "(?:minimum(?:\\s+of)?|at\\s+least|min\\.?)\\s+(\\d{1,2})" + YEARS, Pattern.CASE_INSENSITIVE);
    private static final Pattern MIN_SUFFIX = Pattern.compile(
            "(?<![\\d" + DASH_CHARS + "])(\\d{1,2})\\s*(?:years?|yrs?)\\s*\\(?\\s*"
                    + "(?:minimum|min\\.?|or\\s+more|or\\s+above|and\\s+above|plus)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern OF_EXPERIENCE = Pattern.compile(
            "(?<![\\d" + DASH_CHARS + "])(\\d{1,2})\\s*(?:years?|yrs?)\\s+(?:of\\s+)?"
                    + "(?:[\\w/+#.-]+\\s+){0,4}?(?:experience|exp\\b)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern NEGATIVE_CONTEXT = Pattern.compile(
            "founded|in business|years ago|anniversary|legacy|heritage|journey|since\\s+(?:19|20)\\d\\d"
                    + "|\\bleave\\b|vacation|holiday|notice period|warranty|we've been|we have been"
                    + "|year[s]?[- ]old|history",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern POSITIVE_CONTEXT = Pattern.compile(
            "experience|\\bexp\\b|require|qualification|minimum|\\bmust\\b|should have|proven|background|hands-on",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SECTION_HEADING = Pattern.compile(
            "requirements|qualifications|what you(?:'|’)?ll need|what you need|what we(?:'|’)?re looking for"
                    + "|must[- ]haves?|who you are|what you bring|you have|skills (?:and|&) experience|eligibility",
            Pattern.CASE_INSENSITIVE);

    static final int MAX_PLAUSIBLE_YEARS = 40;
    private static final int CONTEXT = 80;
    private static final int TIGHT_CONTEXT = 25;

    /** One possible requirement found in the text. specificity: range 2, minimum 1. */
    record Candidate(int start, Integer min, Integer max, int specificity, int rank) {}

    private ExperienceParser() {
    }

    public static void parse(String text, Job job) {
        if (text == null || text.isBlank()) return;
        List<Candidate> candidates = candidates(text);
        if (candidates.isEmpty()) return;
        Candidate best = candidates.stream()
                .max(Comparator.comparingInt(Candidate::rank)
                        .thenComparingInt(Candidate::specificity)
                        .thenComparing(Comparator.comparingInt(Candidate::start).reversed()))
                .orElseThrow();
        job.setExpMin(best.min());
        job.setExpMax(best.max());
    }

    /**
     * Structured experience from schema.org OccupationalExperienceRequirements.
     * Overrides whatever free text produced, since the employer stated it
     * outright. Months are rounded down to whole years; null leaves the job
     * untouched.
     */
    public static void applyMonths(Integer monthsOfExperience, Job job) {
        if (monthsOfExperience == null || monthsOfExperience < 0) return;
        int years = monthsOfExperience / 12;
        if (years > MAX_PLAUSIBLE_YEARS) return;
        job.setExpMin(years);
        job.setExpMax(null);
    }

    static List<Candidate> candidates(String text) {
        int sectionStart = -1;
        Matcher heading = SECTION_HEADING.matcher(text);
        if (heading.find()) sectionStart = heading.start();

        List<Candidate> out = new ArrayList<>();
        List<int[]> taken = new ArrayList<>();
        collect(text, RANGE, 2, true, sectionStart, out, taken);
        collect(text, MIN_PREFIX, 1, false, sectionStart, out, taken);
        collect(text, MIN_SUFFIX, 1, false, sectionStart, out, taken);
        collect(text, PLUS, 1, false, sectionStart, out, taken);
        collect(text, OF_EXPERIENCE, 1, false, sectionStart, out, taken);
        return out;
    }

    private static void collect(String text, Pattern pattern, int specificity, boolean range,
                                int sectionStart, List<Candidate> out, List<int[]> taken) {
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            int start = m.start();
            int end = m.end();
            // A span already claimed by a more specific form ("3-5 years" also
            // contains "5 years") is not a second candidate.
            if (taken.stream().anyMatch(t -> start < t[1] && end > t[0])) continue;

            Integer min = Integer.parseInt(m.group(1));
            Integer max = range ? Integer.valueOf(Integer.parseInt(m.group(2))) : null;
            if (max != null && min > max) {
                Integer t = min;
                min = max;
                max = t;
            }
            if (min > MAX_PLAUSIBLE_YEARS || (max != null && max > MAX_PLAUSIBLE_YEARS)) continue;

            String window = text.substring(Math.max(0, start - CONTEXT), Math.min(text.length(), end + CONTEXT))
                    .toLowerCase(Locale.ROOT);
            String after = text.substring(end, Math.min(text.length(), end + 12)).toLowerCase(Locale.ROOT);
            String tight = text.substring(Math.max(0, start - TIGHT_CONTEXT), Math.min(text.length(), end + TIGHT_CONTEXT))
                    .toLowerCase(Locale.ROOT);
            // Right next to the number, history/leave wording is decisive. Further
            // out it only counts when nothing requirement-like is nearby either.
            if (NEGATIVE_CONTEXT.matcher(tight).find()) continue;
            if (NEGATIVE_CONTEXT.matcher(window).find() && !POSITIVE_CONTEXT.matcher(window).find()) continue;
            if (after.matches("^[\\s-]*old.*")) continue;

            int rank = (POSITIVE_CONTEXT.matcher(window).find() ? 2 : 0)
                    + (sectionStart >= 0 && start > sectionStart ? 1 : 0);
            taken.add(new int[]{start, end});
            out.add(new Candidate(start, min, max, specificity, rank));
        }
    }
}
