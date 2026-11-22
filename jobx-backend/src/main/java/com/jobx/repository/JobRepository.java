package com.jobx.repository;

import com.jobx.entity.Company;
import com.jobx.entity.Job;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface JobRepository extends JpaRepository<Job, UUID> {
    /**
     * Every stored posting of a board, loaded once per fetch — the jobs-table
     * half of FetchFilter.knownIds (ExpiredJobRepository has the other).
     * Replaces an existsBy per posting, which on Bosch was 4,774 queries a
     * cycle to learn nothing was new. Since V16 it also carries the content
     * fingerprint and the refresh clock.
     */
    @Query("SELECT new com.jobx.repository.StoredJobRef(j.id, j.externalId, j.contentHash, j.lastCheckedAt, "
            + "j.firstSeenAt, CASE WHEN j.description IS NULL OR LENGTH(j.description) = 0 THEN true ELSE false END) "
            + "FROM Job j WHERE j.company = :company")
    List<StoredJobRef> findStoredRefsByCompany(@Param("company") Company company);

    /** Stamps the postings a fetch saw unchanged, so the refresh budget moves on to others. */
    @Modifying
    @Query("UPDATE Job j SET j.lastCheckedAt = :checkedAt WHERE j.id IN :ids")
    int markChecked(@Param("ids") Collection<UUID> ids, @Param("checkedAt") Instant checkedAt);

    /**
     * How many jobs a profile save would rescan: every job on the user's
     * ACTIVE watches. Decides between rescoring inline and in the background.
     */
    @Query("SELECT COUNT(j) FROM Job j WHERE j.company IN "
            + "(SELECT w.company FROM WatchedCompany w WHERE w.user = :user AND w.status = :status)")
    long countJobsOnWatchesWithStatus(@Param("user") com.jobx.entity.User user,
                                      @Param("status") com.jobx.entity.WatchedCompany.CompanyStatus status);

    default long countJobsOnActiveWatches(com.jobx.entity.User user) {
        return countJobsOnWatchesWithStatus(user, com.jobx.entity.WatchedCompany.CompanyStatus.ACTIVE);
    }

    /** All stored jobs for a board — used to backfill a new watcher's feed. */
    List<Job> findByCompany(Company company);

    /**
     * How many postings Jobx currently holds for a board.
     *
     * Evidence for the add-company confirmation card when the board came from
     * the catalog: it is already stored, so its roles can be shown without
     * calling the ATS at all.
     */
    long countByCompany(Company company);

    /**
     * A few stored titles for a board, freshest first — the catalog path's
     * equivalent of BoardPreview.sampleTitles.
     */
    @Query("SELECT j.title FROM Job j WHERE j.company = :company ORDER BY j.firstSeenAt DESC")
    List<String> findTitlesByCompany(@Param("company") Company company, Pageable pageable);

    /**
     * Jobs past the retention window, oldest first — the TTL sweep's input.
     *
     * The clock is the ATS's own posting date, which is what the six-day window
     * actually means. It is nullable though (not every board publishes one), so
     * firstSeenAt stands in: it is NOT NULL and is the honest worst case, since
     * a posting cannot be newer than the moment Jobx first saw it. Matches the
     * expression index created in V5.
     *
     * JOIN FETCH the company: the sweep runs on a scheduler thread with no
     * open-in-view session, and it needs company + externalId to write each
     * tombstone. Without this the lazy proxy blows up outside the transaction.
     */
    @Query("SELECT j FROM Job j JOIN FETCH j.company "
            + "WHERE COALESCE(j.platformPostedAt, j.firstSeenAt) < :cutoff "
            + "ORDER BY COALESCE(j.platformPostedAt, j.firstSeenAt) ASC")
    List<Job> findExpiredAsOf(@Param("cutoff") Instant cutoff);
}
