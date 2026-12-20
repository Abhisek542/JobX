package com.jobx.controller;

import com.jobx.dto.AuthResponse;
import com.jobx.dto.GoogleSignInRequest;
import com.jobx.entity.User;
import com.jobx.repository.UserRepository;
import com.jobx.security.GoogleTokenVerifier;
import com.jobx.security.GoogleTokenVerifier.GoogleIdentity;
import com.jobx.security.JwtService;
import com.jobx.service.GoogleSignInService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Google-only accounts (new-features-plan.md §1, decisions D4–D6). There is no
 * password register or login: the page gets an ID token from Google Identity
 * Services and trades it here for the same JobX JWT as before, so logout
 * (tokens_valid_after) and every route guard work unchanged.
 */
@RestController
@RequestMapping("/auth")
@RequiredArgsConstructor
public class AuthController {

    private final UserRepository userRepository;
    private final GoogleTokenVerifier googleTokenVerifier;
    private final GoogleSignInService googleSignInService;
    private final JwtService jwtService;

    /**
     * Sign in, or sign up on first use. 200 with the JobX token · 401 a token we
     * won't accept · 409 the email belongs to another account · 429 rate limit ·
     * 503 Google sign-in isn't configured or Google's keys can't be fetched.
     *
     * The token check (which may fetch Google's keys) runs before, not inside,
     * the user transaction.
     */
    @PostMapping("/google")
    public AuthResponse google(@Valid @RequestBody GoogleSignInRequest request) {
        if (!googleTokenVerifier.isConfigured()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Google sign-in is not configured on this server");
        }
        GoogleIdentity identity = googleTokenVerifier.verify(request.idToken());
        return toAuthResponse(googleSignInService.signIn(identity));
    }

    /**
     * Revokes every token this user holds (security audit #8). JWTs are
     * stateless, so without this a signed-out or stolen token stayed valid for
     * its full seven days. Idempotent and always 204: an anonymous or already
     * revoked caller has nothing left to sign out of.
     */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@AuthenticationPrincipal User user) {
        if (user == null) {
            return;
        }
        userRepository.revokeTokensIssuedBefore(user.getId(), Instant.now().truncatedTo(ChronoUnit.SECONDS));
    }

    private AuthResponse toAuthResponse(User user) {
        String token = jwtService.generateToken(user);
        Instant expiresAt = Instant.now().plusMillis(jwtService.getExpirationMs());
        return new AuthResponse(token, expiresAt, user.getId(), user.getEmail());
    }
}
