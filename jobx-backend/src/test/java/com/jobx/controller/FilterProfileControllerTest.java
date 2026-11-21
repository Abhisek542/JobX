package com.jobx.controller;

import com.jobx.dto.FilterProfileRequest;
import com.jobx.entity.FilterProfile;
import com.jobx.entity.User;
import com.jobx.repository.FilterProfileRepository;
import com.jobx.service.MatchingService;
import com.jobx.service.ProfileRescoreCoordinator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * PUT /profile/filter must rescore the caller's existing feed — the gap this
 * pins (found live 2026-08-23): a profile saved after a board's first fetch
 * left the feed at zero forever, because matching only ran on brand-new jobs
 * and on watch-add backfill.
 */
class FilterProfileControllerTest {

    private FilterProfileRepository filterProfileRepository;
    private ProfileRescoreCoordinator coordinator;
    private FilterProfileController controller;
    private User user;

    @BeforeEach
    void setUp() {
        filterProfileRepository = mock(FilterProfileRepository.class);
        coordinator = mock(ProfileRescoreCoordinator.class);
        when(coordinator.rescoreAfterSave(any(), any()))
                .thenReturn(ProfileRescoreCoordinator.Outcome.done(new MatchingService.RescoreResult(1, 2, 3)));
        controller = new FilterProfileController(filterProfileRepository, coordinator);

        user = new User();
        user.setId(UUID.randomUUID());
        user.setEmail("rescore@jobx.dev");

        when(filterProfileRepository.save(any(FilterProfile.class)))
                .thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void upsertRescoresTheFeedAgainstTheSavedProfile() {
        when(filterProfileRepository.findByUser(user)).thenReturn(Optional.empty());

        controller.upsert(user, new FilterProfileRequest(List.of("java"), List.of(), 2, 6));

        verify(coordinator).rescoreAfterSave(eq(user), any(FilterProfile.class));
    }

    @Test
    void rescoreRunsAgainstTheNewRulesNotTheOldOnes() {
        FilterProfile existing = new FilterProfile();
        existing.setUser(user);
        existing.setKeywords(List.of("python"));
        when(filterProfileRepository.findByUser(user)).thenReturn(Optional.of(existing));

        controller.upsert(user, new FilterProfileRequest(List.of("java"), List.of("sales"), null, null));

        verify(coordinator).rescoreAfterSave(eq(user), argThat(saved ->
                saved.getKeywords().equals(List.of("java"))
                        && saved.getExcludeWords().equals(List.of("sales"))));
    }

    @Test
    void aRejectedUpsertNeverRescores() {
        assertThrows(ResponseStatusException.class, () ->
                controller.upsert(user, new FilterProfileRequest(List.of("  "), List.of(), null, null)));

        verifyNoInteractions(coordinator);
        verify(filterProfileRepository, never()).save(any());
    }

    // ── V16: location preferences and rescore reporting ─────────────────────

    private FilterProfileRequest withLocation(List<String> countries, List<String> cities, List<String> modes) {
        return new FilterProfileRequest(List.of("java"), List.of(), null, null, countries, cities, modes);
    }

    @Test
    void locationPreferencesAreNormalizedBeforeSaving() {
        when(filterProfileRepository.findByUser(user)).thenReturn(Optional.empty());

        var response = controller.upsert(user, withLocation(
                List.of("India", "in", "USA"), List.of("Bangalore", "Bengaluru", "Gurgaon"), List.of("remote", "On-site")));

        assertEquals(List.of("IN", "US"), response.countries());
        assertEquals(List.of("bengaluru", "gurugram"), response.cities());
        assertEquals(List.of("REMOTE", "ONSITE"), response.workModes());
    }

    @Test
    void anUnknownCountryIsA400AndNothingIsSaved() {
        ResponseStatusException e = assertThrows(ResponseStatusException.class, () ->
                controller.upsert(user, withLocation(List.of("Atlantis"), null, null)));
        assertEquals(400, e.getStatusCode().value());
        verify(filterProfileRepository, never()).save(any());
    }

    @Test
    void unknownIsNotAWorkModeAUserCanPick() {
        assertThrows(ResponseStatusException.class, () ->
                controller.upsert(user, withLocation(null, null, List.of("UNKNOWN"))));
        assertThrows(ResponseStatusException.class, () ->
                controller.upsert(user, withLocation(null, null, List.of("sometimes"))));
    }

    @Test
    void omittedLocationMeansNoConstraintNotIndia() {
        // Opt-in (decided 2026-11-21): an old client that sends no location
        // fields must not silently gain a country filter.
        when(filterProfileRepository.findByUser(user)).thenReturn(Optional.empty());

        var response = controller.upsert(user, new FilterProfileRequest(List.of("java"), List.of(), null, null));

        assertEquals(List.of(), response.countries());
        assertEquals(List.of(), response.cities());
        assertEquals(List.of(), response.workModes());
    }

    @Test
    void theResponseSaysWhatTheRescoreDid() {
        when(filterProfileRepository.findByUser(user)).thenReturn(Optional.empty());

        var done = controller.upsert(user, withLocation(null, null, null)).rescore();
        assertEquals("DONE", done.state());
        assertEquals(1, done.created());

        when(coordinator.rescoreAfterSave(any(), any())).thenReturn(ProfileRescoreCoordinator.Outcome.QUEUED);
        var queued = controller.upsert(user, withLocation(null, null, null)).rescore();
        assertEquals("QUEUED", queued.state());
        assertNull(queued.created());
    }
}
