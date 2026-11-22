package com.jobx.scorer;

import com.jobx.entity.Job;

/**
 * The app-wide India-only rule (decided 2026-11-22): Jobx stores only postings
 * that are in India, for every user, with no opt-out. FetchScheduler asks this
 * once per fetched posting, before anything is saved, and tombstones a
 * NON_INDIA posting instead of storing it.
 *
 * The rules, in order:
 *  1. Any location in India keeps the posting ("Bengaluru; London" stays,
 *     shown as the board wrote it). Remote with India named counts.
 *  2. Otherwise, a named foreign country, state, province or city, or a
 *     region that excludes India ("Remote - EMEA", "LATAM"), drops it.
 *  3. Everything else is UNKNOWN and is kept: a blank location, "Multiple
 *     locations", bare "Remote", "Anywhere", "Global", "APAC", "Asia".
 *     Indian boards often leave the city out because India is assumed, and
 *     missing a real job is worse than showing a stray foreign one.
 *
 * Bump {@link #CLASSIFIER_VERSION} whenever this class or the vocabulary in
 * {@link LocationNormalizer} changes. On startup the NON_INDIA tombstones
 * written by an older version are deleted (NonIndiaTombstoneReaper), so the
 * next cycle judges those postings again with the better rules.
 */
public final class IndiaLocationFilter {

    /** Version of the rules + vocabulary. Stored on every NON_INDIA tombstone. */
    public static final int CLASSIFIER_VERSION = 2;

    public enum Verdict {
        /** At least one location is in India. */
        INDIA,
        /** Nothing could be placed; kept and labelled "Location not listed". */
        UNKNOWN,
        /** Every placed location is outside India. Never stored. */
        NON_INDIA;

        public boolean keep() {
            return this != NON_INDIA;
        }
    }

    private IndiaLocationFilter() {
    }

    /** Judges a fetched posting. Call after {@link Job#applyNormalizedLocation()}. */
    public static Verdict classify(Job job) {
        return classify(job.normalizedLocation(), job.getLocation());
    }

    public static Verdict classify(LocationNormalizer.Normalized location, String displayLocation) {
        if (location.countryCodes().contains("IN")) {
            return Verdict.INDIA;
        }
        if (location.hasCountry() || LocationNormalizer.namesForeignRegion(displayLocation)) {
            return Verdict.NON_INDIA;
        }
        return Verdict.UNKNOWN;
    }
}
