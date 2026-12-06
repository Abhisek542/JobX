package com.jobx.scheduler;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * DOWN when the fetch scheduler has stalled (production-deployment.md D14).
 *
 * A stuck scheduler behind a live HTTP server is the silent failure mode:
 * every request still answers, but no board is polled again. Folding it into
 * /actuator/health makes the cron-job.org keep-alive pinger fail (it emails,
 * with the hourly GitHub Keep-alive check as a backup alert) and lets Render
 * restart the instance on a sustained DOWN.
 *
 * Stale means the last COMPLETED cycle is older than 2.5 × jobx.fetch.interval-ms
 * (75 min at the default 30). The scheduler uses a fixed delay, so a healthy gap
 * between completions is one interval plus one cycle's run time; the margin
 * allows a cycle up to 1.5 intervals long. Until the first cycle completes,
 * the same span after startup counts as a grace period.
 */
@Component
public class FetchSchedulerHealthIndicator implements HealthIndicator {

    private final FetchScheduler scheduler;
    private final Duration maxAge;
    private final Clock clock;
    private final Instant startedAt;

    @Autowired
    public FetchSchedulerHealthIndicator(FetchScheduler scheduler,
                                         @Value("${jobx.fetch.interval-ms:1800000}") long intervalMs) {
        this(scheduler, intervalMs, Clock.systemUTC());
    }

    FetchSchedulerHealthIndicator(FetchScheduler scheduler, long intervalMs, Clock clock) {
        this.scheduler = scheduler;
        this.maxAge = Duration.ofMillis(intervalMs * 5 / 2);
        this.clock = clock;
        this.startedAt = clock.instant();
    }

    @Override
    public Health health() {
        Instant now = clock.instant();
        Optional<Instant> last = scheduler.lastCompletedAt();

        if (last.isEmpty()) {
            boolean inGrace = now.isBefore(startedAt.plus(maxAge));
            return (inGrace ? Health.up() : Health.down())
                    .withDetail("lastCompletedAt", "never")
                    .withDetail("startedAt", startedAt.toString())
                    .build();
        }

        boolean fresh = !last.get().isBefore(now.minus(maxAge));
        return (fresh ? Health.up() : Health.down())
                .withDetail("lastCompletedAt", last.get().toString())
                .withDetail("maxAge", maxAge.toString())
                .build();
    }
}
