package com.jobx.repository;

import com.jobx.entity.FilterProfile;
import com.jobx.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface FilterProfileRepository extends JpaRepository<FilterProfile, UUID> {
    Optional<FilterProfile> findByUser(User user);

    /** Every watcher's profile in one query — the fetch fan-out used to issue one per watcher per job. */
    List<FilterProfile> findByUserIn(Collection<User> users);

    /** Every profile with its user loaded, for work that outlives this session (background rescore). */
    @org.springframework.data.jpa.repository.Query("SELECT p FROM FilterProfile p JOIN FETCH p.user")
    List<FilterProfile> findAllWithUser();
}
