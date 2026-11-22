package com.jobx.controller;

import com.jobx.config.SecurityConfig;
import com.jobx.entity.User;
import com.jobx.repository.UserRepository;
import com.jobx.scheduler.FetchScheduler;
import com.jobx.security.JwtService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.MalformedJwtException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The admin slice through the REAL SecurityConfig filter chain — the rule under
 * test lives in authorizeHttpRequests, so a standalone MockMvc (as in
 * GlobalExceptionHandlerWiringTest) could not see it.
 *
 * A web slice, not @SpringBootTest: no database, no Flyway, no schedulers.
 * Authentication goes through the real JwtAuthenticationFilter too; only the
 * token parse and the user lookup are mocked, so the ROLE_ authority under test
 * is the one the app itself derives from users.role.
 */
@WebMvcTest(AdminController.class)
// ProdConfigValidator's R1 refuses to start a context with no active profile.
@ActiveProfiles("dev")
@Import(SecurityConfig.class)
// ProdConfigValidator (PR 1) refuses any context without exactly one of dev/prod.
@ActiveProfiles("dev")
@TestPropertySource(properties = "jobx.cors.allowed-origins=http://localhost:4200")
class AdminControllerSecurityTest {

    private static final String USER_TOKEN = "user-token";
    private static final String ADMIN_TOKEN = "admin-token";

    @Autowired
    private MockMvc mvc;

    @MockBean
    private FetchScheduler fetchScheduler;
    @MockBean
    private com.jobx.service.ProfileRescoreCoordinator rescoreCoordinator;
    @MockBean
    private JwtService jwtService;
    @MockBean
    private UserRepository userRepository;

    @BeforeEach
    void tokens() {
        when(jwtService.parseAndValidate(anyString())).thenThrow(new MalformedJwtException("bad"));
        givenToken(USER_TOKEN, User.Role.USER);
        givenToken(ADMIN_TOKEN, User.Role.ADMIN);
    }

    private void givenToken(String token, User.Role role) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setEmail(role.name().toLowerCase() + "@jobx.test");
        user.setRole(role);
        Claims claims = Jwts.claims().subject(user.getId().toString()).build();
        doReturn(claims).when(jwtService).parseAndValidate(token);
        when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));
    }

    @Test
    void anonymousIs401() throws Exception {
        mvc.perform(post("/admin/fetch"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("unauthorized"));
        verify(fetchScheduler, never()).startCycleInBackground();
    }

    @Test
    void invalidTokenIs401() throws Exception {
        mvc.perform(post("/admin/fetch").header(HttpHeaders.AUTHORIZATION, "Bearer garbage"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void ordinaryUserIs403InTheApiErrorShape() throws Exception {
        mvc.perform(post("/admin/fetch").header(HttpHeaders.AUTHORIZATION, "Bearer " + USER_TOKEN))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.code").value("forbidden"))
                .andExpect(jsonPath("$.detail").value("admin role required"));
        verify(fetchScheduler, never()).startCycleInBackground();
    }

    @Test
    void adminStartsACycleAnd202() throws Exception {
        when(fetchScheduler.startCycleInBackground()).thenReturn(true);

        mvc.perform(post("/admin/fetch").header(HttpHeaders.AUTHORIZATION, "Bearer " + ADMIN_TOKEN))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("started"));
        verify(fetchScheduler).startCycleInBackground();
    }

    @Test
    void adminGets409WhileACycleIsRunning() throws Exception {
        when(fetchScheduler.startCycleInBackground()).thenReturn(false);

        mvc.perform(post("/admin/fetch").header(HttpHeaders.AUTHORIZATION, "Bearer " + ADMIN_TOKEN))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("conflict"));
    }

    /**
     * /dev/** shares the rule. DevController isn't in this slice (it is
     * dev-profile only), but authorization runs before dispatch, so a USER is
     * refused before the missing handler could matter.
     */
    @Test
    void devRoutesNeedAdminToo() throws Exception {
        mvc.perform(post("/dev/fetch"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/dev/fetch").header(HttpHeaders.AUTHORIZATION, "Bearer " + USER_TOKEN))
                .andExpect(status().isForbidden());
    }

    /** Ordinary routes still only need a signed-in user — the new rule is scoped. */
    @Test
    void otherRoutesStillAdmitAUser() throws Exception {
        // No handler here, so a USER reaching dispatch gets 404 — anything but 401/403.
        mvc.perform(post("/watchlist/nope").header(HttpHeaders.AUTHORIZATION, "Bearer " + USER_TOKEN))
                .andExpect(status().isNotFound());
    }
}
