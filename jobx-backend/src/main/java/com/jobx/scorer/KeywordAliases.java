package com.jobx.scorer;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The curated synonym layer (audit P2 "keyword matching is lexical only").
 *
 * Deliberately small, explicit and versioned. Every group is a set of
 * spellings that mean the same thing to a job seeker. A keyword in a group
 * matches any spelling in it, and the explanation records which spelling hit
 * ("matchedAs"), so nothing is opaque. No stemming and no semantic matching.
 *
 * Rules for adding a group:
 *  - only true equivalents. "spring" vs "spring boot" is NOT a group: the
 *    lexical matcher already finds "spring" inside "spring boot".
 *  - no spelling that is a common English word or a common abbreviation of
 *    something else. That is why there is no "go" (golang) or "ts"
 *    (TypeScript; also Telangana in Indian addresses).
 *  - bump {@link #VERSION} and MatchScorer.SCORING_VERSION, and mirror the
 *    change in landing-scorer.ts. shared/scoring-vectors.json catches drift.
 */
public final class KeywordAliases {

    public static final int VERSION = 1;

    static final List<List<String>> GROUPS = List.of(
            // languages and frameworks
            List.of("javascript", "js"),
            List.of("postgresql", "postgres"),
            List.of("kubernetes", "k8s"),
            List.of("node.js", "nodejs", "node js"),
            List.of("react", "react.js", "reactjs"),
            List.of("vue", "vue.js", "vuejs"),
            List.of("next.js", "nextjs"),
            List.of(".net", "dotnet"),
            List.of("c#", "csharp"),
            List.of("golang", "go lang"),
            // roles and disciplines
            List.of("site reliability engineering", "site reliability engineer", "sre"),
            List.of("machine learning", "ml"),
            List.of("artificial intelligence", "ai"),
            List.of("quality assurance", "qa"),
            List.of("devops", "dev ops"),
            List.of("frontend", "front-end", "front end"),
            List.of("backend", "back-end", "back end"),
            List.of("full stack", "full-stack", "fullstack"),
            List.of("ci/cd", "cicd"),
            // cloud
            List.of("amazon web services", "aws"),
            List.of("google cloud platform", "google cloud", "gcp"),
            // Indian cities, old and new names
            List.of("bengaluru", "bangalore"),
            List.of("gurugram", "gurgaon"),
            List.of("mumbai", "bombay"),
            List.of("chennai", "madras"),
            List.of("kolkata", "calcutta"),
            List.of("thiruvananthapuram", "trivandrum"),
            List.of("kochi", "cochin"),
            List.of("pune", "poona"),
            List.of("mysuru", "mysore"),
            List.of("vadodara", "baroda")
    );

    private static final Map<String, List<String>> BY_SPELLING = new HashMap<>();

    static {
        for (List<String> group : GROUPS) {
            for (String spelling : group) {
                BY_SPELLING.put(spelling, group);
            }
        }
    }

    private KeywordAliases() {
    }

    /**
     * Every spelling a keyword should match: the keyword itself first, then
     * its group's other spellings. A keyword outside every group matches only
     * itself.
     */
    public static List<String> expand(String keyword) {
        String k = TextMatch.lower(keyword == null ? "" : keyword.trim());
        Set<String> out = new LinkedHashSet<>();
        out.add(k);
        List<String> group = BY_SPELLING.get(k);
        if (group != null) out.addAll(group);
        return List.copyOf(out);
    }
}
