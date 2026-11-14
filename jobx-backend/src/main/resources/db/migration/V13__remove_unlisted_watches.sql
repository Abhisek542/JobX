-- V13: remove watches on boards that are not on the featured list.
--
-- The beta decision (beta-company-list.md, step 2): during the beta users
-- watch only the hand-checked companies V12 flagged. Watches on anything else
-- go. This is kept apart from V12 because it deletes user data.
--
-- It does exactly what WatchlistController.remove() does for each such watch:
-- first the user's matches on that board (routed through matches.company_id,
-- as MatchRepository.deleteByUserAndCompany does, so expired matches with a
-- null job_id go too), then the watch row itself.
--
-- Company rows and their jobs stay, as the remove path leaves them: with no
-- watcher left they are simply not polled (FetchScheduler only fetches boards
-- with an ACTIVE watch). If one is featured later, it starts warm.
--
-- The rule is generic (NOT featured), so it cleans any environment it runs in.

DELETE FROM matches m
USING watched_companies w
JOIN companies c ON c.id = w.company_id
WHERE NOT c.featured
  AND m.user_id = w.user_id
  AND m.company_id = w.company_id;

DELETE FROM watched_companies w
USING companies c
WHERE c.id = w.company_id
  AND NOT c.featured;
