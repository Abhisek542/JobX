package com.jobx.controller;

import com.jobx.scheduler.FetchScheduler;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/**
 * Operator endpoints. Unlike DevController this exists in every profile —
 * SecurityConfig is what keeps it shut: /admin/** needs ROLE_ADMIN, and nothing
 * in the app can grant that. The first admin is promoted by hand in SQL
 * (production-deployment.md §6).
 */
@RestController
@RequestMapping("/admin")
@RequiredArgsConstructor
public class AdminController {

    private final FetchScheduler fetchScheduler;

    /**
     * Run a full fetch cycle now instead of waiting for the next tick — e.g. on
     * an empty prod database right after the first deploy.
     *
     * 202, not 200: the cycle runs in the background (a full cycle can take
     * minutes). 409 when a cycle is already running, so two can never overlap.
     */
    @PostMapping("/fetch")
    public ResponseEntity<Map<String, String>> triggerFetch() {
        if (!fetchScheduler.startCycleInBackground()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "a fetch cycle is already running");
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("status", "started"));
    }
}
