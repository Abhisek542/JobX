package com.jobx.security;

import com.jobx.entity.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;

/** Security audit #8: a logout refuses every token issued before it. */
class JwtRevocationTest {

    private static final Instant LOGOUT = Instant.parse("2026-11-15T10:00:00Z");

    private static Claims issuedAt(Instant iat) {
        return Jwts.claims().issuedAt(iat == null ? null : Date.from(iat)).build();
    }

    private static User user(Instant validAfter) {
        User user = new User();
        user.setTokensValidAfter(validAfter);
        return user;
    }

    @Test
    void nothingRevokedWithoutALogout() {
        assertThat(JwtAuthenticationFilter.isRevoked(user(null), issuedAt(LOGOUT.minusSeconds(3600)))).isFalse();
    }

    @Test
    void tokenIssuedBeforeLogoutIsRevoked() {
        assertThat(JwtAuthenticationFilter.isRevoked(user(LOGOUT), issuedAt(LOGOUT.minusSeconds(1)))).isTrue();
    }

    @Test
    void loginInTheSameSecondAsLogoutStillWorks() {
        assertThat(JwtAuthenticationFilter.isRevoked(user(LOGOUT), issuedAt(LOGOUT))).isFalse();
        assertThat(JwtAuthenticationFilter.isRevoked(user(LOGOUT), issuedAt(LOGOUT.plusSeconds(5)))).isFalse();
    }

    @Test
    void tokenWithoutIatIsRevokedOnceAnyLogoutHappened() {
        assertThat(JwtAuthenticationFilter.isRevoked(user(LOGOUT), issuedAt(null))).isTrue();
    }
}
