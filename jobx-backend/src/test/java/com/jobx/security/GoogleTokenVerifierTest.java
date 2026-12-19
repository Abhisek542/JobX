package com.jobx.security;

import com.jobx.security.GoogleTokenVerifier.GoogleIdentity;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SignatureException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The claim checks of POST /auth/google (new-features-plan.md §1.2). Tokens are
 * built unsigned here; the signature check is a stub, because the real one is
 * Google's own GoogleIdTokenVerifier against Google's live keys.
 */
class GoogleTokenVerifierTest {

    private static final String CLIENT_ID = "123456789-abc.apps.googleusercontent.com";
    private static final Instant NOW = Instant.parse("2026-12-19T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final GoogleTokenVerifier verifier =
            new GoogleTokenVerifier(CLIENT_ID, token -> true, CLOCK);

    @Test
    void validTokenYieldsSubjectAndNormalizedEmail() {
        GoogleIdentity identity = verifier.verify(token(claims()));

        assertEquals("1100220033", identity.subject());
        assertEquals("abhi@example.com", identity.email());
    }

    @Test
    void bothGoogleIssuerSpellingsAreAccepted() {
        Map<String, Object> claims = claims();
        claims.put("iss", "accounts.google.com");
        assertEquals("1100220033", verifier.verify(token(claims)).subject());
    }

    @Test
    void wrongAudienceIsRejected() {
        Map<String, Object> claims = claims();
        claims.put("aud", "someone-else.apps.googleusercontent.com");
        assertUnauthorized(claims, GoogleTokenVerifier.INVALID);
    }

    @Test
    void wrongIssuerIsRejected() {
        Map<String, Object> claims = claims();
        claims.put("iss", "https://evil.example.com");
        assertUnauthorized(claims, GoogleTokenVerifier.INVALID);
    }

    @Test
    void expiredTokenIsRejected() {
        Map<String, Object> claims = claims();
        claims.put("iat", NOW.minusSeconds(7200).getEpochSecond());
        claims.put("exp", NOW.minusSeconds(3600).getEpochSecond());
        assertUnauthorized(claims, GoogleTokenVerifier.INVALID);
    }

    @Test
    void tokenFromTheFutureIsRejected() {
        Map<String, Object> claims = claims();
        claims.put("iat", NOW.plusSeconds(3600).getEpochSecond());
        claims.put("exp", NOW.plusSeconds(7200).getEpochSecond());
        assertUnauthorized(claims, GoogleTokenVerifier.INVALID);
    }

    @Test
    void unverifiedEmailIsRejectedWithItsOwnMessage() {
        Map<String, Object> claims = claims();
        claims.put("email_verified", false);
        assertUnauthorized(claims, GoogleTokenVerifier.UNVERIFIED);
    }

    @Test
    void missingEmailVerifiedIsTreatedAsUnverified() {
        Map<String, Object> claims = claims();
        claims.remove("email_verified");
        assertUnauthorized(claims, GoogleTokenVerifier.UNVERIFIED);
    }

    @Test
    void missingEmailIsRejected() {
        Map<String, Object> claims = claims();
        claims.remove("email");
        assertUnauthorized(claims, GoogleTokenVerifier.INVALID);
    }

    @Test
    void badSignatureIsRejected() {
        GoogleTokenVerifier unsigned = new GoogleTokenVerifier(CLIENT_ID, token -> false, CLOCK);
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> unsigned.verify(token(claims())));
        assertEquals(HttpStatus.UNAUTHORIZED, e.getStatusCode());
    }

    @Test
    void signatureErrorIsRejected() {
        GoogleTokenVerifier broken = new GoogleTokenVerifier(CLIENT_ID, token -> {
            throw new SignatureException("bad key");
        }, CLOCK);
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> broken.verify(token(claims())));
        assertEquals(HttpStatus.UNAUTHORIZED, e.getStatusCode());
    }

    @Test
    void googleKeysUnreachableIs503() {
        GoogleTokenVerifier offline = new GoogleTokenVerifier(CLIENT_ID, token -> {
            throw new IOException("connect timed out");
        }, CLOCK);
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> offline.verify(token(claims())));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.getStatusCode());
    }

    @Test
    void claimsAreCheckedBeforeTheSignatureIsFetched() {
        boolean[] called = {false};
        GoogleTokenVerifier spy = new GoogleTokenVerifier(CLIENT_ID, token -> called[0] = true, CLOCK);
        Map<String, Object> claims = claims();
        claims.put("aud", "someone-else");

        assertThrows(ResponseStatusException.class, () -> spy.verify(token(claims)));
        assertFalse(called[0], "a token for another client must not cost a key fetch");
    }

    @Test
    void garbageIsRejected() {
        for (String junk : new String[]{"not-a-jwt", "a.b.c", "", "...."}) {
            ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> verifier.verify(junk),
                    () -> "accepted " + junk);
            assertEquals(HttpStatus.UNAUTHORIZED, e.getStatusCode());
        }
    }

    @Test
    void configuredOnlyWithAClientId() {
        assertTrue(verifier.isConfigured());
        assertFalse(new GoogleTokenVerifier("", token -> true, CLOCK).isConfigured());
        assertFalse(new GoogleTokenVerifier("  ", token -> true, CLOCK).isConfigured());
        assertFalse(new GoogleTokenVerifier(null, token -> true, CLOCK).isConfigured());
    }

    // ---- helpers ----

    private void assertUnauthorized(Map<String, Object> claims, String detail) {
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> verifier.verify(token(claims)));
        assertEquals(HttpStatus.UNAUTHORIZED, e.getStatusCode());
        assertEquals(detail, e.getReason());
    }

    private static Map<String, Object> claims() {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", "https://accounts.google.com");
        claims.put("aud", CLIENT_ID);
        claims.put("sub", "1100220033");
        claims.put("email", " Abhi@Example.com ");
        claims.put("email_verified", true);
        claims.put("iat", NOW.minusSeconds(60).getEpochSecond());
        claims.put("exp", NOW.plusSeconds(3540).getEpochSecond());
        return claims;
    }

    /** header.payload.signature, with a placeholder signature the stub never reads. */
    private static String token(Map<String, Object> claims) {
        String header = "{\"alg\":\"RS256\",\"kid\":\"test\",\"typ\":\"JWT\"}";
        String payload = claims.entrySet().stream()
                .map(e -> "\"" + e.getKey() + "\":" + json(e.getValue()))
                .collect(Collectors.joining(",", "{", "}"));
        return b64(header) + "." + b64(payload) + "." + b64("signature");
    }

    private static String json(Object value) {
        return value instanceof String s ? "\"" + s + "\"" : String.valueOf(value);
    }

    private static String b64(String s) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }
}
