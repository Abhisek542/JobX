-- V19: Google-only accounts (new-features-plan.md §1, decisions D3/D4/D6/D8).
--
-- Password sign-up and sign-in are removed. A user is now identified by Google's
-- stable `sub` claim; the email is refreshed from the verified ID token on every
-- sign-in.
--
-- Every existing user is deleted (D3: they are all test accounts). The cascades
-- declared in V1 take each user's watches, filter profile and matches with it;
-- unsupported_board_requests.user_id becomes NULL (V6) and the requests stay.
-- Shared data (companies, jobs, tombstones) is untouched.
--
-- DEPLOY NOTE: this removes the ADMIN account too. Sign in with Google right
-- after the deploy and re-run the promotion SQL from production-deployment.md §6.

DELETE FROM users;

ALTER TABLE users DROP COLUMN password_hash;
ALTER TABLE users ADD COLUMN google_sub TEXT NOT NULL UNIQUE;

-- users.email keeps its V1 UNIQUE constraint and V7's LOWER(email) unique index.
