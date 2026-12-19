package com.jobx.security;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.api.client.json.JsonFactory;
import com.google.api.client.json.gson.GsonFactory;
import com.jobx.util.Emails;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.util.List;

/**
 * Checks a Google Identity Services ID token (POST /auth/google,
 * new-features-plan.md §1.2) and returns who it belongs to.
 *
 * A token is accepted only if all of these hold:
 * <ol>
 *   <li>it parses as a JWT;</li>
 *   <li>{@code aud} is our OAuth client id ({@code jobx.auth.google.client-id});</li>
 *   <li>{@code iss} is Google;</li>
 *   <li>it is not expired (and not issued in the future), with Google's default
 *       five-minute clock skew;</li>
 *   <li>it is signed by one of Google's current keys;</li>
 *   <li>{@code email_verified} is true, and {@code sub} and {@code email} are present.</li>
 * </ol>
 *
 * The claim checks run here, before the signature check, so they are unit-tested
 * with unsigned tokens. The signature check is {@link GoogleIdTokenVerifier},
 * which fetches Google's public keys over HTTPS and caches them for as long as
 * Google's Cache-Control allows; it re-checks the claims too, harmlessly.
 *
 * Every rejection is the same 401 detail except an unverified email, which the
 * person can actually do something about. The reason is logged at INFO, never
 * the token.
 */
@Component
@Slf4j
public class GoogleTokenVerifier {

    static final List<String> ISSUERS = List.of("accounts.google.com", "https://accounts.google.com");
    static final long CLOCK_SKEW_SECONDS = 300;

    static final String INVALID = "Google sign-in failed; please try again";
    static final String UNVERIFIED = "Your Google account's email address is not verified";

    /** The network half: is this token signed by Google? IOException = Google's keys couldn't be fetched. */
    @FunctionalInterface
    interface SignatureCheck {
        boolean isSignedByGoogle(GoogleIdToken token) throws IOException, GeneralSecurityException;
    }

    /** Who signed in: Google's stable account id and the (normalized) email it vouches for. */
    public record GoogleIdentity(String subject, String email) {
    }

    private static final JsonFactory JSON = GsonFactory.getDefaultInstance();

    private final String clientId;
    private final SignatureCheck signatureCheck;
    private final Clock clock;

    @Autowired
    public GoogleTokenVerifier(@Value("${jobx.auth.google.client-id:}") String clientId) {
        this(clientId, googleSignatureCheck(clientId), Clock.systemUTC());
    }

    GoogleTokenVerifier(String clientId, SignatureCheck signatureCheck, Clock clock) {
        this.clientId = clientId == null ? "" : clientId.trim();
        this.signatureCheck = signatureCheck;
        this.clock = clock;
    }

    /** False when no client id is set (a dev run without JOBX_GOOGLE_CLIENT_ID); prod refuses to start that way. */
    public boolean isConfigured() {
        return !clientId.isEmpty();
    }

    /**
     * @throws ResponseStatusException 401 for any token we won't accept,
     *         503 when Google's signing keys can't be fetched
     */
    public GoogleIdentity verify(String rawToken) {
        GoogleIdToken token;
        try {
            token = GoogleIdToken.parse(JSON, rawToken);
        } catch (IOException | IllegalArgumentException e) {
            throw reject("malformed token");
        }

        if (!token.verifyAudience(List.of(clientId))) {
            throw reject("wrong audience");
        }
        if (!token.verifyIssuer(ISSUERS)) {
            throw reject("wrong issuer");
        }
        if (!token.verifyTime(clock.millis(), CLOCK_SKEW_SECONDS)) {
            throw reject("expired or not yet valid");
        }

        boolean signed;
        try {
            signed = signatureCheck.isSignedByGoogle(token);
        } catch (IOException e) {
            log.warn("Google sign-in: could not fetch Google's signing keys: {}", e.toString());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Google sign-in is unavailable right now; please try again shortly");
        } catch (GeneralSecurityException e) {
            throw reject("signature check failed: " + e.getClass().getSimpleName());
        }
        if (!signed) {
            throw reject("bad signature");
        }

        GoogleIdToken.Payload payload = token.getPayload();
        if (!Boolean.TRUE.equals(payload.getEmailVerified())) {
            log.info("Google sign-in rejected: email not verified");
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, UNVERIFIED);
        }
        String subject = payload.getSubject();
        String email = Emails.normalize(payload.getEmail());
        if (subject == null || subject.isBlank() || email == null || email.isBlank()) {
            throw reject("missing sub or email");
        }
        return new GoogleIdentity(subject, email);
    }

    private static ResponseStatusException reject(String reason) {
        log.info("Google sign-in rejected: {}", reason);
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, INVALID);
    }

    private static SignatureCheck googleSignatureCheck(String clientId) {
        GoogleIdTokenVerifier verifier = new GoogleIdTokenVerifier.Builder(new NetHttpTransport(), JSON)
                .setAudience(List.of(clientId == null ? "" : clientId.trim()))
                .setIssuers(ISSUERS)
                .setAcceptableTimeSkewSeconds(CLOCK_SKEW_SECONDS)
                .build();
        return verifier::verify;
    }
}
