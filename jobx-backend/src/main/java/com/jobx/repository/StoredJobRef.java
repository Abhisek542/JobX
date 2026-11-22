package com.jobx.repository;

import java.time.Instant;
import java.util.UUID;

/**
 * The slice of a stored job the fetch cycle needs to decide refresh vs skip,
 * without loading descriptions. On a Bosch-sized board that is thousands of
 * rows, so no TEXT columns are loaded.
 *
 * @param incomplete true when the stored row has no description (its detail
 *                   call failed or the board sent none), so it is always
 *                   re-fetched to get enriched
 */
public record StoredJobRef(UUID id, String externalId, String contentHash,
                           Instant lastCheckedAt, Instant firstSeenAt, boolean incomplete) {

    /** The refresh-budget clock: when this posting was last re-read, else first seen. */
    public Instant checkedClock() {
        return lastCheckedAt != null ? lastCheckedAt : firstSeenAt;
    }
}
