package com.jobx.scorer;

import com.jobx.enums.WorkplaceType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Structured country hints (India filter PR B): parsing and how they merge with the string. */
class CountryHintsTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "NULL", textBlock = """
            IN                       | IN
            in                       | IN
            IND                      | IN
            India                    | IN
            india                    | IN
            US                       | US
            USA                      | US
            United States            | US
            United States of America | US
            UK                       | GB
            United Kingdom           | GB
            CAN                      | CA
            United Arab Emirates     | AE
            Lithuania                | LT
            ' '                      | NULL
            None                     | NULL
            ZZ                       | NULL
            en-in                    | NULL
            India and Singapore      | NULL
            """)
    void resolvesWhatAtsesWrite(String raw, String expected) {
        assertEquals(expected, LocationNormalizer.toIso2(raw));
    }

    @Test
    void anUnresolvableEntryMakesTheHintPartial() {
        CountryHints hints = CountryHints.of(Arrays.asList("IN", null), true);
        assertEquals(List.of("IN"), hints.codes());
        assertFalse(hints.complete(), "a location with no country means the hint doesn't cover the posting");
    }

    @Test
    void duplicatesCollapseAndNothingResolvedIsNone() {
        assertEquals(List.of("IN"), CountryHints.of(List.of("IN", "India", "ind"), true).codes());
        assertEquals(CountryHints.NONE, CountryHints.of(List.of("", "ZZ"), true));
        assertEquals(CountryHints.NONE, CountryHints.single(null));
    }

    @Test
    void completeHintsReplaceTheParsedCountries() {
        // The Pakistani Hyderabad: the string alone reads it as India.
        var parsed = LocationNormalizer.normalize("Hyderabad", null);
        assertEquals(List.of("IN"), parsed.countryCodes());

        var hinted = LocationNormalizer.normalize("Hyderabad", null, CountryHints.single("PK"));
        assertEquals(List.of("PK"), hinted.countryCodes());
        assertEquals(List.of("hyderabad"), hinted.cities(), "cities still come from the string");
    }

    @Test
    void partialHintsAreAddedNeverReplacing() {
        var hinted = LocationNormalizer.normalize("Bengaluru", null, CountryHints.single("SG").partial());
        assertEquals(List.of("IN", "SG"), hinted.countryCodes());
    }

    @Test
    void hintsPlaceAPostingWhoseStringSaysNothing() {
        var remote = LocationNormalizer.normalize("Remote", null, CountryHints.single("US"));
        assertEquals(List.of("US"), remote.countryCodes());
        assertEquals(WorkplaceType.REMOTE, remote.workplaceType());

        var blank = LocationNormalizer.normalize(null, null, CountryHints.single("IN"));
        assertEquals(List.of("IN"), blank.countryCodes());
    }

    @Test
    void theFilterFollowsTheHints() {
        assertEquals(IndiaLocationFilter.Verdict.NON_INDIA, IndiaLocationFilter.classify(
                LocationNormalizer.normalize("Hyderabad", null, CountryHints.single("PK")), "Hyderabad"));
        assertEquals(IndiaLocationFilter.Verdict.INDIA, IndiaLocationFilter.classify(
                LocationNormalizer.normalize("Remote", null, CountryHints.single("in")), "Remote"));
        // A partial foreign hint never erases a named Indian city.
        assertEquals(IndiaLocationFilter.Verdict.INDIA, IndiaLocationFilter.classify(
                LocationNormalizer.normalize("Pune", null, CountryHints.single("US").partial()), "Pune"));
    }
}
