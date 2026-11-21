package com.jobx.scheduler;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Status;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Scheduler staleness in /actuator/health (production-deployment.md D14).
 * 30-minute interval → stale after 75 minutes.
 */
class FetchSchedulerHealthIndicatorTest {

    private static final long INTERVAL_MS = Duration.ofMinutes(30).toMillis();
    private static final Instant START = Instant.parse("2026-11-21T10:00:00Z");

    private FetchScheduler scheduler;
    private MutableClock clock;
    private FetchSchedulerHealthIndicator indicator;

    @BeforeEach
    void setUp() {
        scheduler = mock(FetchScheduler.class);
        clock = new MutableClock(START);
        indicator = new FetchSchedulerHealthIndicator(scheduler, INTERVAL_MS, clock);
        when(scheduler.lastCompletedAt()).thenReturn(Optional.empty());
    }

    @Test
    void upDuringStartupGraceBeforeAnyCycleCompletes() {
        clock.now = START.plus(Duration.ofMinutes(74));
        assertEquals(Status.UP, indicator.health().getStatus());
    }

    @Test
    void downWhenNoCycleCompletesWithinTheGrace() {
        clock.now = START.plus(Duration.ofMinutes(75));
        assertEquals(Status.DOWN, indicator.health().getStatus());
    }

    @Test
    void upWhenTheLastCycleIsRecent() {
        clock.now = START.plus(Duration.ofHours(5));
        when(scheduler.lastCompletedAt()).thenReturn(Optional.of(clock.now.minus(Duration.ofMinutes(40))));
        assertEquals(Status.UP, indicator.health().getStatus());
    }

    @Test
    void upExactlyAtTheThreshold() {
        clock.now = START.plus(Duration.ofHours(5));
        when(scheduler.lastCompletedAt()).thenReturn(Optional.of(clock.now.minus(Duration.ofMinutes(75))));
        assertEquals(Status.UP, indicator.health().getStatus());
    }

    @Test
    void downWhenTheLastCycleIsStale() {
        clock.now = START.plus(Duration.ofHours(5));
        when(scheduler.lastCompletedAt())
                .thenReturn(Optional.of(clock.now.minus(Duration.ofMinutes(75)).minusSeconds(1)));
        assertEquals(Status.DOWN, indicator.health().getStatus());
    }

    @Test
    void staleCycleIsDownEvenInsideTheGracePeriod() {
        // The grace only covers "no cycle yet"; a completed-but-old one is judged on its age.
        clock.now = START.plus(Duration.ofMinutes(10));
        when(scheduler.lastCompletedAt()).thenReturn(Optional.of(START.minus(Duration.ofHours(2))));
        assertEquals(Status.DOWN, indicator.health().getStatus());
    }

    private static final class MutableClock extends Clock {
        Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
