-- Job-matching audit 2026-11-21 (docs/job-matching-audit.md): scoring v2.
--
-- Every column is nullable or defaulted, so existing rows stay valid and the
-- migration is a pure ADD. Nothing is rescored here: old matches keep their
-- v1 score with scoring_version = 1 and are brought to v2 by the next profile
-- save, by a job refresh, or by POST /admin/rescore — a controlled migration
-- rather than a silent one.

-- ---------------------------------------------------------------- jobs ----
-- Normalized location (P0). Arrays because one posting can list several
-- places ("Pune, Bangalore, Mumbai"). Empty array = we could not tell, which
-- the scorer reports as "unknown" rather than guessing India or a match.
ALTER TABLE jobs ADD COLUMN country_codes  TEXT[];
ALTER TABLE jobs ADD COLUMN cities         TEXT[];
-- REMOTE / HYBRID / ONSITE / UNKNOWN. NULL only on rows from before V16,
-- which the scorer normalizes on the fly from the display string.
ALTER TABLE jobs ADD COLUMN workplace_type TEXT;

-- Refresh (P1). content_hash is a fingerprint of the fields a re-fetch can
-- change; a known posting whose hash moved is updated in place and rescored.
-- last_checked_at drives the per-board refresh budget for fetchers that pay a
-- detail call per posting. last_changed_at is diagnostics only.
ALTER TABLE jobs ADD COLUMN content_hash    TEXT;
ALTER TABLE jobs ADD COLUMN last_checked_at TIMESTAMPTZ;
ALTER TABLE jobs ADD COLUMN last_changed_at TIMESTAMPTZ;

-- ------------------------------------------------------ filter_profiles ----
-- Location preferences (P0). Empty/NULL = no constraint, exactly as before
-- V16, so no existing profile changes behavior until its owner opts in.
ALTER TABLE filter_profiles ADD COLUMN countries  TEXT[];  -- ISO 3166-1 alpha-2
ALTER TABLE filter_profiles ADD COLUMN cities     TEXT[];  -- canonical lowercase names
ALTER TABLE filter_profiles ADD COLUMN work_modes TEXT[];  -- REMOTE / HYBRID / ONSITE

-- -------------------------------------------------------------- matches ----
-- Explanations and versioning (P3, §5). scoring_version 1 = every row scored
-- before V16. scored_at lets the API tell a current score from a historical
-- snapshot kept for a SEEN/APPLIED/DISMISSED row the profile no longer
-- matches.
ALTER TABLE matches ADD COLUMN scoring_version INTEGER NOT NULL DEFAULT 1;
ALTER TABLE matches ADD COLUMN scored_at       TIMESTAMPTZ;
ALTER TABLE matches ADD COLUMN explanation     JSONB;

UPDATE matches SET scored_at = created_at WHERE scored_at IS NULL;

-- Job refresh reconciles matches per job; GET /matches orders by score.
CREATE INDEX idx_matches_job_id     ON matches(job_id);
CREATE INDEX idx_matches_user_score ON matches(user_id, score DESC, created_at DESC);
