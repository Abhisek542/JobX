package com.jobx.dto;

import com.jobx.util.Emails;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank @Email String email,
        // 72: BCrypt only reads the first 72 bytes, so anything longer would be
        // silently truncated — and an unbounded field is free CPU/memory for a caller.
        @NotBlank @Size(min = 8, max = 72, message = "password must be 8 to 72 characters") String password
) {
    // Runs at deserialization, before @Valid — validation sees the canonical email.
    public RegisterRequest {
        email = Emails.normalize(email);
    }
}
