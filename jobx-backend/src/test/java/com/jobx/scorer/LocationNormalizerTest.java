package com.jobx.scorer;

import com.jobx.enums.WorkplaceType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        // "IN" is Indiana here (the city places it), and "CA" is California, not Canada.
        assertEquals(List.of("US"), n("Indianapolis, IN").countryCodes());
        assertEquals(List.of("US"), n("San Francisco, CA").countryCodes());
        // A trailing IN alone is never read as Indiana: it is India as often.
        assertEquals(List.of(), n("Carmel, IN").countryCodes());
    }

    @Test
    void trailingStateCodesNameTheirCountry() {
        assertEquals(List.of("US"), n("Austin, TX").countryCodes());
        assertEquals(List.of("CA"), n("Some Town, ON").countryCodes());
        // Codes shared with Indian state abbreviations are never trusted.
        assertEquals(List.of(), n("Some Town, TN").countryCodes());
        assertEquals(List.of(), n("Some Town, GA").countryCodes());
    }

    @Test
    void successFactorsThreePartShapeTrustsTheTrailingCountry() {
        assertEquals(List.of("IN"), n("HYD, TG, IN").countryCodes());
        assertEquals(List.of("IN"), n("Remote, KA, IN").countryCodes());
        assertEquals(List.of("RO"), n("Bucuresti, B, RO").countryCodes());
        assertEquals(List.of("ID"), n("Bekasi, JB, ID").countryCodes());
        // ...unless the code is an Indian state too: a town in Tamil Nadu, not Tunisia.
        assertEquals(List.of(), n("Some Town, Some District, TN").countryCodes());
    }

    @Test
    void iso3AndDashedCodes() {
        assertEquals(List.of("IN"), n("Bengaluru, KA, IND").countryCodes());
        assertEquals(List.of("US"), n("US-CA-Sunnyvale").countryCodes());
        assertEquals(List.of("IN"), n("IN-KA-Some Park").countryCodes());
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
    void everyCountryJavaKnowsIsRecognised() {
        assertEquals(List.of("UY"), n("Uruguay").countryCodes());
        assertEquals(List.of("KZ"), n("Almaty, Kazakhstan").countryCodes());
        assertEquals(List.of("KR"), n("Seoul, Korea (the Republic of)").countryCodes());
    }

    @Test
    void longerPlacesWinOverTheShorterNamesInsideThem() {
        assertEquals(List.of("US"), n("Albuquerque, New Mexico").countryCodes());
        assertEquals(List.of("MY"), n("Kota Kinabalu").countryCodes());
        assertEquals(List.of("IN"), n("Kota, Rajasthan").countryCodes());
    }

    @Test
    void techParksAndDistrictsMapToTheirCity() {
        assertEquals(List.of("bengaluru"), n("Whitefield").cities());
        assertEquals(List.of("pune"), n("Hinjewadi Phase 1").cities());
        assertEquals(List.of("hyderabad"), n("Gachibowli").cities());
    }

    @Test
    void foreignRegions() {
        assertTrue(LocationNormalizer.namesForeignRegion("Remote - EMEA"));
        assertTrue(LocationNormalizer.namesForeignRegion("Europe"));
        assertTrue(LocationNormalizer.namesForeignRegion("LATAM"));
        assertTrue(LocationNormalizer.namesForeignRegion("Southeast Asia"));
        assertFalse(LocationNormalizer.namesForeignRegion("APAC"));
        assertFalse(LocationNormalizer.namesForeignRegion("Asia Pacific"));
        assertFalse(LocationNormalizer.namesForeignRegion("Remote"));
        assertFalse(LocationNormalizer.namesForeignRegion("N/A"));
        assertFalse(LocationNormalizer.namesForeignRegion(null));
    }

    @Test
    void profileCityEntriesAreCanonical() {
        assertEquals("bengaluru", LocationNormalizer.canonicalCity(" Bangalore "));
        assertEquals("kochi", LocationNormalizer.canonicalCity("Cochin"));
        assertEquals("some town", LocationNormalizer.canonicalCity("Some   Town"));
    }
}
