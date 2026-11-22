package com.jobx.scorer;

import com.jobx.entity.FilterProfile;
import com.jobx.entity.Job;
import com.jobx.enums.WorkplaceType;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for scoring v2 (job-matching audit, 2026-11-21). The rules are the
 * ones approved that day and documented on MatchScorer. Every expected
 * number below is worked out in a comment, so a rule change shows up here
 * as arithmetic, not as a mystery.
 *
 * Kept from v1 because both failed SILENTLY in production (empty feed, no
 * exception, no log):
 *  - substring bleed: "Java" matching inside "JavaScript", excludeWord "lead"
 *    matching inside "leading" boilerplate (fixed 2026-07-18)
 *  - symbol-edged keywords: "C++"/"C#"/".NET" never matching anything
 */
class MatchScorerTest {

    private final MatchScorer scorer = new MatchScorer();

    // ---------- helpers ----------

    private static FilterProfile profile(List<String> keywords, List<String> excludeWords,
                                         Integer expMin, Integer expMax) {
        FilterProfile profile = new FilterProfile();
        profile.setKeywords(keywords);
        profile.setExcludeWords(excludeWords);
        profile.setExpMin(expMin);
        profile.setExpMax(expMax);
        return profile;
    }

    private static FilterProfile profile(List<String> keywords) {
        return profile(keywords, List.of(), null, null);
    }

    private static Job job(String title, String description) {
        return job(title, description, null, null);
    }

    private static Job job(String title, String description, Integer expMin, Integer expMax) {
        Job job = new Job();
        job.setTitle(title);
        job.setDescription(description);
        job.setExpMin(expMin);
        job.setExpMax(expMax);
        return job;
    }

    private static Job located(String title, String location) {
        Job job = job(title, "backend");
        job.setLocation(location);
        job.applyNormalizedLocation();
        return job;
    }

    // ---------- keyword scoring: strength, not coverage ----------

    @Test
    void titleMatchScoresTheTitleBase() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java")),
                job("Java Developer", "Spring Boot backend work"));

        // title base 60 + no experience preference 30
        assertFalse(result.excluded());
        assertEquals(90, result.score());
        assertEquals(List.of("java"), result.matchedKeywords());
    }

    @Test
    void descriptionOnlyMatchScoresTheDescriptionBase() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java")),
                job("Backend Developer", "We use Java and Postgres"));

        // description base 40 + 30
        assertEquals(70, result.score());
    }

    @Test
    void extraHitsAddABoundedBonus() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java", "kotlin")),
                job("Java Developer", "Kotlin is used on the mobile side too"));

        // title 60; the extra description hit's weight 1 adds 5 → 65, + 30
        assertEquals(95, result.score());
        assertEquals(List.of("java", "kotlin"), result.matchedKeywords());
    }

    @Test
    void everyKeywordInTitleCapsAt100() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java", "spring")),
                job("Java Spring Developer", "platform team"));

        // 60 + min(10, 5 * 2) = 70, + 30
        assertEquals(100, result.score());
    }

    @Test
    void bonusNeverPassesTheKeywordCap() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java", "spring", "kafka", "redis")),
                job("Java Spring Kafka Redis Engineer", "platform team"));

        assertEquals(100, result.score());
        assertEquals(70, result.explanation().keywordPoints());
    }

    @Test
    void keywordMatchingIsOrNotAnd() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java", "rust", "erlang")),
                job("Java Developer", "backend systems"));

        // one of three is enough, and the two misses cost nothing (v2)
        assertFalse(result.excluded());
        assertEquals(90, result.score());
        assertEquals(List.of("java"), result.matchedKeywords());
    }

    @Test
    void addingAKeywordAJobLacksNeverLowersItsScore() {
        // Audit P2. v1: "java" 100 → "java, kubernetes" 65 for the same job.
        Job javaRole = job("Java Developer", "backend");
        int before = scorer.score(profile(List.of("java")), javaRole).score();
        int after = scorer.score(profile(List.of("java", "kubernetes")), javaRole).score();
        assertEquals(before, after);
    }

    @Test
    void noKeywordMatchIsExcluded() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("rust")),
                job("Java Developer", "Spring Boot"));

        assertTrue(result.excluded());
        assertEquals(0, result.score());
        assertTrue(result.reason().contains("none of your keywords"));
    }

    @Test
    void matchingIsCaseInsensitive() {
        assertEquals(90, scorer.score(profile(List.of("Java")), job("JAVA Developer", "backend")).score());
    }

    @Test
    void multiWordPhraseMatchesAsAWholePhrase() {
        assertEquals(90, scorer.score(
                profile(List.of("backend engineer")),
                job("Backend Engineer, Platform", "distributed systems")).score());
    }

    @Test
    void multiWordPhraseDoesNotBleedIntoLongerWords() {
        assertTrue(scorer.score(
                profile(List.of("backend engineer")),
                job("Backend Engineering Manager", "leading the platform group")).excluded());
    }

    // ---------- substring-bleed regressions (fixed 2026-07-18) ----------

    @Test
    void keywordDoesNotMatchInsideLongerWord() {
        // "Java" must not match "JavaScript" — the original substring bug
        assertTrue(scorer.score(
                profile(List.of("java")),
                job("JavaScript Developer", "We write javascript all day")).excluded());
    }

    @Test
    void shortKeywordDoesNotMatchInsideLongerWord() {
        assertTrue(scorer.score(
                profile(List.of("go")),
                job("Backend Developer", "we use golang here")).excluded());
    }

    @Test
    void shortKeywordStillMatchesAsAWholeWord() {
        assertFalse(scorer.score(
                profile(List.of("go")),
                job("Backend Developer", "we use Go and Rust")).excluded());
    }

    @Test
    void excludeWordDoesNotMatchInsideBoilerplate() {
        // The exact failure that silently zeroed the matches table: every
        // Razorpay/PhonePe JD shares "About us" text containing "leading" and
        // "interns", which substring-matched the exclude words "lead"/"intern".
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java"), List.of("lead", "intern"), null, null),
                job("Java Developer",
                        "one of india's leading full-stack platforms, where interns question CXOs"));

        assertFalse(result.excluded());
        assertEquals(90, result.score());
        assertEquals(List.of(), result.explanation().exclusions());
    }

    // ---------- symbol-edged keywords ----------

    @Test
    void plusSuffixedKeywordMatches() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("C++")),
                job("Senior C++ Engineer", "low-latency systems work"));

        assertFalse(result.excluded());
        assertEquals(90, result.score());
        assertEquals(List.of("C++"), result.matchedKeywords());
    }

    @Test
    void hashSuffixedKeywordMatches() {
        assertEquals(70, scorer.score(
                profile(List.of("C#")),
                job("Backend Developer", "strong C# skills required")).score());
    }

    @Test
    void dotPrefixedKeywordMatches() {
        assertEquals(70, scorer.score(
                profile(List.of(".NET")),
                job("Backend Developer", "experience with .NET Core")).score());
    }

    @Test
    void symbolEdgeMatchesWhenAdjacentToOtherWordCharacters() {
        // A symbol edge is its own boundary: "C++" is genuinely present in
        // "C/C++", and ".NET" in "ASP.NET" — both are what the user meant.
        assertFalse(scorer.score(
                profile(List.of("C++")),
                job("Systems Engineer", "strong C/C++ background")).excluded());
        assertFalse(scorer.score(
                profile(List.of(".NET")),
                job("Backend Developer", "ASP.NET MVC experience")).excluded());
    }

    @Test
    void symbolEdgedExcludeWordStillExcludesFromTheTitle() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("backend"), List.of("C++"), null, null),
                job("Backend C++ Engineer", "systems work"));

        assertTrue(result.excluded());
        assertTrue(result.reason().contains("C++"));
    }

    // ---------- exclude words: field-aware (v2) ----------

    @Test
    void excludeWordInTitleDropsJob() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java"), List.of("intern"), null, null),
                job("Java Intern", "summer programme"));

        assertTrue(result.excluded());
        assertEquals(0, result.score());
        assertTrue(result.reason().contains("title contains \"intern\""));
        assertEquals(List.of(), result.matchedKeywords());
    }

    @Test
    void excludeWordInEmploymentTypeDropsJob() {
        Job contract = job("Java Developer", "backend");
        contract.setEmploymentType("Contract");

        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java"), List.of("contract"), null, null), contract);

        assertTrue(result.excluded());
        assertTrue(result.reason().contains("employment type"));
    }

    @Test
    void excludeWordOnlyInTheDescriptionCostsPointsButKeepsTheJob() {
        // Audit P2: "work with senior engineers" must not veto a role.
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java"), List.of("senior"), null, null),
                job("Java Developer", "You will pair with senior engineers"));

        // 60 + 30 - 20
        assertFalse(result.excluded());
        assertEquals(70, result.score());
        MatchScorer.ExcludeHit hit = result.explanation().exclusions().get(0);
        assertEquals("senior", hit.word());
        assertEquals("description", hit.field());
        assertFalse(hit.hard());
        assertEquals(20, result.explanation().exclusionPenalty());
    }

    @Test
    void eachDescriptionOnlyExcludeWordCostsItsOwnPenaltyFlooredAtZero() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java"), List.of("php", "perl", "cobol", "fortran", "pascal"), null, null),
                job("Backend Developer", "java php perl cobol fortran pascal"));

        // 40 + 30 - 5 * 20 → floored at 0, still not excluded
        assertFalse(result.excluded());
        assertEquals(0, result.score());
    }

    // ---------- experience: SOFT, unknown is half credit (v2) ----------

    @Test
    void overlappingExperienceRangeScoresFull() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java"), List.of(), 3, 8),
                job("Java Developer", "backend", 2, 5));

        assertEquals(90, result.score());
        assertEquals("fit", result.explanation().experience().state());
    }

    @Test
    void experienceBelowUserRangeAppliesSoftPenalty() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java"), List.of(), 6, 9),
                job("Java Developer", "backend", 2, 4));

        // gap 2 → 30 - 20 = 10, + 60
        assertEquals(70, result.score());
        assertFalse(result.excluded());
        assertEquals(2, result.explanation().experience().gapYears());
    }

    @Test
    void experienceAboveUserRangeAppliesSoftPenalty() {
        assertEquals(70, scorer.score(
                profile(List.of("java"), List.of(), 1, 3),
                job("Java Developer", "backend", 5, 7)).score());
    }

    @Test
    void farExperienceMismatchScoresZeroExperienceButNeverExcludes() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java"), List.of(), 1, 2),
                job("Java Developer", "backend", 15, 20));

        assertFalse(result.excluded());
        assertEquals(60, result.score());
    }

    @Test
    void unknownJobExperienceGetsHalfCreditNotAFit() {
        // Audit P1: missing data used to score exactly like a confirmed fit.
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java"), List.of(), 3, 5),
                job("Java Developer", "backend", null, null));

        // 60 + 15
        assertEquals(75, result.score());
        assertEquals("unknown", result.explanation().experience().state());
        assertTrue(result.reason().contains("experience unknown"));
    }

    @Test
    void noExperiencePreferenceScoresFullWhateverTheJobSays() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java"), List.of(), null, null),
                job("Java Developer", "backend", 10, 12));

        assertEquals(90, result.score());
        assertEquals("no_preference", result.explanation().experience().state());
    }

    @Test
    void aJobRangeWrittenMaxFirstIsReadAsSwapped() {
        // Audit §7 "Safety": expMin > expMax must not produce a fake gap.
        assertEquals(90, scorer.score(
                profile(List.of("java"), List.of(), 3, 4),
                job("Java Developer", "backend", 5, 2)).score());
    }

    // ---------- experience: open-ended ranges (a null bound is open) ----------

    @Test
    void openEndedJobFarAboveUserRangeAppliesPenalty() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java"), List.of(), 0, 1),
                job("Java Developer", "backend", 10, null));

        assertEquals(60, result.score());
        assertFalse(result.excluded());
        assertTrue(result.reason().contains("experience 9yr outside your range"));
    }

    @Test
    void openEndedJobJustAboveUserRangeAppliesPenalty() {
        assertEquals(80, scorer.score(
                profile(List.of("java"), List.of(), 2, 4),
                job("Java Developer", "backend", 5, null)).score());
    }

    @Test
    void openEndedJobOverlappingUserRangeScoresFull() {
        assertEquals(90, scorer.score(
                profile(List.of("java"), List.of(), 2, 6),
                job("Java Developer", "backend", 3, null)).score());
    }

    @Test
    void minOnlyProfileAppliesPenaltyToJobBelowIt() {
        assertEquals(70, scorer.score(
                profile(List.of("java"), List.of(), 6, null),
                job("Java Developer", "backend", 2, 4)).score());
    }

    @Test
    void maxOnlyProfileAppliesPenaltyToJobAboveIt() {
        assertEquals(70, scorer.score(
                profile(List.of("java"), List.of(), null, 3),
                job("Java Developer", "backend", 5, 7)).score());
    }

    @Test
    void openEndedJobAgainstMaxOnlyProfileAppliesPenalty() {
        assertEquals(70, scorer.score(
                profile(List.of("java"), List.of(), null, 3),
                job("Java Developer", "backend", 5, null)).score());
    }

    @Test
    void bothOpenAboveAlwaysOverlap() {
        assertEquals(90, scorer.score(
                profile(List.of("java"), List.of(), 3, null),
                job("Java Developer", "backend", 5, null)).score());
    }

    // ---------- aliases (audit P2, lexical only) ----------

    @Nested
    class Aliases {

        @Test
        void aKeywordMatchesItsCuratedSpellings() {
            MatchScorer.ScoredJob result = scorer.score(
                    profile(List.of("kubernetes")), job("Platform Engineer", "Run our K8s clusters"));

            assertFalse(result.excluded());
            MatchScorer.KeywordHit hit = result.explanation().keywordHits().get(0);
            // Reported under the user's own keyword, with the spelling that hit.
            assertEquals("kubernetes", hit.keyword());
            assertEquals("k8s", hit.matchedAs());
            assertEquals(List.of("kubernetes"), result.matchedKeywords());
        }

        @Test
        void aliasesWorkInBothDirections() {
            assertFalse(scorer.score(profile(List.of("postgres")), job("DBA", "PostgreSQL tuning")).excluded());
            assertFalse(scorer.score(profile(List.of("postgresql")), job("DBA", "Postgres tuning")).excluded());
        }

        @Test
        void indianCityRenamesAreAliases() {
            assertFalse(scorer.score(profile(List.of("bangalore")), job("Engineer", "Based in Bengaluru")).excluded());
            assertFalse(scorer.score(profile(List.of("gurugram")), job("Engineer", "Gurgaon office")).excluded());
        }

        @Test
        void aliasesStillRespectWordBoundaries() {
            // "js" must not hit inside "jsx" or "json".
            assertTrue(scorer.score(profile(List.of("javascript")), job("Engineer", "jsx and json")).excluded());
        }
    }

    // ---------- Unicode and locale (audit P3) ----------

    @Nested
    class UnicodeAndLocale {

        @Test
        void nonAsciiKeywordDoesNotMatchInsideALongerWord() {
            // v1's ASCII-only boundary let "café" match inside "cafés".
            assertTrue(scorer.score(profile(List.of("café")), job("Engineer", "nos cafés")).excluded());
            assertFalse(scorer.score(profile(List.of("café")), job("Engineer", "le café")).excluded());
        }

        @Test
        void devanagariKeywordsUseRealWordBoundaries() {
            assertFalse(scorer.score(profile(List.of("डेटा")), job("डेटा इंजीनियर", "")).excluded());
            assertTrue(scorer.score(profile(List.of("डेटा")), job("डेटाबेस", "")).excluded());
        }

        @Test
        void scoringIgnoresTheJvmDefaultLocale() {
            // Under a Turkish default locale "LINUX".toLowerCase() is "lınux"
            // (dotless ı), which would never match "linux".
            Locale previous = Locale.getDefault();
            try {
                Locale.setDefault(Locale.forLanguageTag("tr-TR"));
                assertFalse(scorer.score(profile(List.of("linux")), job("LINUX Engineer", "")).excluded());
                assertFalse(scorer.score(profile(List.of("LINUX")), job("Linux Engineer", "")).excluded());
            } finally {
                Locale.setDefault(previous);
            }
        }
    }

    // ---------- location (audit P0) ----------

    @Nested
    class Location {

        private FilterProfile india() {
            FilterProfile p = profile(List.of("java"));
            p.setCountries(List.of("IN"));
            return p;
        }

        @Test
        void aRoleOutsideTheChosenCountriesIsExcluded() {
            MatchScorer.ScoredJob ny = scorer.score(india(), located("Senior Java Engineer", "New York, NY, United States"));
            MatchScorer.ScoredJob london = scorer.score(india(), located("Senior Java Engineer", "London, United Kingdom"));

            assertTrue(ny.excluded());
            assertTrue(ny.reason().contains("United States"));
            assertTrue(london.excluded());
        }

        @Test
        void aRoleInsideTheChosenCountriesPasses() {
            MatchScorer.ScoredJob result = scorer.score(india(), located("Senior Java Engineer", "Bengaluru, Karnataka, India"));

            assertFalse(result.excluded());
            assertEquals("matched", result.explanation().location().state());
        }

        @Test
        void aMultiLocationRolePassesIfAnyLocationFits() {
            assertFalse(scorer.score(india(), located("Java Engineer", "London; Pune")).excluded());
        }

        @Test
        void anUnknownLocationPassesButIsLabelledNeverAssumedIndia() {
            MatchScorer.ScoredJob result = scorer.score(india(), located("Java Engineer", null));

            assertFalse(result.excluded());
            assertEquals("unknown", result.explanation().location().state());
            assertTrue(result.reason().contains("location unknown"));
            assertEquals(List.of(), result.explanation().location().countryCodes());
        }

        @Test
        void noPreferenceMeansEveryLocationIsEquivalent() {
            // Exactly v1's behaviour, kept for profiles that never opt in.
            FilterProfile any = profile(List.of("java"));
            int blr = scorer.score(any, located("Senior Java Engineer", "Bengaluru, India")).score();
            int nyc = scorer.score(any, located("Senior Java Engineer", "New York, United States")).score();
            assertEquals(blr, nyc);
            assertEquals("no_preference",
                    scorer.score(any, located("Senior Java Engineer", "London")).explanation().location().state());
        }

        @Test
        void workModesFilterKnownWorkplaceTypes() {
            FilterProfile remoteOnly = profile(List.of("java"));
            remoteOnly.setWorkModes(List.of("REMOTE"));

            assertFalse(scorer.score(remoteOnly, located("Java Engineer", "Remote (India)")).excluded());
            assertTrue(scorer.score(remoteOnly, located("Java Engineer", "Bengaluru")).excluded());
            assertTrue(scorer.score(remoteOnly, located("Java Engineer", "Hybrid - Pune")).excluded());
        }

        @Test
        void citiesMatchThroughAliasesAndSkipRemoteRoles() {
            FilterProfile blr = profile(List.of("java"));
            blr.setCities(List.of("bengaluru"));

            assertFalse(scorer.score(blr, located("Java Engineer", "Bangalore")).excluded());
            assertTrue(scorer.score(blr, located("Java Engineer", "Hyderabad")).excluded());
            // A remote role has no office city to compare against.
            assertFalse(scorer.score(blr, located("Java Engineer", "Remote (India)")).excluded());
        }

        @Test
        void aPreV16RowIsNormalizedOnTheFly() {
            Job legacy = job("Java Engineer", "backend");
            legacy.setLocation("Seattle, WA, United States"); // no applyNormalizedLocation: workplaceType null

            assertTrue(scorer.score(india(), legacy).excluded());
        }

        @Test
        void anAtsWorkModeHintBeatsTheDisplayString() {
            Job job = job("Java Engineer", "backend");
            job.setLocation("Bengaluru");
            job.setWorkplaceType(WorkplaceType.REMOTE);
            job.applyNormalizedLocation();

            assertEquals(WorkplaceType.REMOTE, job.getWorkplaceType());
            assertEquals(List.of("IN"), job.getCountryCodes());
        }
    }

    // ---------- explanation ----------

    @Test
    void theExplanationRecordsWhereEachKeywordHit() {
        MatchScorer.ScoredJob result = scorer.score(
                profile(List.of("java", "kafka")),
                job("Java Developer", "Kafka pipelines"));

        MatchScorer.Explanation e = result.explanation();
        assertEquals(MatchScorer.SCORING_VERSION, e.scoringVersion());
        assertEquals("title", e.keywordHits().get(0).field());
        assertEquals("description", e.keywordHits().get(1).field());
        String json = e.toJson();
        assertTrue(json.contains("\"scoringVersion\":" + MatchScorer.SCORING_VERSION));
        assertTrue(json.contains("\"state\":\"no_preference\""));
    }

    @Test
    void onlyTheFirstPartOfAHugeDescriptionIsScanned() {
        String huge = "x ".repeat(MatchScorer.MAX_SCANNED_DESCRIPTION) + " kafka";
        assertTrue(scorer.score(profile(List.of("kafka")), job("Engineer", huge)).excluded());
    }

    // ---------- null tolerance ----------

    @Test
    void nullTitleAndDescriptionAreExcludedNotCrashed() {
        MatchScorer.ScoredJob result = scorer.score(profile(List.of("java")), job(null, null));

        assertTrue(result.excluded());
        assertEquals(0, result.score());
    }

    @Test
    void nullKeywordAndExcludeListsAreExcludedNotCrashed() {
        assertTrue(scorer.score(profile(null, null, null, null), job("Java Developer", "backend")).excluded());
    }

    // ---------- rank ----------

    @Test
    void rankSortsDescendingAndDropsExcluded() {
        FilterProfile profile = profile(List.of("java"), List.of("intern"), null, null);

        List<MatchScorer.ScoredJob> ranked = scorer.rank(profile, List.of(
                job("Backend Developer", "We use Java here"),   // 70
                job("Java Intern", "summer programme"),          // excluded by "intern"
                job("Java Developer", "platform team"),          // 90
                job("Rust Developer", "systems")                 // excluded, no keyword
        ));

        assertEquals(2, ranked.size());
        assertEquals(90, ranked.get(0).score());
        assertEquals(70, ranked.get(1).score());
        assertEquals("Java Developer", ranked.get(0).job().getTitle());
    }

    @Test
    void rankBreaksTiesByNewestThenId() {
        // Audit §4: equal scores need a deterministic order.
        Job older = job("Java Developer", "a");
        older.setFirstSeenAt(Instant.parse("2026-11-01T00:00:00Z"));
        older.setId(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        Job newer = job("Java Developer", "b");
        newer.setFirstSeenAt(Instant.parse("2026-11-20T00:00:00Z"));
        newer.setId(UUID.fromString("00000000-0000-0000-0000-000000000009"));
        Job newerLowId = job("Java Developer", "c");
        newerLowId.setFirstSeenAt(Instant.parse("2026-11-20T00:00:00Z"));
        newerLowId.setId(UUID.fromString("00000000-0000-0000-0000-000000000002"));

        List<MatchScorer.ScoredJob> ranked = scorer.rank(profile(List.of("java")), List.of(older, newer, newerLowId));

        assertEquals(List.of(newerLowId, newer, older), ranked.stream().map(MatchScorer.ScoredJob::job).toList());
    }

    @Test
    void excludedResultsStillExplainTheirLocation() {
        FilterProfile p = profile(List.of("java"));
        p.setCountries(List.of("IN"));
        MatchScorer.ScoredJob result = scorer.score(p, located("Java Engineer", "Dubai"));
        assertNotNull(result.explanation());
        assertEquals("excluded", result.explanation().location().state());
    }
}
