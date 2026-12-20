# New features plan: Google-only sign-in, match digests, new companies

> Status (2026-12-19): agreed through a grilling session. **Planned, not implemented.** Nothing gets built until the user says so.

Three features:

1. **Google-only accounts:** sign up and log in with Google. Password accounts are removed.
2. **Match digest emails:** two emails a day through Resend, shipped with email turned off until there's a sending domain.
3. **New companies:** EA and IBM first, then Citi and Juspay after recon.

---

## 0. Decisions (and what they replace)

| # | Decision | Notes |
|---|---|---|
| D1 | The 2026-11-15 "no email" decision is **partly reversed: match digests only**, sent through **Resend**. | Still no verification email, password-reset email or magic links. |
| D2 | Only users with a **Google-confirmed email** get digests. | Since D4 makes every account a Google account, this ends up meaning every user. |
| D3 | Existing users are test accounts and are **wiped**. They sign up again with Google. | Watches, filter profiles and matches are deleted along with each user (`ON DELETE CASCADE`). `unsupported_board_requests.user_id` becomes NULL (the requests themselves are kept). |
| D4 | **Google-only.** Password register and login are removed. | Removes the email-collision takeover risk, stops us storing passwords, and ends registration enumeration (the accepted risk from audit #7). |
| D5 | **Google Identity Services button** on the frontend → `POST /auth/google` with the ID token → the backend verifies it and returns the **existing JobX JWT**. | No client secret, no server session, no redirect flow. The JWT, logout (`tokens_valid_after`) and route guards stay as they are. |
| D6 | Users are identified by Google's **`sub`**. The email is refreshed from the token on every login. | `email_verified` must be true. |
| D7 | ADMIN is still granted by **manual SQL** promotion. | No `JOBX_ADMIN_EMAILS` config. |
| D8 | The wipe and the schema change are in **one Flyway migration (V19)**. | Runs once per database, when that deploy ships. |
| D9 | Digest content: matches that are **`NEW`, job not expired, created since this user's last digest**. The **top 10 by score**, plus a "see all" link. **No minimum score. No email when there's nothing new.** | Uses the template in §2.4. |
| D10 | **Two slots a day: 09:00 and 22:00 IST.** Each slot covers matches since the previous digest. Hourly catch-up; at most one send per slot per user. | |
| D11 | **Hard cap of 90 sends a day** (configurable). Anything over the cap rolls into that user's next digest. | 90 × 30 = 2,700, under Resend Free's 3,000 a month and 100 a day. Practical beta ceiling: about 45 active users. |
| D12 | Digests are **on by default**. **No visible unsubscribe button** in the email. A hidden **`List-Unsubscribe` + `List-Unsubscribe-Post`** one-click header, plus an **"Email digests" toggle** in settings (one switch for both slots). | The header keeps the spam-report rate down. Without it, the only way out is "Report spam". |
| D13 | **There is no sending domain yet.** Everything is built, but sending stays behind `jobx.digest.email-enabled=false` until a domain is bought and verified in Resend. | Recommended later: send from a subdomain, e.g. `digest@mail.<domain>`. |
| D14 | Companies in two batches: **EA + IBM** (Avature) first, **Citi + Juspay** recon second. | Citi = Radancy/TalentBrew; Juspay = its own site. |

---

## 1. PR 1: Google-only auth

**Depends on:** the user creating an OAuth 2.0 **Web client** in Google Cloud Console.
- Authorized JavaScript origins: `https://job-x-ten.vercel.app` and `http://localhost:4200`.
- No redirect URIs are needed.
- The client ID is public config, not a secret.

### 1.1 Migration `V19__google_only_accounts.sql`
```sql
DELETE FROM users;                       -- D3: tester accounts; cascades to watches/profiles/matches
ALTER TABLE users DROP COLUMN password_hash;
ALTER TABLE users ADD COLUMN google_sub TEXT NOT NULL UNIQUE;
```
- `email` stays unique and case-insensitive (V7).
- Run the migration against a copy of the dev DB first to confirm the cascades.
- **⚠ Deploy note:** when this ships to prod, every user is deleted, including the admin. Sign in with Google right after the deploy and re-run the promotion SQL from the runbook.

### 1.2 Backend
- Dependency: `com.google.api-client:google-api-client` (`GoogleIdTokenVerifier`). It caches Google's public keys.
- Config:
  - `jobx.auth.google.client-id` (env `JOBX_GOOGLE_CLIENT_ID`).
  - `ProdConfigValidator` rule: it must be set in prod.
- `POST /auth/google { idToken }`:
  1. Verify the signature, `aud` = our client ID, `iss` ∈ {`accounts.google.com`, `https://accounts.google.com`}, not expired, `email_verified == true`.
  2. Look up the user by `sub`. If there isn't one, create it with role USER.
  3. Update `email` if it changed.
     - Edge case: if a different user already has that email, return 409 and log it. In practice this needs two Google accounts sharing one address, which shouldn't happen.
  4. Return the same `AuthResponse` JWT as today.
- Remove `POST /auth/register` and `POST /auth/login`, along with `RegisterRequest`, `LoginRequest`, the `PasswordEncoder` bean and the BCrypt usage. Keep `POST /auth/logout`.
- `SecurityConfig`: permit `/auth/google` in place of register/login.
- The `/auth/*` rate limiter covers `/auth/google`.
  - Known issue: the limiter is ineffective in prod until the proxy-IP problem (checklist D13) is fixed. That's tracked separately.
- While touching auth, also exclude `UserDetailsServiceAutoConfiguration`, which removes the prod log line "Using generated security password".
- Tests:
  - Verifier mocked: valid token, wrong `aud`, `email_verified=false`, expired token, new user, returning user, email changed.
  - Old endpoints return 404.

### 1.3 Frontend
- Load the GIS script (`https://accounts.google.com/gsi/client`) and render Google's button on the auth page. The register/login forms are removed.
- On the credential callback, `POST /auth/google` → store the JWT exactly as today (`auth.store.ts`).
- `environment*.ts` gets `googleClientId`.
- Check the Vercel CSP/headers allow `accounts.google.com`, both as a script and as a frame.
- Copy: "Sign in with Google". Remove password-related copy and validation.

### 1.4 Done when
- A new user can sign in with Google on localhost and on prod.
- Logout still revokes all tokens.
- Old password endpoints are gone.
- The tests are green.

---

## 2. PR 2: Match digests (email off by default)

**Depends on:** PR 1, because every user needs a confirmed email.

### 2.1 Migration `V20__digest_settings.sql`
```sql
ALTER TABLE users ADD COLUMN digest_enabled      BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE users ADD COLUMN last_digest_sent_at TIMESTAMPTZ;   -- null = never; first digest covers matches since signup
```
For the daily cap, either a small `digest_send_log (day DATE PRIMARY KEY, sent INT)` table, or a count of today's `last_digest_sent_at` values. Pick whichever is simpler when building it. A counter row is more robust across restarts.

### 2.2 Config (`jobx.digest.*`)
| Key | Default | Meaning |
|---|---|---|
| `email-enabled` | `false` | Master switch (D13). When false, nothing is sent and `last_digest_sent_at` **isn't advanced**. |
| `slots` | `09:00,22:00` | Times in `zone`. |
| `zone` | `Asia/Kolkata` | |
| `daily-cap` | `90` | D11 |
| `max-items` | `10` | D9 |
| `from` | (unset) | e.g. `JobX <digest@mail.example.in>` |
| `resend-api-key` | (unset) | env `JOBX_RESEND_API_KEY`. Secret. |
| `app-url` | `https://job-x-ten.vercel.app` | For the "See all" and apply links. |

`ProdConfigValidator` requires `from` and the API key **only when `email-enabled=true`**.

### 2.3 Scheduler
- `DigestScheduler`: `@Scheduled(cron = "0 5 * * * *", zone = "Asia/Kolkata")`, which runs hourly at :05.
  - Work out the most recent slot boundary, e.g. 09:00 today.
  - Due users: `digest_enabled` is true, and `last_digest_sent_at` is null or before that boundary.
  - So a missed 09:00 run (cold start or restart) is caught up at 10:05. Nobody gets the same slot twice.
- For each due user:
  1. Query matches where `status = NEW`, the job isn't expired, and `created_at > coalesce(last_digest_sent_at, user.created_at)`. Order by score descending, limit `max-items`, and also get the total count.
  2. If the count is 0, set `last_digest_sent_at = now` and send nothing (D9). This stops matches from an earlier window piling up in the next one.
  3. If today's sends have reached `daily-cap`, stop the run and log a WARN. Skipped users keep their old `last_digest_sent_at`, so their matches roll forward (D11).
  4. Send through Resend. On a 2xx, set `last_digest_sent_at = now` and increment the day counter. On failure, log it, leave the timestamp unchanged, and the next hourly run retries.
- Send one user at a time, so memory use stays flat on Render Free. No templating engine: build the HTML and plain-text bodies with simple string building and escape every value.
- `ShedLock` is not needed: there's one Render instance.

### 2.4 Email (template agreed 2026-12-19)
```
Subject: JobX: 7 new matches today

JobX: 7 new matches today
1. Backend Engineer, Juspay, Bengaluru (score 92) [Apply]
2. Java Developer, IBM, Pune (score 85) [Apply]
   …
   [See all your matches in JobX]
```
- `[Apply]` = the match's `applyUrl`. "See all" = `{app-url}/matches`.
- If the total is over 10, add "+N more" before "See all".
- The body has **no unsubscribe button** (D12).
- Headers:
  - `List-Unsubscribe: <https://<api>/digest/unsubscribe?t=<token>>`
  - `List-Unsubscribe-Post: List-Unsubscribe=One-Click`

### 2.5 Unsubscribe + settings
- `POST /digest/unsubscribe?t=…` (one-click, no login):
  - The token is an HMAC-signed `{userId, purpose:"unsub"}` with no expiry, signed with a key derived from the JWT secret.
  - It sets `digest_enabled = false` and returns 200.
  - A `GET` returns a tiny "You're unsubscribed" page and does the same thing.
- `GET/PUT /me/settings { digestEnabled }` (authenticated).
- Frontend: an "Email digests" toggle on the profile page. While `email-enabled=false`, show a hint like "Emails start once JobX's mail domain is live".

### 2.6 Going live later (not in this PR)
1. Buy a domain and verify a sending subdomain in Resend (SPF/DKIM, and DMARC `p=none` to start).
2. Set `JOBX_RESEND_API_KEY`, `JOBX_DIGEST_FROM` and `JOBX_DIGEST_EMAIL_ENABLED=true` on Render, then do a manual deploy.
3. Watch the first two slots' logs and the Resend dashboard (bounces and complaints).

### 2.7 Done when
- With the flag off: the scheduler runs, sends nothing, and doesn't move timestamps.
- With the flag on and Resend mocked: slot, catch-up, cap rollover, empty-window and failure-retry tests pass, and so do the token sign/verify and one-click unsubscribe tests.
- The settings toggle works.
- Memory stays under 512 MB during a slot (measure it).

---

## 3. PR 3: EA + IBM (batch 1)

**Depends on:** nothing, so it can run alongside PR 1. The migration number is whatever comes next at merge time (V21 if PRs 1 and 2 merge first).

| Company | Board (from the 2026-12-19 search; not tested yet) | Fetcher |
|---|---|---|
| Electronic Arts | `jobs.ea.com/en_US/careers/…`. The `/careers/JobDetail/<title>/<id>` layout looks like Avature. | `AvatureFetcher` |
| IBM | `ibmglobal.avature.net` | `AvatureFetcher` |

Steps:
1. Test each company on its own, following the `beta-company-list.md` "Candidate companies" process:
   - the board is live and is the right company
   - there are India roles
   - something was posted in the last 6 and 30 days
   - it fetches in JobX
   Record the results in that table.
2. EA: confirm the custom domain really is served by Avature and works with the existing fetcher, i.e. the board token or host form. If it doesn't, stop and report back.
3. IBM is a large global board. Check how many jobs a fetch returns and whether India filtering happens upstream or only after fetching.
4. **Re-measure memory** under `docker run --memory=512m` with NMT during a full cycle with both added, because prod idles at ~455 MiB after watches (see production-deployment notes).
5. Add both in a featured-companies batch migration, following the V14/V18 pattern.

**Done when:** both companies pass the checks, the migration is applied on a scratch DB, a full cycle runs under 512 MB, and the table is updated.

---

## 4. Recon: Citi + Juspay (batch 2, no code)

| Company | Board | Question to answer |
|---|---|---|
| Citi | `jobs.citi.com/job/<city>/<slug>/287/<id>`: Radancy (TalentBrew), with ~900+ India jobs | Is there a JSON or search endpoint (TalentBrew `search-jobs/results`), or an underlying ATS we already support? robots.txt? Bot wall? |
| Juspay | `juspay.io/careers`: their own site | Is the job list in the HTML/JSON-LD or behind an API? Can the generic crawler handle it **without Chromium** (it's off in prod)? |

Output: a short written result per company, added to the candidate table, ending in "build a fetcher (PR …)" or "drop", like Persistent/Zwayam. Fetcher PRs only if recon passes.

---

## 5. Order and open items

1. PR 1 (Google auth). **Blocked on the user creating the Google OAuth client ID.**
2. PR 2 (digest), after PR 1.
3. PR 3 (EA + IBM), in parallel.
4. Recon (Citi + Juspay), any time.

Deploys stay manual (`deploy.yml`). **Before deploying V19:** let any testers know their accounts will be removed.

Open, not decided here:
- Buying the domain (D13).
- Fixing the prod rate-limiter proxy-IP problem (checklist D13), which also affects `/auth/google`.
