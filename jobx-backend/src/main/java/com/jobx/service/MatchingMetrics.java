package com.jobx.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Matching-path metrics (audit P1/P4): jobs scanned, matches created,
 * updated and removed, rescore duration, and fetch refresh outcomes.
 *
 * Recorded into Micrometer when a registry exists (actuator is on the
 * classpath). Prod exposes only /actuator/health over HTTP, so these are read
 * in dev via /actuator/metrics, or by whatever registry is added later.
 * The same numbers are also logged at INFO by the callers. Unit tests
 * construct services with {@link #noop()}.
 */
@Component
public class MatchingMetrics {

    private final MeterRegistry registry;

    public MatchingMetrics(ObjectProvider<MeterRegistry> registry) {
        this.registry = registry.getIfAvailable();
    }

    private MatchingMetrics() {
        this.registry = null;
    }

    public static MatchingMetrics noop() {
        return new MatchingMetrics();
    }

    /** @param trigger new_jobs / refresh / backfill / profile_save */
    public void scanned(String trigger, int jobs) {
        if (registry != null && jobs > 0) {
            registry.counter("jobx.matching.jobs.scanned", "trigger", trigger).increment(jobs);
        }
    }

    /** @param action created / updated / removed */
    public void matches(String trigger, String action, int count) {
        if (registry != null && count > 0) {
            registry.counter("jobx.matching.matches", "trigger", trigger, "action", action).increment(count);
        }
    }

    /** @param mode sync / async */
    public void rescoreDuration(String mode, Duration duration) {
        if (registry != null) {
            Timer.builder("jobx.matching.rescore").tag("mode", mode).register(registry).record(duration);
        }
    }

    /** @param outcome new / refreshed / unchanged */
    public void fetched(String outcome, int count) {
        if (registry != null && count > 0) {
            registry.counter("jobx.fetch.postings", "outcome", outcome).increment(count);
        }
    }
}
