package com.jobx.dto;

import com.jobx.util.Emails;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

public record LoginRequest(
        @NotBlank @Email String email,
        // Generous upper bound (register allows 72); only stops oversized bodies.
        @NotBlank @Size(max = 128, message = "password is too long") String password
) {
    // Runs at deserialization, before @Valid — validation sees the canonical email.
    public LoginRequest {
        email = Emails.normalize(email);
    }
}
