package com.jobx.scorer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Countries an ATS states in a structured field (PR B of the India-only
 * filter, 2026-11-22), as opposed to what {@link LocationNormalizer} reads out
 * of the display string. Structured data beats free text, with one guard:
 *
 *  - {@code complete}: the fetcher knows the country of EVERY location of the
 *    posting (Workable's locations[], SmartRecruiters' single location,
 *    JSON-LD with an addressCountry on each jobLocation). The hints then
 *    replace the countries parsed from the string, which is what settles
 *    "Hyderabad" + PK as Pakistan.
 *  - not complete: the field covers only some locations (Lever's `country`
 *    is the primary location's). The hints are ADDED to the parsed
 *    countries, so they can name a country the string left out but can
 *    never erase an Indian location the string does name.
 *
 * Fetchers build these with {@link #of}, which resolves names and codes in
 * any common form ("IN", "in", "IND", "India") and skips what it can't
 * resolve. A hint with an unresolvable entry is downgraded to partial:
 * "complete" must mean every location really is accounted for.
 */
public record CountryHints(List<String> codes, boolean complete) {

    public static final CountryHints NONE = new CountryHints(List.of(), false);

    public CountryHints {
        codes = codes == null ? List.of() : List.copyOf(codes);
    }

    public boolean isEmpty() {
        return codes.isEmpty();
    }

    /**
     * @param raw      one entry per location, as the ATS wrote it (null and
     *                 blank entries count as "a location with no country")
     * @param complete true when {@code raw} has one entry for every location
     *                 of the posting
     */
    public static CountryHints of(Collection<String> raw, boolean complete) {
        if (raw == null || raw.isEmpty()) return NONE;
        Set<String> out = new LinkedHashSet<>();
        boolean allResolved = true;
        for (String value : raw) {
            String code = LocationNormalizer.toIso2(value);
            if (code == null) {
                allResolved = false;
            } else {
                out.add(code);
            }
        }
        if (out.isEmpty()) return NONE;
        return new CountryHints(new ArrayList<>(out), complete && allResolved);
    }

    /** The same countries, demoted to "some of the locations" (added, never replacing). */
    public CountryHints partial() {
        return complete ? new CountryHints(codes, false) : this;
    }

    /** One location, one country: complete when it resolves. */
    public static CountryHints single(String raw) {
        return of(raw == null ? List.of() : List.of(raw), true);
    }
}
