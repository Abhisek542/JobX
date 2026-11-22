package com.jobx.tools;

import com.jobx.scorer.IndiaLocationFilter;
import com.jobx.scorer.IndiaLocationFilter.Verdict;
import com.jobx.scorer.LocationNormalizer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Dry run of the India-only filter over real location strings, to skim before
 * deploying a classifier change. Not shipped (test scope), writes nothing.
 *
 * Export one location per line, blank for none, then run it on the test
 * classpath:
 *
 *   docker exec jobx-pg psql -U jobx -d jobx -At \
 *     -c "copy (select coalesce(location,'') from jobs) to stdout" > locations.txt
 *   ./mvnw -q test-compile dependency:build-classpath -Dmdep.outputFile=cp.txt
 *   java -cp "target/classes;target/test-classes;$(cat cp.txt)" \
 *     com.jobx.tools.IndiaFilterDryRun locations.txt [topN]
 *
 * (Use ':' instead of ';' in the classpath outside Windows.) Against Supabase,
 * run the same COPY through psql with the prod connection string.
 */
public final class IndiaFilterDryRun {

    public static void main(String[] args) throws IOException {
        if (args.length < 1) {
            System.err.println("usage: IndiaFilterDryRun <locations.txt> [topN]");
            System.exit(2);
        }
        int top = args.length > 1 ? Integer.parseInt(args[1]) : 50;
        List<String> lines = Files.readAllLines(Path.of(args[0]), StandardCharsets.UTF_8);

        Map<Verdict, Integer> counts = new EnumMap<>(Verdict.class);
        Map<Verdict, Map<String, Integer>> strings = new EnumMap<>(Verdict.class);
        for (Verdict v : Verdict.values()) {
            counts.put(v, 0);
            strings.put(v, new HashMap<>());
        }
        for (String line : lines) {
            String location = line.isBlank() ? null : line.strip();
            Verdict verdict = IndiaLocationFilter.classify(LocationNormalizer.normalize(location), location);
            counts.merge(verdict, 1, Integer::sum);
            strings.get(verdict).merge(location == null ? "(blank)" : location, 1, Integer::sum);
        }

        System.out.printf("India filter v%d over %d postings%n", IndiaLocationFilter.CLASSIFIER_VERSION, lines.size());
        for (Verdict v : Verdict.values()) {
            System.out.printf("  %-10s %6d  (%.1f%%)%n", v, counts.get(v), 100.0 * counts.get(v) / Math.max(1, lines.size()));
        }
        for (Verdict v : List.of(Verdict.UNKNOWN, Verdict.NON_INDIA, Verdict.INDIA)) {
            System.out.printf("%nTop %d %s strings:%n", top, v);
            strings.get(v).entrySet().stream()
                    .sorted((a, b) -> b.getValue() - a.getValue())
                    .limit(top)
                    .forEach(e -> System.out.printf("  %5d  %s%n", e.getValue(), e.getKey()));
        }
    }
}
