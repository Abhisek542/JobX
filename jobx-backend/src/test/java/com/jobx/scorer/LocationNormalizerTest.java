package com.jobx.scorer;

import com.jobx.enums.WorkplaceType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Display strings copied from real fixtures (src/test/resources/fixtures),
 * plus the ambiguous cases the normalizer must refuse to guess.
 */
class LocationNormalizerTest {

    private static LocationNormalizer.Normalized n(String location) {
        return LocationNormalizer.normalize(location);
    }

    @Test
    void indianCityAloneIsAnIndianOfficeRole() {
        var r = n("Bengaluru");
        assertEquals(List.of("IN"), r.countryCodes());
        assertEquals(List.of("bengaluru"), r.cities());
        assertEquals(WorkplaceType.ONSITE, r.workplaceType());
    }

    @Test
    void oldCityNamesAreCanonicalized() {
        assertEquals(List.of("bengaluru"), n("Bangalore ").cities());
        assertEquals(List.of("gurugram"), n("Gurgaon, Haryana").cities());
    }

    @Test
    void leadingIsoCodeSegmentIsACountry() {
        var r = n("IN, KA, Bengaluru");
        assertEquals(List.of("IN"), r.countryCodes());
        assertEquals(List.of("bengaluru"), r.cities());
    }

    @Test
    void aUsStateAbbreviationIsNotACountry() {
        // "IN" is Indiana here, and "CA" is California, not Canada.
        assertEquals(List.of(), n("Indianapolis, IN").countryCodes());
        assertEquals(List.of("US"), n("San Francisco, CA").countryCodes());
    }

    @Test
    void remoteWithACountry() {
        var r = n("Remote (India)");
        assertEquals(List.of("IN"), r.countryCodes());
        assertEquals(WorkplaceType.REMOTE, r.workplaceType());
        assertEquals(List.of("US"), n("USA / Remote").countryCodes());
    }

    @Test
    void bareRemoteHasNoCountry() {
        var r = n("Remote");
        assertEquals(List.of(), r.countryCodes());
        assertEquals(WorkplaceType.REMOTE, r.workplaceType());
    }

    @Test
    void hybridBeatsTheCityDefault() {
        assertEquals(WorkplaceType.HYBRID, n("Hybrid - Pune").workplaceType());
    }

    @Test
    void multiLocationPostingsKeepEveryPlace() {
        var r = n("Mumbai (ex Bombay), Gandhinagar, Pune, Bangalore");
        assertEquals(List.of("IN"), r.countryCodes());
        assertEquals(4, r.cities().size());
    }

    @Test
    void naviMumbaiIsNotAlsoMumbai() {
        assertEquals(List.of("navi mumbai"), n("Navi Mumbai").cities());
    }

    @Test
    void foreignHubsResolveToTheirCountry() {
        assertEquals(List.of("NL"), n("Netherlands - Amsterdam").countryCodes());
        assertEquals(List.of("LT"), n("Vilnius").countryCodes());
        assertEquals(List.of("AE"), n("Dubai").countryCodes());
        assertEquals(List.of("GB"), n("London, United Kingdom").countryCodes());
    }

    @Test
    void unknownStaysUnknown() {
        var r = n("3 Locations");
        assertEquals(List.of(), r.countryCodes());
        assertEquals(WorkplaceType.UNKNOWN, r.workplaceType());
        assertEquals(LocationNormalizer.Normalized.UNKNOWN, n(null));
        assertEquals(LocationNormalizer.Normalized.UNKNOWN, n("  "));
    }

    @Test
    void anAtsHintWinsButUnknownIsNoHint() {
        assertEquals(WorkplaceType.REMOTE, LocationNormalizer.normalize("Bengaluru", WorkplaceType.REMOTE).workplaceType());
        assertEquals(WorkplaceType.ONSITE, LocationNormalizer.normalize("Bengaluru", WorkplaceType.UNKNOWN).workplaceType());
        assertEquals(WorkplaceType.HYBRID, LocationNormalizer.normalize(null, WorkplaceType.HYBRID).workplaceType());
    }

    @Test
    void profileCountryEntriesResolveToIsoCodes() {
        assertEquals("IN", LocationNormalizer.countryCode("India"));
        assertEquals("IN", LocationNormalizer.countryCode("in"));
        assertEquals("IN", LocationNormalizer.countryCode("IND"));
        assertEquals("US", LocationNormalizer.countryCode("United States"));
        assertEquals("DE", LocationNormalizer.countryCode("Germany"));
        assertNull(LocationNormalizer.countryCode("Atlantis"));
    }

    @Test
    void profileCityEntriesAreCanonical() {
        assertEquals("bengaluru", LocationNormalizer.canonicalCity(" Bangalore "));
        assertEquals("kochi", LocationNormalizer.canonicalCity("Cochin"));
        assertEquals("some town", LocationNormalizer.canonicalCity("Some   Town"));
    }
}
