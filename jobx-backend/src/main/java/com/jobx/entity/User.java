package com.jobx.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "users")
@Getter @Setter @NoArgsConstructor
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, unique = true)
    private String email;

    // Standard BCrypt hash — never plaintext per CLAUDE.md
    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Role role = Role.USER;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    /**
     * Tokens issued before this instant are refused (V14, security audit #8).
     * Set by POST /auth/logout, so signing out anywhere revokes every token
     * the user holds. Null means nothing revoked.
     */
    @Column(name = "tokens_valid_after")
    private Instant tokensValidAfter;

    public enum Role { USER, ADMIN }
}
