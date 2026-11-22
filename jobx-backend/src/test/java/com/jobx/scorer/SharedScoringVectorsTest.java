package com.jobx.scorer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobx.entity.FilterProfile;
import com.jobx.entity.Job;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Runs shared/scoring-vectors.json (repo root) through MatchScorer.
 * landing-scorer.spec.ts runs the same file, so the landing page's
 * playground and the real feed can't silently disagree (audit §7).
 */
class SharedScoringVectorsTest {

    private static final Path VECTORS = Path.of("..", "shared", "scoring-vectors.json");

    @TestFactory
    Stream<DynamicTest> everySharedVectorScoresTheSame() throws Exception {
        JsonNode root = new ObjectMapper().readTree(Files.readString(VECTORS));
        assertEquals(MatchScorer.SCORING_VERSION, root.path("scoringVersion").asInt(),
                "shared/scoring-vectors.json is for a different scoring version");
        MatchScorer scorer = new MatchScorer();
        List<DynamicTest> tests = new ArrayList<>();
        for (JsonNode v : root.path("vectors")) {
            tests.add(DynamicTest.dynamicTest(v.path("name").asText(), () -> {
                MatchScorer.ScoredJob r = scorer.score(profile(v.path("profile")), job(v.path("job")));
                JsonNode expect = v.path("expect");
                assertEquals(expect.path("excluded").asBoolean(), r.excluded(), "excluded");
                assertEquals(expect.path("score").asInt(), r.score(), "score");
                assertEquals(strings(expect.path("matchedKeywords")), r.excluded() ? List.of() : r.matchedKeywords());
            }));
        }
        return tests.stream();
    }

    private static FilterProfile profile(JsonNode p) {
        FilterProfile profile = new FilterProfile();
        profile.setKeywords(strings(p.path("keywords")));
        profile.setExcludeWords(strings(p.path("excludeWords")));
        profile.setExpMin(intOrNull(p, "expMin"));
        profile.setExpMax(intOrNull(p, "expMax"));
        return profile;
    }

    private static Job job(JsonNode j) {
        Job job = new Job();
        job.setTitle(j.path("title").asText());
        job.setDescription(j.path("description").asText());
        job.setEmploymentType(j.hasNonNull("employmentType") ? j.get("employmentType").asText() : null);
        job.setExpMin(intOrNull(j, "expMin"));
        job.setExpMax(intOrNull(j, "expMax"));
        return job;
    }

    private static Integer intOrNull(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asInt() : null;
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }
}
