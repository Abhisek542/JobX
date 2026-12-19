package com.jobx.controller;

import com.jobx.dto.AuthResponse;
import com.jobx.dto.GoogleSignInRequest;
import com.jobx.entity.User;
import com.jobx.repository.UserRepository;
import com.jobx.security.GoogleTokenVerifier;
import com.jobx.security.GoogleTokenVerifier.GoogleIdentity;
import com.jobx.security.JwtService;
import com.jobx.service.GoogleSignInService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Google-only auth (new-features-plan.md §1): POST /auth/google and /auth/logout. */
class AuthControllerTest {

    private UserRepository userRepository;
    private GoogleTokenVerifier verifier;
    private GoogleSignInService signInService;
    private JwtService jwtService;
    private AuthController controller;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        userRepository = mock(UserRepository.class);
        verifier = mock(GoogleTokenVerifier.class);
        signInService = mock(GoogleSignInService.class);
        jwtService = mock(JwtService.class);
        controller = new AuthController(userRepository, verifier, signInService, jwtService);
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        when(verifier.isConfigured()).thenReturn(true);
        when(jwtService.generateToken(any())).thenReturn("jobx-token");
        when(jwtService.getExpirationMs()).thenReturn(604_800_000L);
    }

    @Test
    void googleSignInReturnsTheJobxToken() {
        User user = user();
        when(verifier.verify("id-token")).thenReturn(new GoogleIdentity("sub-1", "abhi@example.com"));
        when(signInService.signIn(new GoogleIdentity("sub-1", "abhi@example.com"))).thenReturn(user);

        AuthResponse response = controller.google(new GoogleSignInRequest("id-token"));

        assertEquals("jobx-token", response.token());
        assertEquals(user.getId(), response.userId());
        assertEquals("abhi@example.com", response.email());
        assertTrue(response.expiresAt().isAfter(Instant.now().plus(6, ChronoUnit.DAYS)));
    }

    @Test
    void rejectedTokenNeverReachesTheUserTable() {
        when(verifier.verify("bad")).thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "no"));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> controller.google(new GoogleSignInRequest("bad")));

        assertEquals(HttpStatus.UNAUTHORIZED, e.getStatusCode());
        verifyNoInteractions(signInService, jwtService);
    }

    @Test
    void unconfiguredServerAnswers503() {
        when(verifier.isConfigured()).thenReturn(false);

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> controller.google(new GoogleSignInRequest("id-token")));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, e.getStatusCode());
        verify(verifier, never()).verify(any());
    }

    @Test
    void googleEndpointOverHttp() throws Exception {
        when(verifier.verify("id-token")).thenReturn(new GoogleIdentity("sub-1", "abhi@example.com"));
        when(signInService.signIn(any())).thenReturn(user());

        mvc.perform(post("/auth/google").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"idToken\":\"id-token\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").value("jobx-token"))
                .andExpect(jsonPath("$.email").value("abhi@example.com"));
    }

    @Test
    void blankIdTokenIs400() throws Exception {
        mvc.perform(post("/auth/google").contentType(MediaType.APPLICATION_JSON).content("{\"idToken\":\"\"}"))
                .andExpect(status().isBadRequest());
        verify(verifier, never()).verify(any());
    }

    @Test
    void passwordEndpointsAreGone() throws Exception {
        String body = "{\"email\":\"abhi@example.com\",\"password\":\"password1\"}";
        for (String path : new String[]{"/auth/register", "/auth/login"}) {
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isNotFound());
        }
    }

    @Test
    void logoutRevokesEveryTokenIssuedBeforeNow() {
        User user = user();
        Instant before = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        controller.logout(user);

        ArgumentCaptor<Instant> stamp = ArgumentCaptor.forClass(Instant.class);
        verify(userRepository).revokeTokensIssuedBefore(eq(user.getId()), stamp.capture());
        assertFalse(stamp.getValue().isBefore(before));
        assertEquals(0, stamp.getValue().getNano(), "whole seconds, like a JWT iat");
    }

    @Test
    void anonymousLogoutIsANoOp() {
        controller.logout(null);
        verify(userRepository, never()).revokeTokensIssuedBefore(any(), any());
    }

    private static User user() {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setGoogleSub("sub-1");
        user.setEmail("abhi@example.com");
        return user;
    }
}
