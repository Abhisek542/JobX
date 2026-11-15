package com.jobx.controller;

import com.jobx.dto.*;
import com.jobx.dto.LoginRequest;
import com.jobx.dto.RegisterRequest;
import com.jobx.entity.User;
import com.jobx.repository.UserRepository;
import com.jobx.security.JwtService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@RestController
@RequestMapping("/auth")
@RequiredArgsConstructor
public class AuthController {

    
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public AuthResponse register(@Valid @RequestBody RegisterRequest request) {
        if (userRepository.findByEmail(request.email()).isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "email already registered");
        }

        User user = new User();
        user.setEmail(request.email());
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user = userRepository.save(user);

        return toAuthResponse(user);
    }

    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        User user = userRepository.findByEmail(request.email()).orElse(null);
        // Same generic 401 whether the email doesn't exist or the password is wrong —
        // don't let a caller distinguish "no such account" from "wrong password".
        // An unknown email still pays for one bcrypt check against a dummy hash,
        // so response time doesn't tell the two apart either (security audit #7).
        String hash = user != null ? user.getPasswordHash() : dummyHash();
        boolean matches = passwordEncoder.matches(request.password(), hash);
        if (user == null || !matches) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "invalid email or password");
        }

        return toAuthResponse(user);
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

    /** A real hash of a random value, made with the live encoder so its cost matches. */
    private String dummyHash() {
        String hash = dummyHash;
        if (hash == null) {
            hash = passwordEncoder.encode(UUID.randomUUID().toString());
            dummyHash = hash;
        }
        return hash;
    }

    private volatile String dummyHash;

    private AuthResponse toAuthResponse(User user) {
        String token = jwtService.generateToken(user);
        Instant expiresAt = Instant.now().plusMillis(jwtService.getExpirationMs());
        return new AuthResponse(token, expiresAt, user.getId(), user.getEmail());
    }
}
