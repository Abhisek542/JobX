package com.jobx.security;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * Budget for the authenticated watchlist writes that can reach the network on
 * a user's behalf: adding a board (validateBoard / crawler sniff for a board
 * nobody watches yet), a manual "Check now", and accepting a move proposal.
 * Security audit 2026-11-14 #3 — RateLimitFilter only covers /auth and
 * /watchlist/resolve, and it runs before JWT parsing so it can only key by IP.
 *
 * Two fixed windows, both checked on every call:
 *  - per user, so one account can't turn Jobx into a request generator
 *    pointed at the ATS vendors;
 *  - global, so many accounts together still can't.
 *
 * A call refused by either window spends nothing from the other. In-memory and
 * single-instance on purpose, like RateLimitFilter.
 */
@Component
@Slf4j
public class OutboundRateLimiter {

    private record Window(long id, AtomicInteger count) {
    }

    private final int perUserMax;
    private final int globalMax;
    private final long windowSeconds;
    private final LongSupplier clock;

    private final Map<UUID, Window> perUser = new ConcurrentHashMap<>();
    private volatile Window global = new Window(-1, new AtomicInteger());

    @Autowired
    public OutboundRateLimiter(@Value("${jobx.outbound.rate-limit.per-user-max:30}") int perUserMax,
                               @Value("${jobx.outbound.rate-limit.global-max:300}") int globalMax,
                               @Value("${jobx.outbound.rate-limit.window-seconds:60}") long windowSeconds) {
        this(perUserMax, globalMax, windowSeconds, System::currentTimeMillis);
    }

    OutboundRateLimiter(int perUserMax, int globalMax, long windowSeconds, LongSupplier clock) {
        this.perUserMax = perUserMax;
        this.globalMax = globalMax;
        this.windowSeconds = windowSeconds;
        this.clock = clock;
    }

    /** No limits — the default for constructor-built controller tests. */
    public static OutboundRateLimiter unlimited() {
        return new OutboundRateLimiter(Integer.MAX_VALUE, Integer.MAX_VALUE, 60);
    }

    /** Spends one unit of this user's and the global budget, or throws 429. */
    public void acquire(UUID userId) {
        long windowId = clock.getAsLong() / 1000 / windowSeconds;

        Window mine = perUser.compute(userId, (k, existing) ->
                existing == null || existing.id() != windowId
                        ? new Window(windowId, new AtomicInteger())
                        : existing);
        if (mine.count().incrementAndGet() > perUserMax) {
            mine.count().decrementAndGet();
            log.warn("Outbound rate limit hit for user {}", userId);
            throw tooMany("too many requests, try again shortly");
        }

        Window all = currentGlobal(windowId);
        if (all.count().incrementAndGet() > globalMax) {
            all.count().decrementAndGet();
            mine.count().decrementAndGet();
            log.warn("Global outbound rate limit hit (user {})", userId);
            throw tooMany("Jobx is busy right now, try again shortly");
        }

        if (perUser.size() > 10_000) {
            perUser.values().removeIf(w -> w.id() != windowId);
        }
    }

    private Window currentGlobal(long windowId) {
        Window current = global;
        if (current.id() == windowId) {
            return current;
        }
        synchronized (this) {
            if (global.id() != windowId) {
                global = new Window(windowId, new AtomicInteger());
            }
            return global;
        }
    }

    private ResponseStatusException tooMany(String reason) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(windowSeconds));
        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, reason) {
            @Override
            public HttpHeaders getHeaders() {
                return headers;
            }
        };
    }
}
