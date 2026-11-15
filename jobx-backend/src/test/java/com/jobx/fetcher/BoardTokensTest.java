package com.jobx.fetcher;

import com.jobx.fetcher.BoardTokens.AvatureToken;
import com.jobx.fetcher.BoardTokens.WorkdayToken;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Host-built tokens are user input that ends up in a hostname. Every hostile
 * shape here would otherwise point a fetcher at a host of the attacker's choosing.
 */
class BoardTokensTest {

    @Nested
    @DisplayName("path segments")
    class PathSegments {

        @ParameterizedTest
        @ValueSource(strings = {"rippling", "Sprinto", "egnyte", "acme-inc", "acme_co", "acme.inc", "a"})
        void acceptsOneSafeSegmentUnchanged(String token) {
            // Unchanged on purpose: Rippling slugs are case-sensitive.
            assertEquals(token, BoardTokens.requirePathSegment(token));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"..", ".", "../admin", "a/b", "a?b=1", "x#y", "a%2Fb", "x@y",
                "-acme", ".hidden", "a b"})
        void rejectsAnythingThatCouldChangeThePath(String token) {
            assertThrows(AtsFetchException.class, () -> BoardTokens.requirePathSegment(token));
        }
    }

    @Nested
    @DisplayName("subdomain labels")
    class SubdomainLabels {

        @ParameterizedTest
        @ValueSource(strings = {"acme", "a", "careers-acme", "acme2", "0x1"})
        void acceptsASingleDnsLabel(String token) {
            assertEquals(token, BoardTokens.requireSubdomainLabel(token));
        }

        @Test
        void lowerCasesBecauseHostnamesAreCaseInsensitive() {
            assertEquals("acme", BoardTokens.requireSubdomainLabel("ACME"));
        }

        @Test
        void acceptsTheLongestLegalLabel() {
            String max = "a".repeat(63);
            assertEquals(max, BoardTokens.requireSubdomainLabel(max));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {
                "evil.com#", "a/../b", "x@y", "a.b", "-acme", "acme-", " acme", "acme ",
                "%2e", "acme:8080", "acme?x=1", "acme\\evil", "acme_corp", "127.0.0.1"})
        void rejectsAnythingThatCouldChangeTheHost(String token) {
            assertThrows(AtsFetchException.class, () -> BoardTokens.requireSubdomainLabel(token));
        }

        @Test
        void rejectsAnOverlongLabel() {
            assertThrows(AtsFetchException.class,
                    () -> BoardTokens.requireSubdomainLabel("a".repeat(64)));
        }
    }

    @Nested
    @DisplayName("Amazon country codes")
    class AmazonCountries {

        @ParameterizedTest
        @ValueSource(strings = {"IND", "ind", "Ind"})
        void acceptsThreeLettersUpperCased(String token) {
            assertEquals("IND", BoardTokens.requireIso3Country(token));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"IN", "INDI", "IN1", "IND&x=1", "IND#", "../", " IND", "I-D", "IND\n"})
        void rejectsAnythingElse(String token) {
            assertThrows(AtsFetchException.class, () -> BoardTokens.requireIso3Country(token));
        }
    }

    @Nested
    @DisplayName("Capgemini site codes")
    class CapgeminiSites {

        @ParameterizedTest
        @ValueSource(strings = {"in-en", "IN-EN", "fr-fr"})
        void acceptsXxDashXxLowerCased(String token) {
            assertEquals(token.toLowerCase(), BoardTokens.requireCapgeminiSite(token));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"in", "in_en", "in-en-x", "in-en&size=9999", "in/en", "../", "i1-en", " in-en"})
        void rejectsAnythingElse(String token) {
            assertThrows(AtsFetchException.class, () -> BoardTokens.requireCapgeminiSite(token));
        }
    }

    @Nested
    @DisplayName("Workday tenant/wdN/site tokens")
    class Workday {

        @Test
        void roundTripsARealToken() {
            WorkdayToken token = WorkdayToken.parse("salesforce/wd12/External_Career_Site");
            assertEquals("salesforce", token.tenant());
            assertEquals("wd12", token.shard());
            assertEquals("External_Career_Site", token.site());
            assertEquals("salesforce.wd12.myworkdayjobs.com", token.host());
            assertEquals("salesforce/wd12/External_Career_Site", token.token());
        }

        /** Host parts are case-insensitive; the site name is not. */
        @Test
        void normalisesTheHostPartsOnly() {
            WorkdayToken token = WorkdayToken.parse("SalesForce/WD12/External_Career_Site");
            assertEquals("salesforce/wd12/External_Career_Site", token.token());
        }

        @ParameterizedTest
        @ValueSource(strings = {"acme/wd/Site", "acme/xx5/Site", "acme/wd1234/Site", "acme/5/Site"})
        void rejectsABadShard(String token) {
            assertThrows(AtsFetchException.class, () -> WorkdayToken.parse(token));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"acme/wd5", "acme/wd5/Site/extra", "acme", "acme//Site", "/wd5/Site"})
        void rejectsTheWrongNumberOfParts(String token) {
            assertThrows(AtsFetchException.class, () -> WorkdayToken.parse(token));
        }

        @ParameterizedTest
        @ValueSource(strings = {"acme/wd5/Si.te", "acme/wd5/Site?x", "acme/wd5/Site#", "acme/wd5/Site name"})
        void rejectsABadSite(String token) {
            assertThrows(AtsFetchException.class, () -> WorkdayToken.parse(token));
        }

        @ParameterizedTest
        @ValueSource(strings = {"evil.com#/wd5/Site", "a.b/wd5/Site", "x@y/wd5/Site"})
        void rejectsAHostileTenant(String token) {
            assertThrows(AtsFetchException.class, () -> WorkdayToken.parse(token));
        }
    }

    @Nested
    @DisplayName("Avature host/portal tokens")
    class Avature {

        @Test
        void roundTripsARealTokenLowerCased() {
            AvatureToken token = AvatureToken.parse("UsiJobs.Deloitte.com/careersUSI");
            assertEquals("usijobs.deloitte.com", token.host());
            assertEquals("careersusi", token.portal());
            assertEquals("usijobs.deloitte.com/careersusi", token.token());
        }

        @Test
        void acceptsAnAvatureNetHost() {
            assertEquals("deloitteus.avature.net/careers",
                    AvatureToken.parse("deloitteus.avature.net/careers").token());
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"usijobs.deloitte.com", "usijobs.deloitte.com/", "/careers",
                "usijobs.deloitte.com/en_US/careers", "usijobs.deloitte.com/careers/x"})
        void rejectsTheWrongShape(String token) {
            assertThrows(AtsFetchException.class, () -> AvatureToken.parse(token));
        }

        @ParameterizedTest
        @ValueSource(strings = {
                "localhost/careers",            // no dot: not a public hostname
                "127.0.0.1/careers",            // IP literal
                "169.254.169.254/careers",      // metadata endpoint
                "[::1]/careers",                // IPv6 literal
                "evil.com#/careers",
                "evil.com:8080/careers",
                "user@evil.com/careers",
                "evil.com%2f/careers",
                "-evil.com/careers",
                "evil..com/careers",
                "evil.com./careers"})
        void rejectsAHostileHost(String token) {
            assertThrows(AtsFetchException.class, () -> AvatureToken.parse(token));
        }

        @ParameterizedTest
        @ValueSource(strings = {"acme.com/..", "acme.com/_cms", "acme.com/7", "acme.com/car eers",
                "acme.com/careers?x", "acme.com/careers#"})
        void rejectsABadPortal(String token) {
            assertThrows(AtsFetchException.class, () -> AvatureToken.parse(token));
        }

        @Test
        void rejectsAnOverlongHost() {
            String host = ("a".repeat(60) + ".").repeat(5) + "com";
            assertThrows(AtsFetchException.class, () -> AvatureToken.parse(host + "/careers"));
        }
    }

    @Nested
    @DisplayName("SuccessFactors hostnames")
    class SuccessFactorsHosts {

        @Test
        void acceptsAndLowerCasesAHostname() {
            assertEquals("careers-inc.nttdata.com", BoardTokens.requireHostname("Careers-Inc.NTTData.com"));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"localhost", "127.0.0.1", "[::1]", "evil.com#x", "evil.com:8080",
                "user@evil.com", "evil.com/path", "evil.com%2f", "-evil.com", "evil..com", "evil.com."})
        void rejectsAHostileHost(String token) {
            assertThrows(AtsFetchException.class, () -> BoardTokens.requireHostname(token));
        }
    }

    @Nested
    @DisplayName("Cognizant countries")
    class CognizantCountries {

        @Test
        void knowsIndia() {
            BoardTokens.CognizantCountry india = BoardTokens.requireCognizantCountry("in");
            assertEquals("IN", india.code());
            assertEquals("india-en", india.site());
            assertEquals("India", india.name());
            assertEquals(Optional.of(india), BoardTokens.cognizantCountryForSite("india-en"));
            assertTrue(BoardTokens.cognizantCountryForSite("us-en").isEmpty());
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"US", "IND", "india-en", "IN&x=1", "I N"})
        void rejectsAnythingElse(String token) {
            assertThrows(AtsFetchException.class, () -> BoardTokens.requireCognizantCountry(token));
        }
    }
}
