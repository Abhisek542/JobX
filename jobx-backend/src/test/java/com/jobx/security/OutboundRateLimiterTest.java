package com.jobx.security;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class OutboundRateLimiterTest {

    private final AtomicLong now = new AtomicLong(1_000_000);

    @Test
    void perUserBudgetIsPerUser() {
        OutboundRateLimiter limiter = new OutboundRateLimiter(2, 100, 60, now::get);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();

        limiter.acquire(a);
        limiter.acquire(a);
        ResponseStatusException ex = catchThrowableOfType(() -> limiter.acquire(a), ResponseStatusException.class);
        assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(ex.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("60");

        limiter.acquire(b);   // another user is unaffected
    }

    @Test
    void globalBudgetCapsAllUsersTogether() {
        OutboundRateLimiter limiter = new OutboundRateLimiter(10, 3, 60, now::get);
        limiter.acquire(UUID.randomUUID());
        limiter.acquire(UUID.randomUUID());
        limiter.acquire(UUID.randomUUID());
        assertThatThrownBy(() -> limiter.acquire(UUID.randomUUID()))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void globalRefusalDoesNotSpendTheUsersBudget() {
        OutboundRateLimiter limiter = new OutboundRateLimiter(1, 1, 60, now::get);
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        limiter.acquire(a);
        assertThatThrownBy(() -> limiter.acquire(b)).isInstanceOf(ResponseStatusException.class);

        now.addAndGet(60_000);   // next window
        limiter.acquire(b);      // b's refused call cost it nothing
    }

    @Test
    void budgetResetsInTheNextWindow() {
        OutboundRateLimiter limiter = new OutboundRateLimiter(1, 100, 60, now::get);
        UUID a = UUID.randomUUID();
        limiter.acquire(a);
        assertThatThrownBy(() -> limiter.acquire(a)).isInstanceOf(ResponseStatusException.class);
        now.addAndGet(60_000);
        limiter.acquire(a);
    }
}
