package com.jobx.service;

import com.jobx.entity.User;
import com.jobx.repository.UserRepository;
import com.jobx.security.GoogleTokenVerifier.GoogleIdentity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

/**
 * Turns a verified Google identity into a JobX user (new-features-plan.md §1.2,
 * decision D6). Runs after the token check, so no network call happens inside
 * the transaction (BUG_REPORT #6).
 *
 * The user is found by Google's {@code sub}, never by email: an email can move
 * between Google accounts, a {@code sub} can't. A first sign-in creates the user
 * with role USER (ADMIN is still granted by SQL only, D7). A returning user's
 * email is refreshed from the token.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class GoogleSignInService {

    static final String EMAIL_TAKEN = "That email address belongs to a different JobX account";

    private final UserRepository userRepository;

    @Transactional
    public User signIn(GoogleIdentity identity) {
        User user = userRepository.findByGoogleSub(identity.subject()).orElse(null);

        // Two Google accounts vouching for one address shouldn't happen, but
        // users.email is unique, so refuse it loudly rather than fail on flush.
        Optional<User> emailOwner = userRepository.findByEmail(identity.email());
        if (emailOwner.isPresent() && (user == null || !emailOwner.get().getId().equals(user.getId()))) {
            log.warn("Google sign-in refused: email already belongs to user {} (signing-in sub is {})",
                    emailOwner.get().getId(), user == null ? "new" : "user " + user.getId());
            throw new ResponseStatusException(HttpStatus.CONFLICT, EMAIL_TAKEN);
        }

        if (user == null) {
            user = new User();
            user.setGoogleSub(identity.subject());
            user.setEmail(identity.email());
            user = userRepository.save(user);
            log.info("New user {} signed up with Google", user.getId());
            return user;
        }

        if (!identity.email().equals(user.getEmail())) {
            log.info("User {} changed email via Google sign-in", user.getId());
            user.setEmail(identity.email());
            user = userRepository.save(user);
        }
        return user;
    }
}
