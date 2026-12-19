package com.jobx.repository;

import com.jobx.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface UserRepository extends JpaRepository<User, UUID> {
    Optional<User> findByEmail(String email);

    Optional<User> findByGoogleSub(String googleSub);

    /**
     * POST /auth/logout. A targeted update rather than save(principal): the
     * principal is a detached entity, and merging it whole could write back
     * stale values for every other column.
     */
    @Modifying
    @Transactional
    @Query("UPDATE User u SET u.tokensValidAfter = :validAfter WHERE u.id = :id")
    int revokeTokensIssuedBefore(@Param("id") UUID id, @Param("validAfter") Instant validAfter);
}
