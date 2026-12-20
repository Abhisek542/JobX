package com.jobx.service;

import com.jobx.entity.User;
import com.jobx.repository.UserRepository;
import com.jobx.security.GoogleTokenVerifier.GoogleIdentity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** User lookup and creation for POST /auth/google (new-features-plan.md §1.2, D6). */
class GoogleSignInServiceTest {

    private UserRepository userRepository;
    private GoogleSignInService service;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        service = new GoogleSignInService(userRepository);
        when(userRepository.findByGoogleSub(any())).thenReturn(Optional.empty());
        when(userRepository.findByEmail(any())).thenReturn(Optional.empty());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User saved = inv.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(UUID.randomUUID());
            }
            return saved;
        });
    }

    @Test
    void firstSignInCreatesAUserWithRoleUser() {
        User user = service.signIn(new GoogleIdentity("sub-1", "abhi@example.com"));

        assertNotNull(user.getId());
        assertEquals("sub-1", user.getGoogleSub());
        assertEquals("abhi@example.com", user.getEmail());
        assertEquals(User.Role.USER, user.getRole());
        verify(userRepository).save(user);
    }

    @Test
    void returningUserIsFoundBySubAndNotDuplicated() {
        User stored = stored("sub-1", "abhi@example.com");
        when(userRepository.findByGoogleSub("sub-1")).thenReturn(Optional.of(stored));
        when(userRepository.findByEmail("abhi@example.com")).thenReturn(Optional.of(stored));

        User user = service.signIn(new GoogleIdentity("sub-1", "abhi@example.com"));

        assertSame(stored, user);
        verify(userRepository, never()).save(any());
    }

    @Test
    void returningUserKeepsTheirRole() {
        User admin = stored("sub-1", "abhi@example.com");
        admin.setRole(User.Role.ADMIN);
        when(userRepository.findByGoogleSub("sub-1")).thenReturn(Optional.of(admin));

        assertEquals(User.Role.ADMIN, service.signIn(new GoogleIdentity("sub-1", "abhi@example.com")).getRole());
    }

    @Test
    void changedEmailIsRefreshedFromTheToken() {
        User stored = stored("sub-1", "old@example.com");
        when(userRepository.findByGoogleSub("sub-1")).thenReturn(Optional.of(stored));

        User user = service.signIn(new GoogleIdentity("sub-1", "new@example.com"));

        assertEquals(stored.getId(), user.getId());
        assertEquals("new@example.com", user.getEmail());
        verify(userRepository).save(stored);
    }

    @Test
    void newSubWithAnEmailAnotherUserHasIs409() {
        when(userRepository.findByEmail("abhi@example.com"))
                .thenReturn(Optional.of(stored("sub-other", "abhi@example.com")));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.signIn(new GoogleIdentity("sub-1", "abhi@example.com")));

        assertEquals(HttpStatus.CONFLICT, e.getStatusCode());
        verify(userRepository, never()).save(any());
    }

    @Test
    void emailChangeOntoAnotherUsersAddressIs409() {
        User mine = stored("sub-1", "old@example.com");
        when(userRepository.findByGoogleSub("sub-1")).thenReturn(Optional.of(mine));
        when(userRepository.findByEmail("taken@example.com"))
                .thenReturn(Optional.of(stored("sub-other", "taken@example.com")));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.signIn(new GoogleIdentity("sub-1", "taken@example.com")));

        assertEquals(HttpStatus.CONFLICT, e.getStatusCode());
        assertEquals("old@example.com", mine.getEmail());
        verify(userRepository, never()).save(any());
    }

    private static User stored(String sub, String email) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setGoogleSub(sub);
        user.setEmail(email);
        return user;
    }
}
