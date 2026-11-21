package com.jobx.enums;

/**
 * Where a role is done. UNKNOWN is a real answer, not a gap to fill: the
 * scorer never treats it as a match or as a mismatch, and says "unknown" in
 * the explanation (audit P0).
 */
public enum WorkplaceType {
    REMOTE,
    HYBRID,
    ONSITE,
    UNKNOWN
}
