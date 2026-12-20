package com.jobx.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * POST /auth/google. {@code idToken} is the {@code credential} string Google
 * Identity Services hands the page. Real ones are around 1–1.5 KB; the cap only
 * stops oversized bodies.
 */
public record GoogleSignInRequest(
        @NotBlank @Size(max = 4096, message = "idToken is too long") String idToken
) {
}
