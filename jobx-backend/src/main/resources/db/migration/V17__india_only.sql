-- India-only ingestion (decided 2026-11-22). Jobx now stores only postings
-- located in India, for every user. FetchScheduler asks IndiaLocationFilter
-- about each fetched posting and tombstones a non-Indian one instead of
-- storing it.
--
-- Additive except for filter_profiles.countries, see the end.

-- ------------------------------------------------------- expired_jobs ----
-- A tombstone now records WHY a posting was dropped. Without a tombstone a
-- rejected posting would look new on every cycle, and on the detail-call
-- fetchers (Workable, SmartRecruiters, Workday, ...) it would cost a detail
-- request each time, for nothing. Every existing row is a TTL expiry.
ALTER TABLE expired_jobs ADD COLUMN reason TEXT NOT NULL DEFAULT 'TTL';

-- The IndiaLocationFilter.CLASSIFIER_VERSION that rejected a NON_INDIA
-- posting; NULL for TTL rows. On startup, NON_INDIA rows from an older
-- version are deleted so an improved classifier gets to judge them again.
ALTER TABLE expired_jobs ADD COLUMN classifier_version INTEGER;

CREATE INDEX idx_expired_jobs_non_india ON expired_jobs(classifier_version)
    WHERE reason = 'NON_INDIA';

-- ---------------------------------------------------- filter_profiles ----
-- The opt-in country preference from V16 is gone: every stored job is
-- Indian or of unknown location, so a country list could only ever say
-- "India" or empty the feed. Cities and work modes stay as optional
-- narrowing within India.
ALTER TABLE filter_profiles DROP COLUMN countries;
