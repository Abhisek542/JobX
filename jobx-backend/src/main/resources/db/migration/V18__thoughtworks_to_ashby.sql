-- V18: Thoughtworks moved from Greenhouse to Ashby.
--
-- V12 featured Thoughtworks as GREENHOUSE/thoughtworks. That board is gone:
-- boards-api.greenhouse.io/v1/boards/thoughtworks/jobs returns 404 (checked
-- 2026-12-06), so every fetch fails and watchers see nothing. Their careers
-- site now embeds ashbyhq.com/thoughtworks, and the Ashby posting API
-- (api.ashbyhq.com/posting-api/job-board/thoughtworks) lists the same 39 jobs
-- as thoughtworks.com/careers. AshbyFetcher already handles that board.
--
-- Usual case: no ASHBY/thoughtworks row exists, so the Greenhouse row is
-- re-pointed in place. Its watches and matches follow it untouched, and
-- fetch health is cleared so the next poll starts fresh. Jobs fetched from
-- Greenhouse keep their old external ids; they are left to the 6-day TTL,
-- the same as V17 did with foreign jobs.
--
-- Edge case: someone already added ASHBY/thoughtworks. Then the Ashby row is
-- featured, the Greenhouse watches move onto it, and the Greenhouse row is
-- unfeatured. A user who already watches both keeps the Ashby watch, and their
-- Greenhouse watch is removed the way WatchlistController.remove() does it
-- (matches first, then the watch row), as V13 did.
--
-- Token is lower-case: the Ashby API answers to "thoughtworks".

-- 1. Re-point in place when there is no Ashby row yet ------------------------

UPDATE companies
SET ats_platform      = 'ASHBY',
    last_fetched_at   = NULL,
    last_fetch_status = NULL,
    last_fetch_error  = NULL
WHERE ats_platform = 'GREENHOUSE'
  AND board_token  = 'thoughtworks'
  AND NOT EXISTS (SELECT 1 FROM companies
                  WHERE ats_platform = 'ASHBY' AND board_token = 'thoughtworks');

-- 2. Make sure the Ashby row exists and is featured --------------------------

INSERT INTO companies (id, ats_platform, board_token, display_name, created_at, featured)
VALUES (gen_random_uuid(), 'ASHBY', 'thoughtworks', 'Thoughtworks', NOW(), true)
ON CONFLICT (ats_platform, board_token) DO UPDATE
    SET featured     = true,
        display_name = EXCLUDED.display_name;

-- 3. Merge a Greenhouse row that is still there (edge case only) -------------

-- Move each watch unless that user already watches the Ashby row.
UPDATE watched_companies w
SET company_id = a.id
FROM companies g, companies a
WHERE g.ats_platform = 'GREENHOUSE' AND g.board_token = 'thoughtworks'
  AND a.ats_platform = 'ASHBY'      AND a.board_token = 'thoughtworks'
  AND w.company_id = g.id
  AND NOT EXISTS (SELECT 1 FROM watched_companies w2
                  WHERE w2.user_id = w.user_id AND w2.company_id = a.id);

-- Whatever stays on the Greenhouse row duplicates an Ashby watch: remove it.
DELETE FROM matches m
USING watched_companies w
JOIN companies g ON g.id = w.company_id
WHERE g.ats_platform = 'GREENHOUSE' AND g.board_token = 'thoughtworks'
  AND m.user_id = w.user_id
  AND m.company_id = w.company_id;

DELETE FROM watched_companies w
USING companies g
WHERE g.id = w.company_id
  AND g.ats_platform = 'GREENHOUSE' AND g.board_token = 'thoughtworks';

UPDATE companies
SET featured = false
WHERE ats_platform = 'GREENHOUSE' AND board_token = 'thoughtworks';
