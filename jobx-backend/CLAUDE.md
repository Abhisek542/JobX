
# Jobx — project context for Claude Code

Handoff doc from design work in claude.ai. Captures *decisions*, not just ideas —
read before writing code, don't re-litigate items marked DECIDED unless explicitly
asked to revisit. Detailed per-ATS API field notes live in `jobx-backend/docs/ats-api-reference.md`
(not loaded by default) — check that file before touching Lever/Ashby/Workable code.

## Implementation status (updated 2026-08-22)

Read this first — reflects actual verified backend progress, not design intent.

**Built and confirmed working:**
- Spring Boot scaffolded (Maven, Postgres via Docker), Flyway migrations ran, all 6 tables created.
- JPA entities: `User`, `FilterProfile`, `WatchedCompany`, `Job`, `Match` — multi-tenant `user_id` present from day one.
- `GreenhouseFetcher` fully implemented and verified against live Razorpay + PhonePe boards — real jobs fetched and deduped correctly.
- `FetchScheduler` runs every 30 min via `@Scheduled`, dedupes by `company_id + external_id`.
- `MatchScorer` ported to a Spring `@Service`, confirmed correct in isolation (test job scored 79 correctly via a temporary `/dev/test-score` endpoint).
- Real test data drove every verification below (FilterProfile for user
  `e373e792-5d4a-458f-98c1-3183eac63366`, watching Razorpay + PhonePe). **The dev
  database was truncated 2026-08-22** (see "Dev database reset" below) — every row
  count quoted in this file is historical; the DB is now empty.
- **Match-creation bug (below) fixed and verified 2026-07-18** — `/dev/backfill-matches` now correctly populates the `matches` table.
- **Phase 4 auth done and verified 2026-07-30** — JWT access-token-only (no refresh token, 7-day
  expiry), `POST /auth/register` + `POST /auth/login`, `BCryptPasswordEncoder`, no
  `UserDetailsService`/`AuthenticationManager` (deliberately skipped — login does a direct
  `passwordEncoder.matches()` check, and `JwtAuthenticationFilter` loads the `User` entity and
  sets it directly as the `Authentication` principal, so controllers bind it with
  `@AuthenticationPrincipal User user`). `users.role` column added (`USER`/`ADMIN`, migration
  `V2__add_user_role.sql`), provisioned early to avoid a second migration later. **Since
  2026-11-21 (prod deploy PR 2) it is enforced:** `/admin/**` and `/dev/**` require
  `ROLE_ADMIN` (403 in the `ApiError` shape for a signed-in `USER`); every other route except
  `/auth/**` and `/error` needs any signed-in user. Nothing in the app can grant `ADMIN` — the
  first admin is promoted by SQL only (`production-deployment.md` §6). The V2 migration's own
  comment still says role is unenforced; leave it (Flyway checksums).
  `WatchlistController`/`MatchController` no longer take `userId` as a query param — swapped for
  the real authenticated principal, closing the last item from step 4's build-order note below.
  **Gotcha hit and fixed during verification:** a `ResponseStatusException` (e.g. 409 on duplicate
  register) triggers an internal Spring forward to `/error`; without permitting that path too,
  `AuthorizationFilter` denies the forward for anonymous callers and the 401 entry point silently
  overwrites the real status/body. Any future custom `exceptionHandling()` work should keep
  `/error` in mind.

**FIXED (2026-07-18) — was blocking Phase 2/3:**
`matches` stayed at 0 rows despite 73–93 real jobs and a valid FilterProfile. The
previous note here suspected `WatchedCompany.user` resolution (i.e. a `Job` failing to
resolve back to its watching user) — **that lead was wrong.** Checked directly against
the DB: `watched_companies.user_id` matched `filter_profiles.user_id` exactly, so that
link was never broken.

The real cause: `MatchScorer` used plain `.contains()` substring matching for
`excludeWords`, not word-boundary matching. Razorpay/PhonePe job descriptions all share
boilerplate "About us" text ("one of india's **leading** full-stack...", "this is where
**interns** question CXOs...") that contains `"lead"` and `"intern"` as substrings —
two of the exclude words in the test FilterProfile. Every single fetched job matched at
least one exclude word via this boilerplate and got hard-excluded before keyword
scoring even ran, silently zeroing the `matches` table with no exception (exclusion is
working-as-coded, not an error).

Fix: `MatchScorer.score()` now matches `excludeWords` and `keywords` via a
word-boundary regex helper (`containsWord`, `\bword\b`) instead of `.contains()`. Also
resolves the "Java matches inside JavaScript" bug noted below in the same fix, since
it's the same substring-matching root cause on the keyword side. Verified: backfill
went from 0 → 4 real matches against the live 73-job dataset, all word-boundary-correct.

Two temp debug endpoints on `DevController` support this, delete once the feature has
real CRUD endpoints: `POST /dev/backfill-matches`, `POST /dev/test-score?jobId=&userId=`.

**Step 3 (multi-ATS fetchers) done and verified 2026-08-02** — user reversed the
2026-07-30 deferral and pulled step 3 back ahead of the Angular dashboard. All three
fetchers (`AshbyFetcher`, `LeverFetcher`, `WorkableFetcher`) implemented and verified
against live boards (Aspora 18 jobs / FamPay 14 / Sprinto 29 / Apna 96 after
shortcode dedup; 124 real matches scored for the `phase3-verify@jobx.dev` test user,
zero duplicates on re-fetch). Workable needs a two-call list+detail design — full
field notes and quirks (Lever's multi-field description assembly, Workable's
duplicate-shortcode list rows, dead Postman board) are in `jobx-backend/docs/ats-api-reference.md`.
`parseExperience` was hoisted out of `GreenhouseFetcher` into the shared
`ExperienceParser`. First unit tests added: fixture-based mapping tests per fetcher
under `src/test/java/com/jobx/fetcher/`, real captured API responses in
`src/test/resources/fixtures/`.

**Backend P0 slice from `V1_IMPROVEMENTS.md` done and verified 2026-08-02** (that
file is the adopted improvement scope — read it alongside this one):
- **FilterProfile CRUD**: `GET/PUT/DELETE /profile/filter` (`FilterProfileController`).
  PUT upserts; lists trimmed/deduped case-insensitively via `TextLists`; ≥1 keyword
  required; `expMin <= expMax` enforced. This closed the "profiles only via manual
  SQL" gap.
- **Error contract**: every non-2xx response is `ApiError`
  `{status, code, detail, fieldErrors?}` via `GlobalExceptionHandler`
  (`@RestControllerAdvice`); `@Valid` on all request DTOs (manual null/blank checks
  in controllers removed). The 401 entry point and the 429 limiter hand-write the
  same JSON shape — keep them in sync if `ApiError` changes. Since 2026-09-19 the
  advice also covers the exceptions Spring itself throws before a controller runs
  (see the FIXED entry below). Two rules when editing it: **an exception class may
  appear in exactly one `@ExceptionHandler` list here** — a duplicate is an
  `IllegalStateException: Ambiguous @ExceptionHandler method mapped for …` at context
  refresh, which is also why this advice must never extend
  `ResponseEntityExceptionHandler` (its `handleException` already claims
  `MethodArgumentNotValidException` and `HttpMessageNotReadableException`) — and an
  unknown path returns **401, not 404, for an anonymous caller** on purpose; don't
  "fix" it.
- **Prod safety**: no default profile (security audit 2026-11-14 #1/#2 —
  `spring.profiles.default: dev` was removed). Local runs opt in: `./mvnw
  spring-boot:run` activates `dev` via pom.xml; IDE run configs need
  `SPRING_PROFILES_ACTIVE=dev`. All committed fallbacks (DB `jobx/jobx`, dev JWT
  secret) live in `application-dev.yml` only; elsewhere `JOBX_DB_URL`,
  `JOBX_DB_USERNAME`, `JOBX_DB_PASSWORD` and `JOBX_JWT_SECRET` are required and
  `JwtService` refuses a missing/default secret. `DevController` is
  `@Profile("dev")` and `/dev/**` needs an ADMIN Bearer token even in dev.
  `AdminController` (every profile): `POST /admin/fetch` starts a full fetch cycle in the
  background → 202, or 409 while one (scheduled or manual) is already running —
  `FetchScheduler` holds a JVM-local cycle lock (`startCycleInBackground`), and a scheduled
  tick that finds a cycle running skips. `RateLimitFilter` throttles `/auth/*` per IP
  (10/min default, `jobx.auth.rate-limit.*` props) with 429 + Retry-After.
  In-memory, single-instance. Behind a proxy, `application-prod.yml` sets
  `server.forward-headers-strategy: native` so the remote address is the client's.

**Manual "Check now" backend done 2026-08-02** (first P1 item pulled forward, per user
request): `POST /watchlist/{id}/fetch` — same fetch/dedup/scoring flow as the
scheduler (`FetchScheduler.fetchCompany` is now public and returns
`FetchResult`; as of 2026-08-15 that record is
`(newJobs, newMatchesForOwner, failed)` and the endpoint returns 502 when the
board is unreachable), 404 for non-owned, 409 for non-ACTIVE,
429 during the per-company cooldown (rides on `last_fetched_at` — no new state;
`jobx.fetch.manual-cooldown-ms`, default 5 min). Response feeds the dashboard
button's "Checked just now; N new matches" / "No new roles" text. A global
"Refresh all" was deliberately NOT built — needs a stricter cooldown first because
Workable boards fan out into per-job detail requests.

**Backend hardening pass done and verified 2026-08-15** — full audit of backend
functionality; six defects found, five fixed, one left open (below). Test suite
went 34 → 77. Every fix verified live against the dev Postgres and real boards, not
just unit-tested. The theme across all of them: these failed *silently*, the same
shape as the 07-18 match-creation bug.

- **`MatchScorer` silently ignored symbol-edged keywords.** `containsWord` wrapped
  the keyword in `\b...\b`, and a `\b` can never be satisfied when the keyword's
  first or last character isn't a word char — so `C++`, `C#` and `.NET` matched
  **nothing**. A .NET or C++ user got an empty feed with no error anywhere. Fix:
  assert a boundary only on the side that actually ends in a word char
  (`(?<!\w)` / `(?!\w)` applied conditionally). Intended side effect: `.NET` now
  also matches `ASP.NET`, `C++` matches `C/C++` — what a job seeker means. Proven
  by reverting the fix: exactly the 5 symbol tests fail, the other 24 pass on both.
- **No HTTP timeouts on any ATS call.** `WebClientConfig` set only
  `maxInMemorySize`, and every fetcher `.block()`s. A board that accepted the TCP
  connection and never answered parked the scheduler thread forever and no later
  company was ever polled again. Now connect 10s / response 60s via `jobx.http.*`.
- **Fetch failure was indistinguishable from "no new jobs".** Every fetcher
  swallowed its own exception and returned an empty list while the scheduler still
  stamped `last_fetched_at` — a board 404ing for a week read as "checked just now,
  nothing new". Now: new `AtsFetchException`; `AtsFetcher.fetch` **throws** instead
  of swallowing (an empty list means the board genuinely is empty; a missing `jobs`
  array, or Lever's object-shaped error body, is a failure); migration
  `V3__add_fetch_health.sql` adds `last_fetch_status` + `last_fetch_error`;
  `WatchedCompanyResponse` exposes `lastFetchStatus`, with the raw cause kept
  server-side per `V1_IMPROVEMENTS.md`. This closes the P1 "Watchlist fetch health"
  item and is what the mockup's "Refresh issue" state renders from.
- **`fetchAllCompanies` wrapped every company's HTTP calls in one transaction.**
  Now non-transactional, calling `fetchCompany` through its own proxy
  (`ObjectProvider<FetchScheduler>` — self-invocation would skip `@Transactional`),
  so each company commits independently and a mid-cycle failure can't roll back
  companies already done. Satisfies the V1 acceptance item "a fetch error for one
  company never stops the next" (verified live: bogus board recorded FAILED while
  all six real boards recorded SUCCESS in the same cycle).
- **Workable: one transient detail-call failure poisoned a job permanently.** The
  job was persisted with a null description, and the N+1 guard then skipped it on
  every later cycle *because it now existed* — so it could never be repaired. Now
  the job is skipped on detail failure, stays absent, and the next cycle retries it.
  Deliberate trade-off: a posting whose detail endpoint is durably broken stays
  invisible rather than appearing with a wrong score.
- **No CORS configuration at all** — a hard step-5 blocker, since the Angular app is
  a separate origin. `SecurityConfig` now has an explicit allow-list
  (`jobx.cors.allowed-origins`, default `http://localhost:4200`, never `*`;
  `allowCredentials` false because auth is a bearer token the app attaches itself).
  `RateLimitFilter` now skips `OPTIONS` so a browser preflight can't spend a user's
  login budget.

**API changes the Angular build must handle:**
- `POST /watchlist/{id}/fetch` can now return **502** when the board is unreachable
  (it previously returned a cheerful `200 {newJobs: 0}`). 404/409/429 unchanged.
- `WatchedCompanyResponse` gained `lastFetchStatus`: `SUCCESS` / `FAILED` / `null`
  (never checked yet).
- `FetchScheduler.FetchResult` is now `(newJobs, newMatchesForOwner, failed)` —
  construct via `FetchResult.success(...)` / `FetchResult.failure()`.
- **V4 (2026-08-23):** response JSON shapes are unchanged, but `POST
  /watchlist/{id}/fetch` inside the (now board-wide) cooldown returns **200
  `{newJobs: 0, newMatches: 0}`** after a recent successful check instead of 429
  (429 still fires after a recent FAILED attempt) — the dashboard's existing
  "no new roles" rendering already covers it. `companyName` everywhere is the
  canonical shared name (first adder's), not necessarily what this user typed.
  Adding a watch on a board another user already watches yields matches
  immediately (backfill) — no fetch needed first.

**FIXED (2026-08-23) — the shared-companies rework (fix B), migration `V4__companies_table.sql`.**
The former OPEN DEFECT: `jobs.company_id` referenced `watched_companies(id)`, so
jobs were keyed per *watch row* while `scoreForAllWatchers` fanned each new job
out to every user watching the same platform + token — N watchers meant N fetches
per cycle, N stored copies of every posting, N² matches, and one user's unwatch
cascading away other users' matches (APPLIED state included). Abhisek chose
**fix B (structural)** over fix A, with three sub-decisions: canonical company
display name (first adder's name wins, later names discarded), manual "Check now"
during a shared cooldown returns **200 with zeros** after a recent SUCCESS (429
only after a recent FAILED), and an **additive V4** migration rather than a V1
rewrite. What changed:
- New `Company` entity/table keyed `UNIQUE (ats_platform, board_token)`; `jobs`
  re-parented onto it; `watched_companies` slimmed to a pure join row
  (user, company, status) with `UNIQUE (user_id, company_id)`. Fetch health
  (`last_fetched_at`/`last_fetch_status`/`last_fetch_error`) moved to `companies` —
  fetching is a board property now, shared by all watchers.
- `FetchScheduler` iterates `CompanyRepository.findAllWithActiveWatchers()` (one
  fetch per board per cycle) and `fetchCompany(Company, User requester)` counts
  owner matches for the manual endpoint. Scoring extracted to **`MatchingService`**
  (`scoreForActiveWatchers` / `backfillForWatcher` / `scoreAndSave`) — the only
  place Match rows are created. The watcher query is ACTIVE-only, which finally
  makes PAUSED actually pause (pre-V4 the `findAll()` fan-out ignored status).
- `POST /watchlist` get-or-creates the shared Company and **backfills** the new
  watcher against jobs the board already has (pre-V4 that happened by accident via
  per-row re-fetch; without explicit backfill a second watcher's feed stays empty).
  `DELETE /watchlist/{id}` deletes only the caller's matches explicitly
  (`MatchRepository.deleteByUserAndCompany`) — nothing cascades from a watch row
  any more. Orphaned companies (all watchers gone) are deliberately kept: the
  scheduler skips them, and re-adding starts with a warm job history.
- V4's collapse logic dedupes existing job copies (survivor = earliest
  `first_seen_at`) and collapses each user's matches across copies keeping the
  highest-precedence status (APPLIED > SEEN > DISMISSED > NEW). The migration
  needs a transaction (ON COMMIT DROP temp tables) — Flyway provides one; use
  `psql -1` when applying by hand.
- **Verified three ways**: (1) dry-run against a scratch copy of the real dev DB —
  the defect was live (2 users on the Razorpay board, all 25 postings stored
  twice): 643 → 618 jobs, all 158 matches survived, zero orphans; (2) the seeded
  collision fixture `db/seed/migration-collapse-fixture.sql` (APPLIED-vs-NEW on
  duplicate copies) — every expectation in that file held; (3) live E2E on the
  migrated dev DB: cycle logs "13 companies" for 14 watch rows, a third user
  watching Razorpay under a different typed name got the canonical name + an
  instantly backfilled feed with zero re-fetch, "Check now" inside the shared
  cooldown returned 200-with-zeros, and their unwatch removed only their own
  matches (other users' 158 intact, jobs still 618). Pre-migration `pg_dump` is in
  a session scratchpad (`jobx-pre-v4-backup.sql`) — treat as ephemeral.
- Test suite 77 → 93 (`FetchSchedulerSharedJobsTest`, `MatchingServiceTest`,
  `WatchlistControllerSharedCompanyTest`, reworked health/fetch tests). Gotcha
  worth remembering: Hibernate rejected `@Query` enum literals written as
  `com.jobx.entity.WatchedCompany.CompanyStatus.ACTIVE` at *startup*, not in unit
  tests (mocked repos never validate JPQL) — status enums are now bound as
  parameters behind `default` methods. JPQL mistakes only surface on app start.

**Known gaps found 2026-08-15, deliberately not fixed** (recorded so they aren't
re-discovered): `MatchStatus` has no `SAVED`, but the mockup has a "Saved" filter
pill; `MatchResponse` still lacks `location`/`platformPostedAt`/description excerpt
(V1 P1 item); `GET /matches` returns everything including `DISMISSED`, unpaginated,
and relies on `open-in-view` for lazy `job.company` (N+1 per feed load);
`AuthController.login` skips bcrypt for unknown emails, so response timing still
distinguishes registered emails; fetchers use `asText("")` for the
NOT NULL `title`/`apply_url` columns rather than skipping malformed records.

**Step 5 (Angular dashboard) built and live-verified 2026-08-15** — lives in the
sibling `jobx-frontend/` module, committed as `implementing-frontend` (ee1bcfb).
Closes the P0 Angular items from `V1_IMPROVEMENTS.md` (empty/error states, feed
search/sort/filter, save-apply flow).

- **Stack**: Angular 21, standalone components, signals + `OnPush`, **no NgRx**.
  Routes lazy-load behind `authGuard`; `guestGuard` keeps a signed-in user off
  login/register. `authInterceptor` attaches the bearer token on the way out,
  `errorInterceptor` maps the `ApiError` shape on the way back.
- **Layout**: `core/` (api clients · DTO models · interceptors · guards · stores) ·
  `features/` (dashboard · matches · watchlist · profile · auth) · `shared/`
  (layout · feed · rail · overlays · ui) · `styles/` (token SCSS).
- **One source of truth for the feed**: a single `signal` holds it, while filtered,
  searched, sorted, paged and the pill counts are all `computed`
  (`features/dashboard/feed.store.ts` + `feed-logic.ts`), so no two views of the
  feed can drift. Fixed order of operations: filter → search → sort → paginate.
  Pill counts always reflect the whole feed, never the current page.
- **Theme mechanics — the two items flagged "unspecified" in UI reference are now
  settled**: `data-theme` on `<html>`, toggled from the action bar, persisted to
  `localStorage` under `jobx-theme`, defaulting to `prefers-color-scheme` until
  the user chooses. Device-local, no backend field. Every colour resolves through
  a custom property in `styles/_tokens.scss` — a hardcoded colour in a component
  is a bug, and that rule is what makes the toggle total.
- **Pagination is client-side**, 10/page, URL-backed (`/dashboard?page=3`), resets
  to page 1 on any search/filter/sort change, and clamps when the list shrinks so
  dismissing the last card never lands on an empty page. It has to be client-side:
  `GET /matches` takes no query parameters. Don't build UI implying the server
  paginates until `GET /matches?page=&size=` actually exists.
- **`SEEN` means "the user explicitly saved this"; opening a card does NOT mutate
  status.** This resolves the "`MatchStatus` has no `SAVED`" gap listed above —
  Save maps to `SEEN`, and auto-marking on open would quietly pack the "Saved"
  filter with every role merely glanced at, making that filter a lie. Revisit if
  the backend ever gains a real bookmark flag.
- **Tests**: 37 pure-logic unit tests under **Vitest** — not Karma, which is
  deprecated in Angular 21 and no longer the `ng new` default. No DOM tests.
- **Verified live against the running backend**, not mocked: register → set filter
  profile → watch four real boards → fetch → 99 real matches scored. Confirmed
  save/applied/dismissed persist across a reload · `?page=N` survives refresh and
  resets on filter change · manual "Check now" renders 200 / 429 / 502 distinctly ·
  a duplicate company surfaces the 409 · a brand-new account gets the onboarding
  state rather than an error from the `GET /profile/filter` 404. **Not** visually
  verified: the ≤1280px and ≤900px breakpoints — the automation browser window
  could not be resized, so those media queries are ported verbatim from the mockup
  and have never been seen rendered.
- **Honesty constraints are enforced in the UI** (`jobx-frontend/docs/uiux_plan.md`
  §7) — the dashboard never invents data the API cannot back: no location, no
  description excerpt, no employer posting date, no verified badge, because
  `MatchResponse` carries none of them. "Found 3h ago" is `createdAt`, i.e. when
  *Jobx* first saw the role, and is never labelled as the employer's posting date.
  Company logos are initials on a hue derived from the name — no logo service is
  called. A failed board reads "Refresh issue · last tried 12m ago", not "last
  worked", because `FetchScheduler.recordFailure` stamps `lastFetchedAt` on failed
  attempts too, making that timestamp the last *attempt*.

**Dev database reset 2026-08-22** — `TRUNCATE users CASCADE` wiped all five test
accounts (17 watches, 648 jobs, 566 matches) to re-run the app end-to-end from a
clean slate. The cascade behaved exactly as `V1__create_schema.sql` declares:
`users` → `filter_profiles` / `matches` / `watched_companies` → `jobs`.
`flyway_schema_history` was deliberately left alone (3 migrations), so the app
restarts against the existing schema with no re-migration. A `pg_dump` was taken
first, but it lives in a session scratchpad outside the repo — treat it as gone.
Every row count quoted anywhere in this file is now historical.

**Profile-save rescore done and live-verified 2026-08-23** — closes the
"PUT /profile/filter doesn't rescore" gap, found live the same day: user
`test1@pilot.com` had 352 jobs, a valid profile and **0 matches**, because the
profile was saved 3 minutes *after* Razorpay/Phonepe were first fetched and
matching only ever ran on new jobs and on watch-add backfill (the third
silent-zero-feed bug, same shape as 07-18 and the C++ one). Two parts:
- `MatchingService.rescoreForWatcher(user, profile)` (`@Transactional`), called
  from `FilterProfileController.upsert` after every save. Per job of each
  **ACTIVE** watch: passes+no match → create NEW; passes+match → refresh
  `score`/`matchedKeywords` keeping status and `createdAt`; fails+NEW → delete;
  fails+SEEN/APPLIED/DISMISSED → **kept untouched** (user history, stale score
  and all). PAUSED watches skipped, same rule as the fetch fan-out. New derived
  query `MatchRepository.findByUserAndJob_Company`. PUT's response shape is
  unchanged — counts are only logged.
- Live-verified on 8081 against the dev DB: fresh user → watch Razorpay (0
  matches, bug reproduced) → PUT profile → **4 matches instantly**, no fetch;
  narrowed the profile → 3 stale NEW matches deleted, survivor's score
  refreshed 65 → 100. Test suite 93 → 102 (6 rescore tests in
  `MatchingServiceTest`, new `FilterProfileControllerTest`).
- The same investigation showed the exclude words `lead`/`sales`/`support`
  hard-excluded **345 of 352** real jobs ("support" alone appears in 326
  descriptions) — working as designed, but generic English excludes gut the
  feed; a UX warning for high-kill excludes may be worth a future P2.

**FIXED (2026-08-29) — matches created but never rendered.** Reported as "new
user adds a company and the matching jobs never show up". The backend was
correct all along: the DB proved `POST /watchlist` backfilled 6 matches **90 ms
after** the watch row was created. The frontend never reloaded the feed.
`FeedStore` is a root singleton whose `load()` no-ops once `loaded` is true, and
the only forced reloads were unwatch, the error-retry button, and `checkNow`
*when `newMatches > 0`* — but a backfill is not a fetch and never counts toward
`newMatches`, so for a board another user already watches (`200` with zeros from
the shared cooldown) nothing ever refreshed. Fixes:
- `WatchlistStore.add()` now reloads the feed. This is the actual bug.
- `checkNow(company, {quietWhenNothingNew})` suppresses only the "no new roles"
  toast for the auto-check fired right after an add — it otherwise contradicts
  the backfilled matches landing in the feed at that same moment.
- The add-company modal branches on `lastFetchStatus === null` so it only
  promises "running the first check now" for a board Jobx has genuinely never
  checked.
- `FilterProfileStore.save()` reloads too — `PUT /profile/filter` runs
  `rescoreForWatcher` server-side and no frontend path was picking that up.
- **Also fixed, uncommitted in the working tree at the time:** the manual-fetch
  cooldown in `WatchlistController.fetchNow` had `if (sinceMs < manualCooldownMs)`
  commented out with its inner branches left live, so every already-fetched board
  returned 200-with-zeros *forever* (never re-fetching) and every FAILED board
  threw 429 with a negative retry time. `WatchlistControllerFetchTest` was
  catching this — it errored with the broken version and passes 7/7 with the
  guard restored.

**PhonePe left Greenhouse (found 2026-08-29).** Token `phonepe` 404s at the API
and on the board pages; it genuinely worked on 2026-08-23 (68 jobs stored with
`job-boards.greenhouse.io/phonepe` apply URLs). They are now on **SmartRecruiters
as `PHONEPELIMITED`**. The dead `GREENHOUSE/phonepe` company row was deleted;
re-add PhonePe through the UI as SMARTRECRUITERS. A board dying is normal
attrition — the 502 + "Refresh issue" health state handled it exactly right.

**Dev database jobs truncated 2026-08-29** on Abhisek's instruction: `TRUNCATE
jobs CASCADE` (393 jobs → 0, cascading 133 matches → 0), the dead PhonePe row
deleted (9 → 6 watch rows), and every company's fetch health cleared so boards
refill from a clean slate. Users, profiles and watches were kept. A `pg_dump`
was taken to a session scratchpad first — treat it as gone.

**Job TTL done and live-verified 2026-08-29 (migration `V5__job_ttl.sql`).**
Rationale is the product thesis: Jobx exists to get a user onto the careers page
before the aggregators, so a posting past the window has already lost that race
and storing it is waste. **Six days, clocked on the ATS's own posting date**
(`platform_posted_at`, falling back to the NOT NULL `first_seen_at`).
`jobx.retention.job-ttl-days: 6`, swept daily by `JobRetentionSweeper`.

The naive version of this is a trap, and the design is mostly about avoiding it.
Dedup is `existsByCompanyAndExternalId` against the jobs table, so deleting a
posting that is **still listed on the board** means the next poll re-inserts it
as brand new — re-scored, re-notified, swept again the next night, forever, and
each round wiped APPLIED state through `matches.job_id ON DELETE CASCADE`. So
expiry is two things:
- an **`expired_jobs` tombstone** (company + external_id + posted_at, nothing
  heavy) that outlives the job row and carries the dedup decision. `FetchScheduler`
  loads the set once per board — not per job; Bosch is 4,774 postings — and skips
  tombstoned ids.
- `matches.job_id` is now **NULLABLE with ON DELETE SET NULL**. Abhisek's call:
  NEW and DISMISSED matches are deleted with the posting; **SEEN (saved) and
  APPLIED are kept** as the user's own history, losing only their job pointer.
  That is why `matches` now denormalizes `company_id` (a real FK — companies
  outlive jobs, and unwatch cleanup must still reach expired rows), `job_title`
  and `apply_url`, and stamps `job_expired_at`. `MatchResponse` gained
  `expiredAt` and its `jobId` can now be null; the card renders "No longer
  listed · closed 2d ago" rather than presenting a dead posting as live.
  **Anything reading `match.getJob()` must null-check it.**
- Live-verified end to end: 6 jobs aged to 9 days → sweep logged "6 jobs deleted,
  4 matches dropped, 2 kept as saved/applied history", 6 tombstones written, the
  APPLIED and SEEN rows survived with `job_id` null and `job_expired_at` set —
  and **re-fetching the board, all 6 postings still live on it, returned
  `newJobs: 0`**. That last check is the one that matters.

**SmartRecruiters fetcher done and live-verified 2026-08-29.** Fifth platform;
`AtsPlatform.SMARTRECRUITERS`, registry-routed like the rest. Two-call design
(list has neither description nor apply URL). Verified against PhonePe
(6 postings, descriptions 2.4k–5.4k chars, experience parsed, clean
`postingUrl`s) and Bosch (4,774, the pagination case). Two quirks drove the
design and are written up in `docs/ats-api-reference.md`:
- **`limit` is silently capped at 100** — ask for 500, get 100 and a cheerful
  `"limit":100`. One call against Bosch would return 2% of the board and look
  successful. Pages on `offset`.
- **A bogus token returns `200 {"totalFound":0,"content":[]}`, never 404** —
  alone among the five platforms, which breaks `AtsFetcher`'s "empty means
  genuinely empty" contract. New `AtsFetcher.validateBoard` (default no-op,
  overridden only here) runs from `POST /watchlist` when creating a company
  nobody watches yet and rejects a typo with **400**; it is deliberately NOT
  enforced in `fetch`, so a real board with no current openings keeps working.
  Verified: `PHONEPELIMTED` → 400 with no junk company row left behind,
  `PHONEPELIMITED` → 201 then 6 jobs / 6 matches.

Test suite 102 → 120 (`JobRetentionSweeperTest`, `SmartRecruitersFetcherTest`,
two new tombstone cases in `FetchSchedulerSharedJobsTest`).

**Add-company resolution done and live-verified 2026-09-06 (migration
`V6__unsupported_board_requests.sql`).** The form asked for `companyName`,
`atsPlatform` and `boardToken`; a user knows the first. "ATS platform" means
nothing to a job seeker, and the token is opaque, **case-sensitive**, and often
not the company name (`razorpaysoftwareprivatelimited`, `Sprinto`,
`PHONEPELIMITED`). Now one field takes a name, a website or a careers link, and
`CompanyResolver` (new `com.jobx.resolve` package) works the board out through
four strategies, cheapest first, stopping at the first that yields anything
(**superseded 2026-10-31 by the two explicit modes of PR A**, see "Add-company
improvements" below):

1. **CATALOG** — `companies` has been a registry of proven boards since V4, so a
   typeahead over it (`GET /companies/search`) needs no network and no guessing.
   Seeded from the verified pairs in `docs/ats-test-data.md` via
   `db/seed/company-catalog.sql` (orphan rows: the scheduler skips boards with no
   ACTIVE watcher, so they cost nothing until someone adds one).
2. **URL** — the input is itself an ATS link; `AtsUrlParser` reads the token out.
3. **SNIFF** — `SafeUrlFetcher` GETs the careers page and the same patterns run
   over the HTML.
4. **PROBE** — `SlugCandidates` derives tokens from the domain label or name (in
   both cases, since Lever/Ashby 404 on the wrong one), and `BoardProbe` asks the
   APIs in parallel which is real.

**3 and 4 are complementary, not redundant** — measured live, each alone resolved
about half the companies tried, together all of them. Sniffing is the only thing
that recovers Razorpay's token; probing is the only thing that finds Atlan and
FamPay, whose careers pages render the board in JavaScript. Atlan's page names
Ashby only in a CSP header, which is kept as a **platform hint** and narrows the
probe from five platforms to one. **Regional hosts are not optional**: Groww
links `job-boards.eu.greenhouse.io/groww`.

- **The rule that makes guessing safe: a board counts only if it has ≥1 live
  role.** Verified live, `apply.workable.com/api/v1/widget/accounts/razorpay`
  returns `{"name":"Razorpay","jobs":[]}` — and the same for groww, atlan, meesho
  and sprinto, none of them Workable customers. The echoed *name* makes a wrong
  token look confirmed, so only a live posting is trusted. That still cannot tell
  a "porter" board from a different Porter, which is why every candidate is shown
  with **real job titles** and confirmed by a human before anything is written.
  Resolution is read-only; `POST /watchlist` is **unchanged** and is what watches
  a board, so the manual path, its tests and the `docs/ats-test-data.md` curl
  workflow all still work.
- **`AtsFetcher` gained `previewBoard`** (one cheap list call → display name where
  the API gives one, job count, sample titles), implemented by all five fetchers.
  `validateBoard` is now a default that rejects a zero count — so **every**
  platform validates at add time instead of only SmartRecruiters. Two
  silent-acceptance bugs closed, both verified as live 400s: `WORKABLE`/`razorpay`
  (the ghost account) and any bogus Greenhouse/Lever/Ashby token, all of which
  used to sit on the watchlist looking healthy and never produce a job.
- **SSRF**: `SafeUrlFetcher` fetches only the URL it is given (since PR A the resolver
  may also hand it up to 3 same-site careers links, one hop), http/https
  only, rejects every non-public address for **every** resolved IP, and follows
  redirects **by hand** re-checking each hop — leaving Netty's own redirect
  handling on would let a public URL bounce into 127.0.0.1 or a metadata
  endpoint. `PrivateAddressGuard` covers what Java's predicates miss (IPv6
  `fc00::/7`, `0.0.0.0/8`, CGNAT). DNS rebinding was closed 2026-11-15 (see the
  security audit entry).
  `RateLimitFilter` now carries per-prefix budgets and throttles
  `/watchlist/resolve` separately from `/auth/*`.
- **Dead ends are recorded**, not just refused: `POST /watchlist/unsupported`
  writes to `unsupported_board_requests` so "which ATS next" is answered by demand
  (Workday/Rippling/BambooHR still get the honest "unsupported" state). The modal
  keeps manual entry behind a collapsed **Advanced** section.
- Frontend: `add-company-modal.ts` is a four-step rewrite (input → resolving →
  confirm → dead-end) with a debounced catalog typeahead. The 2026-08-29
  feed-reload behaviour on success is preserved verbatim.
- **Live-verified in the browser end to end**: paste `razorpay.com/jobs` → card
  shows "Greenhouse · 24 open roles" with three real titles and "Found on their
  careers page" → Watch → feed reloads with 7 scored matches. Also confirmed:
  typeahead on "Atl", `Sprinto` resolving to the capital-S token (30 roles),
  Atlan's hint-narrowed probe, the Zoho dead end recording a row, and 400s for
  `127.0.0.1`, `169.254.169.254` and `file://`. Two defects found *by* that live
  pass and fixed: duplicate candidates when a board answers to two spellings
  (Ashby serves Atlan at `atlan` and `Atlan`), and catalog rows with no stored
  jobs showing "0 open roles" — they now fall back to a live preview.
- Test suite 120 → 203. New: `AtsUrlParserTest` (real careers-page HTML fixtures
  for Razorpay/Groww/Atlan), `SlugCandidatesTest`, `SafeUrlFetcherTest`,
  `BoardProbeTest`, `CompanyResolverTest`, `GreenhouseFetcherTest`, plus
  `previewBoard` cases on every fetcher.
- Also fixed in passing: `getOrCreateCompany` now falls back to a
  case-insensitive token lookup, so a user typing the other casing joins the
  existing board instead of creating a second `companies` row for it.

**Feed grouped by company done and live-verified 2026-09-12.** Replaces
`Sort by: Company`, which is **removed** from `SortMode`. As a flat sort it
only interleaved cards alphabetically: it clustered a company's roles without
separating them, let the 10/page slice cut through the middle of a company,
ranked by a letter nobody cares about, and still could not answer "show me only
this company" (the only workaround was typing the name into free-text search).
- **Backend, two lines**: `MatchResponse` gains `companyId` and
  `WatchedCompanyResponse` gains `companyId`. Both read through an association
  the DTO already dereferenced, so neither costs a query. The second one matters
  because `WatchedCompanyResponse.id` is the **watch row** id — without a
  company id on both, the feed's groups could only be joined to board health by
  display name. No new endpoint; `GET /matches` is still param-less.
- **Grouping keys on `companyId`, never `companyName`** — the name is
  `Company.displayName` (first-adder-wins) and two boards can share one.
- **The grouped view paginates COMPANIES (5/page), not roles.** That is what
  guarantees a company's postings are never split across a page boundary. It
  reuses the generic `pageSlice`/`clampPage`/`pageNumbers` helpers, so `?page=N`,
  the clamp and the ellipses behave identically; the range label reads
  "Showing 1–5 of 6 companies".
- Entry point is a **List / By company** toggle in the toolbar, deliberately not
  a sixth status pill: grouping is a view mode that composes with any pill,
  Dismissed included (groups then fill with compact archive rows). In grouped
  mode the sort dropdown orders the *groups* — Best match / Newest / **A–Z**.
  A–Z survives only here: useless for interleaving cards, but the natural way to
  find one company among a screen of headers.
- Group state (collapsed set, grouped on/off, group order) is **session-only**,
  matching how the status pill and sort already behave — only `page` is
  URL-backed. A refresh therefore returns to the flat view.
- Live-verified in the browser against a 6-board / 51-match feed: groups render
  with real counts and board health, Collapse all gives a clean company index,
  group pagination pages 1–5 then 6 of 6, A–Z reorders and resets to page 1,
  dismissing inside a group drops its header count live (11 → 10), and the
  Dismissed pill while grouped yields one group of archive rows with Restore.
  Both themes checked. **Not** verified: the ≤1280px / ≤900px breakpoints — the
  automation browser window still cannot be resized (same limitation as
  2026-08-15).
- Tests: frontend 37 → 46 (`groupByCompany` + group-pagination suites in
  `feed-logic.spec.ts`, including the two-boards-one-display-name case and an
  expired match). Backend suite unchanged at 203 green — every DTO call site
  goes through the static `from` factory, so nothing else needed touching.

**FIXED (2026-09-13): tombstoned postings no longer cost detail calls (BUG_REPORT #2).**
After the TTL sweep, every posting still listed on a Workable or SmartRecruiters
board lived in `expired_jobs`, not `jobs`. The fetchers' N+1 guard only checked
`jobs`, so each of those postings cost a detail HTTP call every cycle. The
scheduler's tombstone check ran only *after* the fetcher returned.
- **`AtsFetcher.fetch(Company, FetchFilter)`**. The scheduler builds the new
  `FetchFilter` record before the fetch. `knownIds` holds the stored ids plus the
  tombstoned ids (`JobRepository.findExternalIdsByCompany` and
  `ExpiredJobRepository.findExternalIdsByCompany`).
  `postedCutoff` is `now - jobx.retention.job-ttl-days`, the same property the
  sweeper reads. `FetchScheduler` now has an explicit constructor for that
  `@Value`. Workable and SmartRecruiters check both before the detail call and no
  longer depend on `JobRepository`. The other three fetchers ignore the filter,
  and the scheduler re-applies it to every result.
- **Age gate before ingest.** Closes the related gap: a new board no longer ingests
  postings already past the TTL (which were shown as "New", then swept within a
  day). Workable's `published_on` is date-only, so it is judged by the **end** of
  that day. Otherwise a posting from the cutoff day would be dropped while still
  inside the window. No date means the posting is never too old.
- The per-posting `existsByCompanyAndExternalId` queries are gone from the fetch
  path, and the now-unused repository methods were deleted. On Bosch that was
  4,774 DB queries a cycle; it's now three set queries per board. Stored ids are
  read once for the fetcher and **again after the fetch returns**, because a slow
  Workable fetch would otherwise widen the "Check now" vs cycle race window
  (BUG_REPORT #11 — closed 2026-09-20 by a per-board lock; see below).
- **Live-verified** on the dev database with no data changes. Before starting the
  build, a read-only pass over the live boards found the old cost: PhonePe 39 and
  Deloitte 267 detail calls per cycle, all tombstoned. The fixed build's first
  cycle logged **0 detail calls** for both.
- Tests 203 → 217: `WorkableFetchFilterTest` (known, too old, cutoff-day edge,
  no date), filter cases in `SmartRecruitersFetcherTest`, and scheduler tests
  that check the fetcher is handed stored + tombstoned ids, that query counts
  don't grow with the posting count, the post-fetch re-read, and the age gate. `fetchDetail`
  (both fetchers) and `SmartRecruitersFetcher.translate` are new package-private
  test seams.

**FIXED (2026-09-13): typeahead pick showed "0 open roles" and a blank board link (BUG_REPORT #5).**
The modal built a fake candidate on a typeahead pick, so the confirm card had no evidence and
`href=""`. New `GET /watchlist/resolve/catalog/{companyId}` → `CompanyResolver.previewCatalog`,
which shares `catalogCandidate` (stored jobs, else one live preview) with the name path. It lives
under `/watchlist/resolve` on purpose, to share that rate-limit budget. `RateLimitFilter` used to
key windows on the full request path, which would have given every company id its own budget, so
a `Budget` now has `sharedAcrossPaths`: true for resolve (keyed on the prefix), false for `/auth/`
(login and register keep separate windows). A 404 (unknown board or nothing live) makes the modal
fall back to a full resolve by name. Tests: 5 `previewCatalog` cases in `CompanyResolverTest`,
`WatchlistControllerResolveCatalogTest`, and a shared-budget case in `RateLimitFilterTest`.
**FIXED (2026-09-13): emails are case-insensitive (BUG_REPORT #3, migration
`V7__users_email_case_insensitive.sql`).** Registering `Abhi@Example.com` then logging in
as `abhi@example.com` used to 401, and case variants could be separate accounts.
- `RegisterRequest` / `LoginRequest` normalize in their record compact constructors
  (`util/Emails.normalize`: strip + `toLowerCase(Locale.ROOT)`). That runs at Jackson
  construction, *before* `@Valid`, so `AuthController` is unchanged. Any new DTO that
  carries a login email must do the same.
- V7 aborts with the colliding addresses if existing users already differ only by case
  (deciding which account survives is a human call), otherwise lower-cases rows and adds
  `uq_users_email_lower` on `LOWER(email)`. A racing duplicate register → 409 via
  `GlobalExceptionHandler`.
- Emails returned in `AuthResponse` and the JWT `email` claim are now lower-cased.

**FIXED (2026-09-19): a careers site's malformed `Location` header no longer 500s
(BUG_REPORT #8).** `SafeUrlFetcher` follows redirects by hand so every hop can be
re-checked, and `current.resolve(response.location())` sat outside the try/catch
guarding the exchange. `URI.resolve` parses the header, so a value with a raw space,
a malformed escape pair or an unclosed IPv6 bracket threw `IllegalArgumentException`,
which escaped `fetch` → `CompanyResolver.resolve` → the catch-all handler as
`500 internal_error` with an ERROR stack trace — for a remote site's bad header, on a
URL the user typed correctly. It also aborted step 4 PROBE, which would very likely
have found the board anyway.
- New package-private `SafeUrlFetcher.nextHop(URI, String)` returns `Optional<URI>`,
  empty for a header we can't use. Package-private on purpose: the suite is
  deliberately socket-free (`spring-boot-starter-test` is the only test dep, no
  MockWebServer), so the redirect step is tested directly rather than through a server.
- **A blank or absent `Location` is now a dead end too.** It resolved back to the page
  being fetched, so following it re-requested the same URL `MAX_REDIRECTS` times.
- **`UnsafeUrlException` now escapes only from hop 0.** A redirect into `mailto:`, a
  private address or a host that won't resolve used to surface as a 400 whose message
  blamed the address the *user* typed; the site chose that target, so it is an ordinary
  dead end. This is what `fetch`'s javadoc already promised ("the URL"), and it narrows
  nothing security-wise: the guard still runs on every hop and still logs the refusal
  at INFO before returning.
- Tests 240 → 242: `unusableLocationHeaderIsADeadEnd` (six throwing header values plus
  null/empty/blank) and `resolvesOrdinaryRedirectTargets` (relative, protocol-relative
  inheriting https, absolute, query+fragment, percent-encoded space, surrounding
  whitespace) in `SafeUrlFetcherTest`. **Not covered by a test:** the `hop != 0` branch,
  which needs a server that actually redirects — verified by inspection only.
**FIXED (2026-09-19): framework exceptions answered 500 (BUG_REPORT #7).** An unknown path,
a wrong method (`GET /auth/login`) or a missing request value all returned
`500 internal_error` with an ERROR-level stack trace, because `GlobalExceptionHandler` is a
plain advice and every exception Spring throws before or instead of a controller fell into
the `Exception.class` catch-all.
- One new method, `handleFrameworkRejection`, mapped to `NoResourceFoundException`,
  `NoHandlerFoundException`, `HttpRequestMethodNotSupportedException`,
  `HttpMediaTypeNotSupportedException`, `HttpMediaTypeNotAcceptableException` and
  `ServletRequestBindingException`. Its **parameter is typed `ErrorResponse`** (the interface
  all six implement), so status and response headers are read off the exception instead of
  re-derived — that is what puts `Allow: POST` on a 405 and `Accept: application/json` on a
  415. Spring binds the exception into a non-`Throwable` parameter via `Class.isInstance`
  (`AnnotatedMethod.findProvidedArgument`), but the annotation must still list concrete
  classes: its `value()` is `Class<? extends Throwable>[]`.
- Both 404 shapes are listed so the contract doesn't depend on
  `spring.web.resources.add-mappings` (resource handler on → `NoResourceFoundException`, off
  → `NoHandlerFoundException`). **No property in `application.yml` was changed**, and
  `spring.mvc.throw-exception-if-no-handler-found` is already `true` by default in Boot 3.2 —
  don't add it.
- Details are fixed strings, never `ex.getMessage()`:
  `NoResourceFoundException.getMessage()` is "No static resource watchlist/nope.", which
  reflects the caller's path back and names an internal dispatch detail.
- Rejections log **one WARN line** (method, path, status, code) with no `Throwable` argument,
  so no stack trace. `MissingPathVariableException` is carved back out to the 500 path on
  purpose — Spring types it 500 because it means *our* routing is wrong, and it should keep
  its trace.
- Nothing shadows the existing handlers: `HttpMessageNotReadableException` and
  `MethodArgumentTypeMismatchException` aren't `ErrorResponse`s and aren't subclasses of
  anything listed, and `ExceptionDepthComparator` walks superclasses only.
- Tests 240 → 253. `GlobalExceptionHandlerWiringTest` is the **first MockMvc test in the
  backend suite** (standalone setup, no Spring context) — it exists because unit tests on the
  advice prove the mapping but not that the exception ever reaches it, which was the bug. It
  cannot reach `NoResourceFoundException` (standalone registers no resource handler) or
  anything behind Spring Security; those were checked live.
**FIXED (2026-09-19): no DB connection is held across an outbound HTTP call (BUG_REPORT #6).**
Ten concurrent add-company resolves took the whole default Hikari pool (10) for ~13 s each and
stalled every other request. Four sites, not the two the report named:
- **`CompanyResolver.resolve` and `previewCatalog`** drop `@Transactional(readOnly = true)`.
  Both reach the network (a careers-page fetch, the 9 s probe budget, a `previewBoard` per
  candidate) and neither writes anything — the class comment already said so. **`search` keeps
  its transaction**: it is network-free by design and must stay that way, since the typeahead
  fires it on every keystroke.
- **`WatchlistController.add`** drops `@Transactional`. Its two writes moved to a new
  `service/WatchlistService` (`createCompany`, `watchAndBackfill`), so `validateBoard`'s ATS
  round trip runs between them with nothing open. The add is no longer atomic — a company row
  created for a brand-new board survives a failed watch insert — which is harmless under the V4
  rule that orphan companies are kept and skipped. One win from the split: the loser of the
  `(ats_platform, board_token)` race can now **join the winner's row** instead of failing,
  because the insert's transaction is over by the time the violation surfaces.
- **`FetchScheduler.fetchCompany`** was the worst offender and was not in the report: it held a
  connection for the entire board fetch — minutes on a Bosch-sized SmartRecruiters board — on
  the scheduler *and* on "Check now". It is now the orchestrator (dedup reads, fetch, nothing
  held) and the writes live in `@Transactional persistFetched` / `markFailed`, reached through
  the existing `ObjectProvider<FetchScheduler>` proxy. `persistFetched` keeps the post-fetch id
  re-read and stamps health in the same transaction, so per-board all-or-nothing is unchanged.
  `fetchAllCompanies` now calls `fetchCompany` directly; the proxy hop moved one level down.
  BUG_REPORT #11 was untouched by this — the race window got shorter; the lock came later (below).

**The half of this that is invisible in the code.** Spring's Hibernate adapter defaults to
`DELAYED_ACQUISITION_AND_HOLD`, so a session grabs a connection at its first query and keeps it
until the session closes. `open-in-view` is on (`GET /matches` needs it for lazy `job.company`),
so that means the whole request — and removing `@Transactional` changed **nothing**: the first
catalog query still pinned a connection for the full 15 s resolve. `application.yml` now sets
`hibernate.connection.handling_mode: DELAYED_ACQUISITION_AND_RELEASE_AFTER_TRANSACTION`, which
is what actually frees the pool; lazy loading through open-in-view still works, the session just
reacquires. Anyone tempted to "simplify" that property away should re-run the check below first.

Also added: `spring.datasource.hikari.leak-detection-threshold: 10000` and an explicit
`maximum-pool-size: 10`. **The tripwire is what caught the above** — the first fixed build
logged ten `Apparent connection leak` warnings, one per resolve, pointing straight at
`CompanyResolver.searchCatalog`. Keep it; if a very large `persistFetched` ever trips it, raise
it to 30000 rather than deleting it.

Live-verified against the dev Postgres by running the pre-fix build (a temporary worktree at
HEAD) and the fixed build side by side, ten concurrent resolves of a careers URL that stalls
(~13 s each) while polling `GET /watchlist` continuously:

| | polls in the window | slowest poll |
|---|---|---|
| pre-fix | 11 | **11,816 ms** (blocked on the pool) |
| fixed | 73 | 174 ms |

Also confirmed live on the fixed build: a full 12-board fetch cycle with **zero** leak warnings;
a typo'd SmartRecruiters token still 400s with no company row left behind; a brand-new board
201s and its first "Check now" stored 4 jobs; a second check inside the shared cooldown returned
200-with-zeros; duplicate watch 409; profile save rescored and watch-add backfilled; `GET
/matches` still resolves lazy `job.company`. Every row created for this was deleted afterwards.
Tests 240 → 243: ordering cases (`InOrder`) proving the ATS call precedes the first write in
both `WatchlistControllerSharedCompanyTest` and `FetchSchedulerSharedJobsTest`, plus the
create-race join. There are no Spring-context tests in this suite, so ordering is the most a
unit test can pin here — the pool behaviour itself has to be checked live, as above.

**FIXED (2026-09-20): per-board lock between "Check now" and the cycle (BUG_REPORT #11).**
Two fetches of one board (the cycle plus a "Check now", or two watchers clicking together)
ran off the same pre-fetch dedup set. The loser tripped `UNIQUE (company_id, external_id)`,
rolled back its whole board, and the manual caller saw a 409.
- `FetchScheduler.fetchCompany` holds a **JVM-local try-lock** per company id
  (`ConcurrentHashMap.newKeySet()`, released in `finally`) around the dedup reads, fetch and
  persist. The body moved to a private `fetchLocked`. A second caller does nothing and gets
  `FetchResult.alreadyRunning()`. `FetchResult` gained a fourth component, `inProgress`. The
  factory can't be named `inProgress()` because that clashes with the record accessor.
- `fetchNow` maps that to **200 with zeros**, the same contract as the shared cooldown. The
  frontend is unchanged. The cycle just skips the board.
- **Not a Postgres advisory lock, on purpose:** an xact lock would have to span the outbound
  fetch, and a session lock pins a connection too. Either one is BUG_REPORT #6 again. This
  assumes a single instance, like `RateLimitFilter`; running several would need a distributed
  lock. `persistFetched`'s post-fetch id re-read stays as the fallback.
- Tests 258 → 263: four concurrency/release cases in `FetchSchedulerSharedJobsTest` (latch
  based; the same-board case fails with the lock disabled) and one in
  `WatchlistControllerFetchTest`. **Not yet live-verified** against the dev DB.

**Security audit fixes, 2026-11-15** (`docs/security-audit.md` at the repo root,
Resolution table). Rules this adds:
- **No default profile.** Local runs set `dev` (`./mvnw spring-boot:run` does it).
  Committed fallbacks live only in `application-dev.yml`.
- **Outbound-capable writes spend `OutboundRateLimiter`** (`jobx.outbound.rate-limit.*`).
  A new endpoint that reaches the network for a user calls `acquire(user.getId())`
  before the network call. `POST /watchlist` also enforces
  `jobx.watchlist.max-watches-per-user` (409).
- **Every request DTO field is size-bounded**, and `RequestSizeLimitFilter` caps
  bodies at `jobx.http.max-request-body-bytes`. A new DTO gets `@Size` limits.
- `SafeUrlFetcher`'s Netty client resolves through `GuardedAddressResolverGroup`.
  Don't swap its `HttpClient` for one without `.resolver(...)`.
- **Token revocation:** `users.tokens_valid_after` (V15). `POST /auth/logout`
  sets it; `JwtAuthenticationFilter.isRevoked` refuses tokens with `iat` before it.
  It logs out every device. Login runs bcrypt for unknown emails too.
- `GlobalExceptionHandler` now copies `ResponseStatusException` headers (Retry-After).
- **Accepted risk, DECIDED 2026-11-15:** register returns 409 for a taken email.
  Hiding it needs email verification, and Abhisek decided not to set up email
  sending. Don't re-propose it; the `/auth/*` per-IP rate limit is the mitigation.
- Still open: tokens stay 7-day bearer tokens in localStorage (no refresh-token
  rotation / HttpOnly cookies).
- Live-verified on a scratch DB: V15 (then numbered V14) applies, no-profile jar refuses to start,
  `/dev/fetch` 401 anonymous, 413/400 bounds, logout → old token 401 while a
  same-second fresh login works. Tests 758 → 775.

**Prod profile + startup validation (deployment PR 1, 2026-11-21).** Plan:
`production-deployment.md` (repo root). Exactly two profiles, `dev` and `prod`.
`config/ProdConfigValidator` is an `EnvironmentPostProcessor` (registered in
`META-INF/spring.factories`) that runs before the DataSource/Flyway and throws one
`IllegalStateException` listing every broken rule: R1 (one profile, dev|prod) everywhere;
R2–R10 (DB URL/creds, JWT secret, https-only CORS, no Chromium, curated catalog, pool ≤ 5,
quiet logging, health-only actuator) in prod only. `application-prod.yml` holds the prod
non-secret settings. Actuator exposes only `/actuator/health` (anonymous GET); it includes
`FetchSchedulerHealthIndicator`, DOWN when the last completed cycle is older than
2.5 × `jobx.fetch.interval-ms` (startup grace of the same length). A new prod rule goes in
`ProdConfigValidator.check` with a test in `ProdConfigValidatorTest`.

**Google-only accounts (new-features-plan.md PR 1, built 2026-12-19, migration
`V19__google_only_accounts.sql`).** Supersedes the password parts of "Phase 4 auth" and
the security-audit notes above: there is no register, login, BCrypt or `PasswordEncoder`
any more, and the "register returns 409" accepted risk is gone with them.
- `POST /auth/google {idToken}` → the same `AuthResponse` JWT as before, so logout
  (`tokens_valid_after`), `JwtAuthenticationFilter` and every route guard are unchanged.
  `/auth/register` and `/auth/login` answer 404 (the `/auth/**` prefix stays open).
- `security/GoogleTokenVerifier` checks `aud` = `jobx.auth.google.client-id`
  (`JOBX_GOOGLE_CLIENT_ID`), `iss` ∈ Google's two spellings, time (5 min skew), then the
  signature via the library's `GoogleIdTokenVerifier` (Google's keys, cached), then
  `email_verified`. Claims are checked first so they're unit-tested with unsigned tokens
  (`GoogleTokenVerifierTest`). 401 for any refusal, 503 when Google's keys can't be fetched
  or no client id is set. The verify runs **before** the user transaction (BUG_REPORT #6).
- `service/GoogleSignInService` finds the user by **`users.google_sub`**, never by email;
  creates a USER on first sign-in; refreshes `email` from the token; 409 if another user
  already has that email. ADMIN is still SQL-only.
- V19 **deletes every user** (cascading watches, profiles, matches;
  `unsupported_board_requests.user_id` → NULL), drops `password_hash`, adds
  `google_sub TEXT NOT NULL UNIQUE`. Verified on a pg_dump copy of the dev DB: 21 users →
  0, jobs/companies/unsupported requests kept. **Running this branch against the dev DB
  wipes its users too.**
- `UserDetailsServiceAutoConfiguration` is excluded (no "generated security password").
- Prod rule **R11**: the client id must be set and end with `.apps.googleusercontent.com`.

**CURRENT FOCUS (2026-09-06): nothing is mid-flight.** Add-company resolution is
done and live-verified (above), as are the feed-reload fix, the six-day job TTL
and the SmartRecruiters fetcher.
What remains are backend items the dashboard currently works around. None are
started; all are pending Abhisek's call:
- Backend gaps the frontend deliberately papers over, each recorded in
  `jobx-frontend/docs/uiux_plan.md` §12: no `GET /matches/{id}` detail endpoint
  (the drawer admits this on screen), no `location`/`platformPostedAt` on
  `MatchResponse`, `GET /matches` returning `DISMISSED` rows unpaginated, and no
  real `SAVED` status.
- Step 6 (tailoring) is still the next *feature* in the build order.

## What this is

India-first job search tool, two features on purpose: (1) **Discovery** — watch
company career portals (Greenhouse/Lever/Ashby/Workable), surface new postings with a
direct apply link before they hit LinkedIn/Naukri. (2) **Tailoring** (fast-follow,
after discovery works) — honest resume match against a posting: score, real keyword
gaps, copy-ready bullet rewrites, never fabricates skills.

**Explicitly NOT in v1:** autofill (deferred indefinitely), full resume editor, pgvector/semantic matching.

Competitive context: alert tools (Scoutify, HiddenJobs) and tailoring tools
(Jobscan, Teal, Huntr) already exist and are mostly free. The defensible angle isn't
"we have alerts/tailoring" — it's honesty as a brand position and an India +
startup/remote niche incumbents don't serve. Don't build generic features to compete
head-on with funded free tools.

## Tech stack (DECIDED)

- **Backend**: Spring Boot
- **DB**: Plain Postgres, no pgvector in v1 — matching is rule-based
- **Frontend**: Angular for the logged-in app. Separate Astro site for public/SEO
  pages comes later — don't build now, but keep public job data servable without
  auth and URL slugs stable.
- **AI**: Spring AI + LLM, but only for tailoring (after discovery works). No AI in discovery/matching.
- **Auth**: Required from the start, shared multi-tenant app. Bake `user_id` into schema from day one.

## ATS integration approach (DECIDED)

Detect ATS from careers URL, hit that platform's public job API directly:
- Greenhouse: `boards-api.greenhouse.io/v1/boards/{token}/jobs`
- Lever: `api.lever.co/v0/postings/{company}?mode=json`
- Ashby: `api.ashbyhq.com/posting-api/job-board/{token}` (public, no-auth path — not `jobPosting.list`)
- Workable: `apply.workable.com/api/v1/widget/accounts/{token}` (embed-widget endpoint)
- SmartRecruiters: `api.smartrecruiters.com/v1/companies/{id}/postings` (public, two-call;
  list is capped at 100/page and a bogus id returns an empty 200, not a 404)
- Rippling: `api.rippling.com/platform/api/ats/v1/board/{slug}/jobs` (list, one row per
  location) + `ats.rippling.com/api/v2/board/{slug}/jobs/{uuid}` (detail). Slugs are
  case-sensitive; an unknown slug is a 404. Built 2026-10-04.
- BambooHR: `{sub}.bamboohr.com/careers/list` + `/careers/{id}/detail` (JSON). The token
  is a subdomain, validated by `BoardTokens`. An unknown subdomain is a **302**, checked
  explicitly. Built 2026-10-04.
- Jobvite: `jobs.jobvite.com/{co}/search?p=N` (HTML, 50 per page) + `/{co}/job/{id}`
  (HTML with a JSON-LD `JobPosting`). The **first HTML-tier fetcher**. Not `/{co}/jobs`,
  which truncates long categories. Built 2026-10-04.
- Workday: `POST {tenant}.{wdN}.myworkdayjobs.com/wday/cxs/{tenant}/{site}/jobs` (public,
  two-call, built 2026-10-04). The token is the composite `tenant/wdN/site`. Pages are
  20, and `limit` > 20 is a 400. The list is newest-first, so paging stops once it is
  past the TTL. `postedOn` is relative text and is read before the detail call. Never
  probed.
- JazzHR: `{sub}.applytojob.com/apply` (HTML, the whole board on one page) +
  `/apply/{code}/{slug}` (HTML with a JSON-LD `JobPosting`). The token is a subdomain,
  validated by `BoardTokens`. An unknown subdomain redirects to jazzhr.com; a
  cancelled account answers 200 with "Inactive Career Page". Built 2026-10-04.
- Gusto: `jobs.gusto.com/boards/{slug}` (HTML) + `/postings/{slug}` (JSON-LD). The
  slug carries a UUID, so it can't be guessed and is never probed. Behind Cloudflare,
  but the app's own client is not challenged (20/20 × 200). A challenge is a FAILED
  fetch, never retried; every detail call waits 1 s (robots.txt Crawl-delay). Built
  2026-10-04.
- Avature: `{host}/{locale}/{portal}/SearchJobs/?jobOffset=N` (HTML, always 10 a page,
  newest first) + `/{locale}/{portal}/JobDetail/{id}` (JSON-LD `JobPosting`, date-only
  `datePosted`). Built 2026-11-14 (add-missing-companies PR 4) for Deloitte USI. The
  token is `host/portal` (`BoardTokens.AvatureToken`), and the host is the
  **customer's own domain**. So, unlike every other fetcher:
  - **every request goes through `SafeUrlFetcher`** (address guard on every hop);
  - a redirect off the token's host is refused;
  - a page without the `avature.portal.urlPath` meta tag naming the token's portal is refused;
  - robots.txt is honoured (`RobotsTxt`), at add time and on every poll.

  A custom-domain portal is recognised from its page (that meta tag plus the
  page's own links), never from the URL alone. Never probed. An unknown portal is
  a 404. Paging stops after two pages with nothing new and in date.
- Zwayam (Persistent): **not supported, 2026-11-14.** `careers.persistent.com` and
  `public.zwayam.com` never answer an honest client (they hang or reset; only a
  browser UA gets through). That is a bot wall, so no `ZWAYAM` platform was added.
  Details in `docs/ats-api-reference.md`.
- Amazon (`AMAZON`, not an ATS): `GET www.amazon.jobs/en/search.json?country={ISO3}&sort=recent&result_limit=100&offset=N`.
  One call carries everything (description, qualifications, `posted_date`). The
  token is the country (`IND`), validated by `BoardTokens.requireIso3Country`. Pages
  are 100 (more returns `jobs: null`), newest-first, so paging stops once it is past
  the TTL. An unknown country is an empty 200. Never probed. Built 2026-11-14.
- Capgemini (`CAPGEMINI`, not an ATS): `GET cg-jobstream-api.azurewebsites.net/api/job-search?page=N&size=100&country_code={site}`.
  One call. The token is the site code (`in-en`), validated by
  `BoardTokens.requireCapgeminiSite`. `page` is 1-based, and the list is in no date
  order, so every page is read. There is no posting date: `indexed_at` (first
  indexed) is used. An unknown site is an empty 200. Never probed. Built 2026-11-14.
  Plan for these two and the next ones (Persistent/Zwayam, Deloitte USI/Avature):
  `docs/add-missing-companies-plan.md` (repo root).
- SuccessFactors (`SUCCESSFACTORS`, RMK career sites): `{host}/search/?q=&sortColumn=referencedate&sortDirection=desc&startrow=N`
  (HTML, 25 a page, newest first, with a date on each row) + `/job/x/{id}/` (microdata
  `[itemprop=description]`). Built 2026-11-15 for NTT DATA (add-missing-companies batch 2,
  PR 6). The token is the **hostname** on the customer's own domain
  (`BoardTokens.requireHostname`), so it follows the Avature rules: every request
  through `SafeUrlFetcher`, no redirect off the host, the `j2w.init(` fingerprint is
  required, and robots.txt is honoured. It is recognised from the page (`j2w.init` plus
  the canonical link's host), never the URL. Paging stops at the first row past the
  TTL, before its detail call. Never probed.
- Cognizant (`COGNIZANT`, not an ATS): `careers.cognizant.com/{site}/jobs/?cname=..&ccode=..&pagesize=50&page=N`
  (HTML) + the posting page (JSON-LD). The token is an ISO-2 country
  (`BoardTokens.requireCognizantCountry`: only `IN` → `india-en`/`India` so far). The
  list has no dates and no date order, so every page is read; new ids cost a detail
  call, and stale ones go into `PastTtlMemo`. Cloudflare challenges HTTP/2 clients but
  not `SafeUrlFetcher`'s honest HTTP/1.1 request. A challenge is a FAILED fetch. Built
  2026-11-15 (batch 2, PR 7). Both are featured by `V14__featured_companies_batch_2.sql`.
- iCIMS: **dropped 2026-10-25, will not be built.** Customers have moved to "iCIMS
  Career Sites", a JSON `/api/jobs` on the customer's *own* domain, which would need
  custom-domain tokens. `ICIMS` stays recognised but not watchable: a pasted iCIMS
  link gets the honest "uses iCIMS, can't watch yet" answer. Findings are in
  `docs/ats-api-reference.md`.
- **ATS wave (2026-09-27 → 2026-10-04) is complete.** The old "no clean public API"
  verdict on Workday/Rippling/BambooHR was wrong; live recon found usable public
  endpoints. Plans: `jobx-backend/new-ats-add.md` (PR 0–4), `new-ats-pr5-7.md`
  (JazzHR, Gusto, iCIMS), `pr-2-rippling.md`, `pr-3-bamboohr.md`, `pr-4-jobvite.md`.
  What PR 0 (groundwork) put in place:
  - The seven enum values. `ats_platform` is TEXT with no CHECK, so no migration.
  - `fetcher/BoardTokens`: `requireSubdomainLabel`, `requirePathSegment` and
    `WorkdayToken.parse`.
  - `AtsUrlParser` takes a `Rule(pattern, token fn)` per platform, so Workday's
    three groups become `tenant/wdN/site`. Host tokens are matched with
    `BoardTokens.SUBDOMAIN_LABEL`, so the parser and the fetchers agree on what a
    valid host token is. Narrow `HOST_HINTS` and a `boardUrl` for every platform.
  - A platform with no fetcher (now only `ICIMS`) is *recognised but not
    watchable*: pasting a link to it returns an empty resolve with that platform as
    `platformHint` and no network call, a sniffed board on it becomes the hint, and
    `POST /watchlist` returns **400 for any platform with no registered fetcher**,
    UNSUPPORTED included. The modal's dead end names the platform.
- Tiers:
  - **API tier (JSON):** Workday, Rippling, BambooHR.
  - **HTML tier (jsoup):** Jobvite, JazzHR, Gusto, Avature, SuccessFactors.
  - **Single-company sources (not ATSes):** Amazon, Capgemini (JSON), Cognizant (HTML). Kept out of the
    marketing platform lists (auth hero, landing `READABLE_BOARDS`).
  - **Not supported:** iCIMS (dropped), Zwayam (bot wall), Recruitee (`{sub}.recruitee.com/api/offers/`
    unverified, not planned).
- Rules for adding a platform:
  - **A platform is watchable only if it has a registered fetcher.** Enforced in
    `WatchlistController.add`. Don't add a parallel "supported" list on the backend.
  - **Tokens that end up in a hostname go through `BoardTokens`.** This covers the
    BambooHR/JazzHR subdomain and Workday's `tenant/wdN/site`. `POST /watchlist`
    takes `boardToken` straight from the user, so an unvalidated host token is SSRF.
    Path-token fetchers (Rippling, Jobvite) use `BoardTokens.requirePathSegment` so a
    token like `../x` or `a?b` can't change the path either.
  - **Check redirects explicitly.** WebClient doesn't follow them here, and
    `retrieve()` treats a 3xx as success. A fetcher whose dead-board signal is a
    redirect (BambooHR, Jobvite, JazzHR) checks the status code itself — the
    HTML-tier ones through `HtmlPage.requireBoard`.
  - **HTML-tier fetchers fail loudly.** A 200 page where the selector finds zero
    job cards, and which lacks the platform's known "no openings" / "inactive"
    marker, throws `AtsFetchException`. A layout change must show up as FAILED,
    never as a silently empty feed.
  - **Never bypass bot protection** (Cloudflare challenges, CAPTCHAs). If that is
    the only way in, the platform stays UNSUPPORTED. **Never send a browser user
    agent**, in fetchers or in recon. Both Gusto's and iCIMS's walls were
    triggered by a Chrome UA and not by an honest one; spoofing a browser is
    exactly the kind of workaround this rule forbids.
  - **HTML-tier plumbing (shared):**
    - `HtmlPage.get` keeps status + `Location`, because `.retrieve()` reads a
      3xx as an empty success. All three HTML fetchers read pages through it,
      and its rules are shared rather than re-written per fetcher:
      `requireBoard` (3xx or 404 = board does not exist, other non-2xx =
      failed fetch), `requireOk` (detail pages) and `requireCardsOrEmptyMarker`
      (the fail-loudly rule above). A new HTML-tier fetcher uses these;
      it only supplies its selectors and its empty-board marker;
    - `JsonLd.find` reads the `JobPosting` block, the most stable part of a page;
    - `PastTtlMemo` stops a two-call fetcher whose list has no dates from paying
      a detail call for the same stale posting every cycle. Too-old postings are
      never stored or tombstoned, so nothing else remembers them.
    - Detail URLs are rebuilt from a fixed host plus a strictly matched id; a
      scraped href is never requested.
  - **Probing stays bounded.** `PROBEABLE` is the original five plus Rippling and
    BambooHR: seven platforms × up to 4 slug candidates. Workday tokens and Gusto
    slugs can't be guessed from a name; Jobvite and JazzHR stay URL/SNIFF-only.
    `CompanyResolver` probes only when the platform hint is in `PROBEABLE`.
- Workday notes: `externalPath` is the `external_id`. `WorkdayPostedOn` reads
  "Posted N Days Ago" onto the same midnight-UTC clock as the stored `startDate`.
  A more generous reading was tried first, and live it cost a repeated detail call
  every cycle for each last-day posting, because those postings were never stored.
  Live-verified on Salesforce (1,523 listed). A bare `myworkdayjobs.com` mention
  names the platform without probing it.
- Jobvite notes: zero cards on a 200 page throw unless `.jv-page-body` says "No
  results found"; any 3xx means the board is gone; paging is capped by
  `jobx.fetch.jobvite.max-pages`.

**Native API first; otherwise the `CUSTOM` smart crawler** (PR E, built
2026-11-01), which reads a company's own careers page and is labelled
"Crawled" everywhere it shows. It is a last resort, never a way past a bot
wall or a robots.txt refusal. Its rules are in the PR E entry under
"Add-company improvements" below.

**Thirteen ATS platforms are implemented**: Greenhouse, Lever, Ashby and Workable
(2026-08-02), SmartRecruiters (2026-08-29), Workday, Rippling, BambooHR, Jobvite,
JazzHR and Gusto (2026-10-04), Avature (2026-11-14) and SuccessFactors (2026-11-15).
Three single-company sources: Amazon and Capgemini (2026-11-14), Cognizant (2026-11-15). Avature (Deloitte USI), Amazon and
Capgemini were run end to end in the app on 2026-11-14 (resolve → watch → Check now
→ re-check with nothing new; add-missing-companies PR 5). Workday, Rippling, BambooHR and Jobvite were
live-tested against the real sites. JazzHR was run end to end in the app on
2026-10-25 (add → watch → fetch → feed, dead and broken tokens; results and a
TTL-boundary bug in `docs/ats-test-data.md`). **Gusto is blocked as of 2026-10-25:**
Cloudflare now challenges the app's own client too, so Gusto boards can't be added
or fetched. Verified field-level details (JSON shapes, date formats, the two-call designs,
per-board quirks, dead board tokens) are in `jobx-backend/docs/ats-api-reference.md`
— read that file before touching any fetcher code, not this one.

Board tokens rot: PhonePe's Greenhouse board went from 68 live jobs to a hard 404
in six days when they moved to SmartRecruiters. Since PR D (2026-10-31),
`BoardRedetector` does that looking: a board FAILED for 12h gets its
`careers_url` re-sniffed (else a name probe on the other platforms), and what it
finds is shown to watchers as a "moved to X" proposal. Still not a fetcher bug.

## Add-company improvements + custom careers-page crawler (PLANNED 2026-09-27; A–E built, E3 gated)

Full plan: `jobx-backend/add-company-improvements.md`. Suggested order:
A → B → C → E1 → E2 → D. Until each PR ships, the add-company and ATS sections
above still describe the code that is live. Update them as each PR lands.

- **A: two add-company modes. Built 2026-10-31** (migration
  `V8__unsupported_request_mode.sql`; PR C's columns therefore move to V9+).
  This supersedes the "four strategies" description in the 2026-09-06
  add-company entry above.
  - `ResolveRequest.mode` (`com.jobx.enums.ResolveMode`, required) is `NAME`
    or `URL`. `CompanyResolver.resolve(user, mode, query)`:
    - `NAME`: catalog → probe. **Never fetches a page and never parses the
      input as a link**, even `razorpay.com` (slug derivation still uses the
      domain label).
    - `URL`: input must pass `looksLikeUrl`, else `UnsafeUrlException` → 400
      `invalid_url` "Enter a careers page link…". Then parse → sniff
      (+ one-hop follow) → probe on the domain label, narrowed by the hint.
      **The catalog is skipped.**
  - **One-hop follow (A2):** when the pasted page yields no board,
    `CareersLinkFollower` fetches at most `jobx.resolve.max-followed-links` (3)
    links chosen by `CareersLinkFinder` (jsoup; anchor text or path matches
    careers/jobs/open roles/join us/…; **same registrable domain or a
    subdomain of it only**, via `SlugCandidates.registrableDomain`). They run
    in parallel under `follow-budget-ms` (8000) and are sniffed in link order;
    the landing page's hint outranks theirs. Never more than one hop. Each
    fetch is its own `SafeUrlFetcher.fetchPage` call, so every SSRF rule
    applies per link, and a link the guard refuses is a dead end, **never a
    400** (the page chose it, not the user). `fetchPage` returns the final
    URL after redirects so relative links resolve correctly. This amends
    `SafeUrlFetcher`'s former rule 5 ("no crawling"); the class itself still
    fetches only the URL it is given.
  - `unsupported_board_requests.mode` (nullable) records the dead end's mode,
    splitting "a name with no board" from "a real page on an unreadable ATS".
  - New tests: `CompanyResolverTest` mode + one-hop cases,
    `CareersLinkFinderTest`, `WatchlistControllerResolveModeTest`.
- **B: empty boards.** A board with 0 roles is watchable only if it came from
- **A: two add-company modes.** `ResolveRequest.mode` is `NAME` (catalog →
  probe, never fetches a page) or `URL` (parse → sniff → probe). URL mode may
  follow **at most 3 same-site careers links, one hop**, each through
  `SafeUrlFetcher`. This deliberately amends `SafeUrlFetcher`'s "no crawling"
  rule; the link-following lives in the resolver, not the fetcher.
- **B: empty boards. BUILT 2026-10-31.** A board with 0 roles is watchable only if it came from
  URL/SNIFF **and** its platform 404s unknown tokens
  (`AtsFetcher.distinguishesMissingBoard()`: Greenhouse, Lever, Ashby; recon
  in `docs/ats-api-reference.md` "Bogus-token behaviour"). Code:
  `CompanyResolver.acceptsEmptyBoard`, default `validateBoard`; tests in
  `ValidateBoardTest`, `CompanyResolverTest`, `BoardProbeTest`. The confirm card
  says "No open roles right now" for `jobCount === 0`. This supersedes the
  "≥1 live role" rule under Add-company resolution for those two sources only.
  Not yet live-verified in the app.
  Workable and SmartRecruiters keep the strict rule. PROBE/CATALOG always
  require live roles.
- **C: new job fields. DONE 2026-10-31** (migration `V8__job_department_team_type.sql`,
  holding only these three columns, so A/D/E take V9+). `department`, `team`,
  `employment_type` on jobs. **Display only; `MatchScorer` is unchanged.** Fetchers
  set them through `fetcher/JobLabels` (blank → null, capped at 120 chars, one
  spelling per common employment type: `FullTime`/`Full Time`/`full` → `Full-time`;
  unknown values kept as written). Mapped on Greenhouse, Lever, Ashby,
  SmartRecruiters, Workable, plus BambooHR, Rippling (department only) and Workday
  (type only). Field paths are in `docs/ats-api-reference.md`. No backfill. Old
  rows stay null. `MatchResponse` gained `department`/`team`/`employmentType`, read
  through `match.getJob()`, so they are null once a posting expires. Because of that,
  the feed query (`findByUserOrderByCreatedAtDesc`) now has an `@EntityGraph` on
  `job` + `company`. Reading them lazily would have been an N+1 per card; it also
  closes the old `job.company` N+1 on the feed.
- **D: ATS moves. Built 2026-10-31 for native ↔ native** (migration
  `V10__company_redetect.sql`; the plan's PR D section lists the differences).
  - `markFailed` starts `failing_since`; a successful fetch clears it and any
    `FAILING` proposal (a `NATIVE_AVAILABLE` one stays).
  - At the end of each cycle `BoardRedetector.redetectDue` checks up to
    `jobx.redetect.max-per-cycle` (5) boards that have been FAILED ≥12h and
    weren't looked at in 24h. It re-sniffs `careers_url` (+ one-hop follow),
    then probes the other platforms by name. The first board with **live
    roles** other than the current one becomes the `moved_to_*` proposal;
    finding nothing clears it. Not transactional (outbound HTTP), and it never
    fails the cycle.
  - `POST /watchlist` takes an optional `careersUrl` (stored only if the company
    has none). The modal sends it for URL-mode adds from a URL/SNIFF candidate.
  - `WatchedCompanyResponse.movedTo` = `{atsPlatform, boardToken, boardUrl,
    reason}` or null. `POST /watchlist/{id}/move` with body `{atsPlatform,
    boardToken}` (must equal the current proposal, else 409) re-previews the
    board (no live roles → 409), get-or-creates it, deletes this user's matches
    on the old board, re-points the same watch row and backfills.
  - Also fixed on the way: PR A and PR C both shipped a `V8`; PR A's is now `V9`.
  - **CUSTOM directions built with E (2026-11-01):** a failing native board
    whose careers page now lists jobs itself gets a CUSTOM proposal (only
    after the name probe found nothing); a failing CUSTOM board's own URL is
    re-sniffed for a native board; a **healthy** CUSTOM board is re-sniffed
    every `jobx.redetect.custom-check-days` (7, clocked from `created_at` until
    its first look) and a native board with live roles becomes a
    `NATIVE_AVAILABLE` proposal. Healthy CUSTOM boards are never probed or
    re-crawled. Both kinds share `max-per-cycle`.
  Never switch silently. Moves work in both directions between native and custom:
  - native → `CUSTOM`, when a company leaves its ATS for an in-house page;
  - `CUSTOM` → native (`NATIVE_AVAILABLE`), checked weekly even on healthy
    boards, because native API data beats crawled data.
- **E: `CUSTOM` smart crawler. E1 + E-bench + E2 built 2026-11-01**
  (migration `V11__company_crawl_mode.sql`; differences from the plan are in
  the PR E note of `add-company-improvements.md`). For companies without a
  standard ATS. Last resort in URL mode only (resolve source `CRAWL`).
  `board_token` is the canonical careers URL (`crawler/CanonicalUrl`: scheme
  kept as served, host lower-cased, no fragment, tracking params and trailing
  slash dropped). `external_id` is a SHA-256 prefix of the posting's canonical
  URL (else title + location).
  - Code: `com.jobx.crawler` (`CareerPageExtractor`, `PageSignals`,
    `RobotsTxt`, `BrowserRenderer`, `CustomCrawler`) and
    `fetcher/custom/CustomPageFetcher` (Workable-style two-call: list page,
    then a plain detail GET only for unknown postings, capped at
    `jobx.crawler.max-detail-fetches` (25) per cycle, the rest deferred).
  - `companies.crawl_mode` (`STATIC`/`RENDER`) is set by `validateBoard` from
    the pass that found the jobs at add time. The scheduler reads a board the
    same way every cycle with **no fallback**, so a page that stops yielding
    jobs shows up as FAILED.
  - `ResolveResponse.crawlBlocked` (`BOT_PROTECTED`/`ROBOTS_DISALLOWED`) tells
    the dead end why the crawl was refused. A page that says it has no
    openings is offered as a 0-role CRAWL candidate.
  - `MatchResponse.atsPlatform` drives the "Crawled" badge.
  - **Dev setup:** rendering needs Chromium installed once:
    `./mvnw -q exec:java -Dexec.mainClass=com.microsoft.playwright.CLI -Dexec.args="install chromium"`
    (or `java -cp <test classpath> com.microsoft.playwright.CLI install chromium`).
    On Linux also run `... install-deps chromium`. Set `JOBX_CRAWLER_RENDER=false`
    (`jobx.crawler.render.enabled`) to run without a browser; the code default
    is off, so unit tests never start one. An opt-in Chromium integration test
    does not exist yet.
  - DNS rebinding on the recurring fetch is closed (2026-11-15) through
    `SafeUrlFetcher`'s guarded resolver; the Playwright render path is not.
  - E1: static extraction. JSON-LD `JobPosting` first, then a repeated-DOM-
    structure heuristic with title and URL filters.
  - E2: Playwright rendering for JS-heavy pages. Also used for "rendered
    SNIFF", which finds ATS links that are loaded in JavaScript.
    **Playwright Java is not thread-safe**, so `BrowserRenderer` confines each
    `Playwright`/Chromium to its own single-thread lane. Callers block on the
    lane's result (the interactive lane gives up after
    `interactive-wait-ms`):
    - `interactive` (1 thread) serves resolve requests where a user is waiting;
    - `background` (1 thread) serves scheduler `RENDER` boards;
    - the split exists so a user never queues behind a scheduler cycle;
    - it's one thread each because every thread costs a Chromium process
      (~100–200 MB). Both sizes are configurable.
  - Rules:
    - **Every CUSTOM request goes through `SafeUrlFetcher`**, because the
      scheduler fetches a user-supplied URL forever.
    - **Every in-browser request goes through a `PrivateAddressGuard`
      route.**
    - Zero recognised jobs without a "no openings" phrase → `AtsFetchException`
      (fail loudly).
    - Honour robots.txt.
    - **Never bypass bot protection.**
    - The scheduler renders only `crawl_mode = RENDER` boards.
    - Crawled jobs carry a visible **"Crawled"** badge
      (`MatchResponse.atsPlatform`).
    - **`CrawlerBenchmarkTest`** measures precision and recall against
      hand-labelled snapshots of 15–20 real careers pages, stored in
      `src/test/resources/crawler-bench/`. Floors are set from the first
      baseline and never lowered silently. Every extractor change must keep it
      green.
  - E3 (later, only if the benchmark shows it's needed): pagination / "Load
    more" (cap 5 pages) and job lists inside iframes.
- Out of scope for now: email alerts, and guessing a website from a company
  name.

## The matching engine — scoring v2 (DECIDED 2026-11-21)

v1 (below, "History") was replaced after `docs/job-matching-audit.md`. Abhisek
approved every rule change; the audit's section 10 maps each finding to its fix.
`MatchScorer.SCORING_VERSION = 2`, migration `V16__matching_v2.sql`. Each user
has `keywords`, `excludeWords`, `expMin`, `expMax` and, since V16, optional
`cities` (canonical lower-case) and `workModes`. (V16's `countries` was
dropped in V17: see India-only below.)

**India-only ingestion (DECIDED 2026-11-22, migration `V17__india_only.sql`).**
Jobx stores only postings in India, for every user, no opt-out. It is a fetch
rule, not a scoring rule: `FetchScheduler.persistFetched` asks
`IndiaLocationFilter.classify` about each new posting right after
`applyNormalizedLocation()`.
- Any location in India → kept (multi-location "Bengaluru; London" included).
  A named foreign country/state/city, or a region that excludes India
  (EMEA, Europe, LATAM, …) → dropped. Anything unplaceable (blank, "Multiple
  locations", bare Remote/Anywhere/Global, APAC, Asia) → **kept**, shown as
  "Location not listed". Missing a real job is worse than a stray foreign one.
- A dropped posting is **tombstoned** in `expired_jobs` with `reason =
  NON_INDIA` and `classifier_version`, so it isn't re-fetched (and paid a
  detail call) every cycle. `NonIndiaTombstoneReaper` deletes NON_INDIA
  tombstones from older versions at startup. **Bump
  `IndiaLocationFilter.CLASSIFIER_VERSION` whenever the classifier or
  `LocationNormalizer`'s vocabulary changes**, so earlier rejections get
  re-judged.
- A stored job whose refreshed location moved out of India is removed through
  `JobRetentionSweeper.removeBatch(…, NON_INDIA)`: the TTL path (NEW/DISMISSED
  matches deleted, SEEN/APPLIED kept as history).
- Foreign jobs stored before V17 are left to the 6-day TTL (no purge).
- **Structured country fields beat the string (PR B, `CLASSIFIER_VERSION` 2).**
  A fetcher sets `Job.countryHints` (`scorer/CountryHints`, `@Transient`)
  before `applyNormalizedLocation()`. **Complete** hints (a country for every
  location of the posting) replace the parsed countries; **partial** ones are
  only added, so they can never erase an Indian city the string names.
  Sources: SmartRecruiters `location.country`, Workable `locations[].countryCode`,
  Ashby primary + secondary `postalAddress.addressCountry`, Lever `country`
  (partial when `allLocations` > 1), BambooHR `atsLocation.country` /
  `addressCountry`, Amazon `country_code`, and JSON-LD `addressCountry`
  (`JsonLd.countryHints`; partial unless the display location itself came
  from JSON-LD) on Avature, Cognizant, Gusto, JazzHR and Jobvite. Greenhouse,
  Workday, Rippling, SuccessFactors, Capgemini and the CUSTOM crawler send none.
  Hints are not in the content hash, so stored jobs pick them up only when
  they next change.
- `LocationNormalizer` knows the whole world (every ISO country, US states,
  Canadian provinces, ~600 foreign cities, every Indian state/UT, ~150 Indian
  cities and tech parks). Code trust rules are in its class comment.
- **Before deploying a vocabulary change, run `tools/IndiaFilterDryRun`**
  (test scope, usage in its javadoc) over exported real locations and skim the
  UNKNOWN and NON_INDIA lists. First run (2026-11-22, 3,605 dev postings):
  2,454 India, 1,136 dropped (all checked foreign), 15 unknown.
- Per-fetch metrics `jobx.fetch.postings{outcome=dropped_non_india |
  unknown_location | removed_non_india}` plus one INFO line per board.
- Add-company counts are NOT India-filtered (a live preview counts the whole
  board), so the card says "Jobx only shows the roles located in India"
  rather than "N roles in India".

0. **City / work-mode narrowing is a hard gate only when the profile opts
   in.** Empty lists = no constraint. Job location is normalized by
   `LocationNormalizer` into `country_codes`/`cities`/`workplace_type` (ATS
   hint wins). A role is kept if any of its locations fits. **Unknown location
   passes**, labelled. Remote roles skip the city check.
1. **Exclude words are field-aware.** Title or employment-type hit → dropped.
   Description-only hit → −20 each, the role stays. Which word, which field is
   stored.
2. **Keywords are OR, scored by strength**: strongest hit 60 (title) or 40
   (description), plus 5 per extra hit weight (title 2, description 1), capped
   at +10, max 70. **A keyword the job lacks never lowers its score** (v1's
   coverage formula did). Curated aliases (`KeywordAliases`, versioned) count;
   no stemming or semantics.
3. **Experience is SOFT** (never excludes): fit 30, gap `max(0, 30 − 10·years)`,
   a null bound is open, min>max is swapped. **Job range unknown → 15**
   ("experience unknown"); profile with no preference → 30.
4. Total = keyword + experience − penalties, clamped 0–100. Feed order: score
   desc, created desc, id asc.

Matching rules that carried over: whole-word only (`java` ≠ `javascript`,
`lead` ≠ `leading`), and a boundary only on a side ending in a word character
(`C++`, `C#`, `.NET` work). Since v2 the word class is Unicode
(`[\p{L}\p{M}\p{N}_]`) and lower-casing is `Locale.ROOT` (`TextMatch`).
Descriptions are scanned up to 50,000 chars.

Around the scorer:
- Each match stores `scoring_version`, `scored_at` and an `explanation` jsonb.
  `MatchResponse.stale` = old version, or scored before the profile's
  `updatedAt` or the job's `last_changed_at`. SEEN/APPLIED/DISMISSED rows the
  profile no longer matches keep their score, flagged stale.
- Profile saves go through `ProfileRescoreCoordinator`: inline up to
  `jobx.matching.sync-rescore-max-jobs` (2000) jobs, else background, coalesced
  per user; `GET /profile/filter/rescore` reports progress. `POST
  /admin/rescore` queues everyone — run it once after deploying V16 to move v1
  scores to v2.
- Known jobs are refreshed: content hash per job; list-only fetchers
  (`AtsFetcher.refreshesAllStored()`) re-offer everything, detail-call fetchers
  a per-board budget (`jobx.fetch.refresh-per-board`, 10, plus incomplete
  jobs). A changed job is updated in place and its matches reconciled
  (`MatchingService.reconcileChangedJobs`).
- **Guards:** `MatchScorerTest` pins every rule with worked arithmetic;
  `shared/scoring-vectors.json` (repo root) is run by both
  `SharedScoringVectorsTest` and the frontend's `landing-scorer.spec.ts`, so
  the landing playground can't drift from the real scorer. A rule change means
  bumping `SCORING_VERSION`, updating `landing-scorer.ts`, and the vectors.

### History (v1, superseded)

v1: any exclude word anywhere dropped the role; `keywordScore =
round(70 · min(1, (2·titleHits + descHits) / (2·keywords)))`; unknown
experience scored the full 30; no location. Word-boundary fixes 2026-07-18 and
2026-08-15 and open experience bounds 2026-09-13 (BUG_REPORT #4) are all still
in v2. See Implementation status for those stories.

## Data model

```
User            (id, email, google_sub, role, created_at, tokens_valid_after)   ← google_sub since V19
FilterProfile   (id, user_id, keywords[], exclude_words[], exp_min, exp_max)
Company         (id, ats_platform, board_token, display_name,        ← since V4
                 last_fetched_at, last_fetch_status, last_fetch_error,
                 featured)   ← featured since V12: the hand-checked beta list
                               (beta-company-list.md); set only by migrations
WatchedCompany  (id, user_id, company_id, status)   ← join row since V4
Job             (id, company_id → companies, external_id, title, description,
                 location, exp_min, exp_max, apply_url, posted_at, ats_platform,
                 department?, team?, employment_type?)   ← display-only, since V8
ExpiredJob      (id, company_id, external_id, posted_at, expired_at,  ← since V5
                 reason TTL|NON_INDIA, classifier_version)            ← since V17
                 tombstone: a job the TTL or the India filter dropped, so a
                 fetch can't re-add it
Match           (id, user_id, job_id?, company_id, job_title, apply_url,
                 score, matched_keywords[], created_at, job_expired_at?,
                 status: new/seen/applied/dismissed)      ← job_id NULLABLE since V5
```

V16 (scoring v2) adds: `jobs.country_codes[]`, `cities[]`, `workplace_type`,
`content_hash`, `last_checked_at`, `last_changed_at`;
`filter_profiles.countries[]` (dropped in V17), `cities[]`, `work_modes[]`;
`matches.scoring_version`, `scored_at`, `explanation` (jsonb). `location` is
now scored (see the matching engine section).

Actual implemented `jobs` schema differs slightly: `platform_posted_at` (ATS's own
timestamp, display only) vs `first_seen_at` (when Jobx first observed the job — the
real sort/alert field). `raw_json` jsonb escape hatch. `Job.company` is a real
`@ManyToOne` — to `Company` since V4 (pre-V4 it pointed at `WatchedCompany`).

Since V5, `platform_posted_at` has a second job: it is the **clock for the six-day
retention TTL** (falling back to `first_seen_at` when the board publishes no date).
It is still never used for feed sorting.

`Job` rows are shared/global per company (`companies` keyed
`(ats_platform, board_token)`); `Match` rows are the per-user scored view,
created by `MatchingService` when a poll finds a new job (scored for every
ACTIVE watcher) or when a user adds a watch on an already-populated board
(backfill). Since 2026-08-23 the implementation actually does this — the
per-watch-row jobs defect found 2026-08-15 was fixed by the V4 shared-companies
rework; see the FIXED 2026-08-23 entry in Implementation status for the full
story and verification.

A `Match` can now **outlive its `Job`** (V5 TTL): `job_id` is nullable, and a
SEEN/APPLIED match kept past its posting's expiry has `job_id = null` plus
`job_expired_at` set. That is why `job_title`, `apply_url` and `company_id` are
denormalized onto `matches` — null-check `match.getJob()` anywhere you touch it.

Given per-company `metadata` inconsistency on Greenhouse, don't add strongly-typed
columns for ATS-specific fields — store as unstructured `raw_metadata` JSON if kept at
all, and don't feed it into `MatchScorer` (which only needs title, description,
location, experience range).

## UI reference (updated 2026-08-22 — supersedes the 2026-08-02 image reference, DECIDED)

**Superseded visually 2026-09-20 — the violet redesign.** The app's look now follows
`jobx-frontend/docs/newui-dark-redesign-mockup.html` (modelled on
`jobx-backend/docs/newUi/newUi.png`). It is a **reskin only**: no backend change, no
functional change, and every honesty constraint below still holds. The layout, states and
behaviour described in the rest of this section are unchanged, except for these points:
- **Tokens:** all colours are still tokens in `_tokens.scss`, with the same names. The values
  are now the violet palette. The new tokens are `--brand-grad`, `--btn-glow`, `--bg-glow`,
  `--info`/`--info-wash`, `--card-fill`, `--chrome`, `--scrim` and `--hero-*`.
- **Top bar:** the action bar is now a top bar with theme toggle · Add company · the account
  (initials, name, email). The **feed search moved from the feed toolbar into the top bar,
  on Dashboard and Matches only** (`<app-action-bar [search]="true">`). It is bound to the
  same `FeedStore.query()`/`setQuery()`. The page title renders as a `.page-head` below the bar.
- **Card primary action:** "View details" is the card's violet primary button. It is the same
  element and handler (`.act.details`).
- **Sign-in (since 2026-12-19, new-features-plan.md PR 1):** Google only. `/login`,
  `/register` and the landing page open the same card (`features/landing/auth-modal.ts`)
  with Google's own GIS button (`core/services/google-identity.service.ts`, client id in
  `environment*.ts` `googleClientId`). `/register` only changes the copy ("Sign up with
  Google"); the first sign-in creates the account. There are no password forms.
- **Default theme:** still follows the OS until the user toggles (user decision). Both
  themes are violet.

**The canonical mockup is committed code again, not a static image.** The approved
visual spec is `jobx-frontend/docs/jobx-focused-feed-mockup.html`, and it is
**frozen** — do not edit it to match the app. It supersedes the `MockUp` image this
section pointed at on 2026-08-02, which had in turn superseded
`dashboard-mockup.html` and `v1-improvements-wireframes.html`.

The build plan derived from it is `jobx-frontend/docs/uiux_plan.md` — read that
before touching dashboard code. It holds the locked design decisions, the verified
API contract, the empty/error-state matrix and the honesty constraints.
`jobx-frontend/README.md` records what was actually built and where it deviates
from the plan.

**Direction: focused feed**, not the Command Center v3 exploration.
`jobx-backend/docs/UIUX_guide.md` is **stale** in §2, §3, §5, §8 and §10 — it still
describes Command Center v3. Where it disagrees with `uiux_plan.md`, the plan wins.

**Three approved deltas from the frozen mockup** (`uiux_plan.md` §0). The app is
right and the mockup is knowingly out of date in exactly these places — if you
find yourself "fixing" the app back toward the mockup here, stop:

| # | Mockup shows | App does |
|---|---|---|
| 1 | Three rail panels, last an "Add more companies" CTA | **Two** panels: Search preferences, Watchlist health |
| 2 | "Good evening, {name}" greeting + subhead + demo chip | **No greeting** — a slim right-aligned action bar (theme toggle + "Add company") |
| 3 | Every match in one unbroken list | **Numbered pagination**, 10/page |

Everything else in the mockup — layout, spacing, tokens, card anatomy, score ring,
drawer, modals, empty states, toasts — is the spec, and its `visible()`, `band()`,
`logoStyle()` and `relTime()` functions were ported rather than reinvented.

**What the dashboard actually renders today**: a left sidebar (`Jobx` wordmark —
dark text, blue `x`, on a white `--panel` surface in light mode) with Dashboard /
Matches / Watchlist / Profile · the slim action bar · a search + status-pill + sort
toolbar · the match feed (initials logo, job title, company, matched-skill chips, a
circular score ring shifting green→yellow as the score drops, a Save / Mark applied
/ Dismiss row, and "View details" opening a drawer) · and a two-panel right rail
(Search preferences with an Edit affordance; Watchlist health listing each watched
company's last-checked status, including the "Refresh issue" state). No metric
cards — the pill counts and the rail carry the numbers.

**Theme: light + dark, DECIDED 2026-08-02; mechanics settled 2026-08-15** —
`data-theme` on `<html>`, toggle in the action bar, persisted to `localStorage`
(`jobx-theme`), defaulting to `prefers-color-scheme`. Device-local, no backend
field needed. Every colour, radius and shadow resolves through a custom property
in `jobx-frontend/src/styles/_tokens.scss`.

## Build order

Original order paired Greenhouse + Lever as step 2's first milestone; now deliberately
narrowed to Greenhouse-only first (see ATS section above) — re-confirm with user before
resuming multi-ATS work.

1. Verify real ATS API responses by hand — **Greenhouse: done, scope closed.**
   Lever/Ashby/Workable verification is no longer a separate step here — moved into
   step 3, verified live as each fetcher is built instead of upfront.
2. Core entities + Greenhouse fetcher + MatchScorer as a Spring service, no auth yet.
   **Done** — fetch + matching loop, real CRUD (`/watchlist`, `/matches`); temp `/dev/*`
   endpoints retired.
3. More fetchers: Ashby, Workable, Lever, then harder ones if time allows. **Done and
   verified 2026-08-02** (order actually built: Ashby → Lever → Workable) — each
   verified against a live board as built, per-platform notes in
   `jobx-backend/docs/ats-api-reference.md`. Next wave (Workday, Rippling, BambooHR, Jobvite,
   JazzHR, Gusto) **done 2026-10-04**; iCIMS dropped 2026-10-25. See "ATS integration
   approach". Recruitee still out of scope.
4. Auth (Spring Security) + multi-tenant data, before handing app to other test users.
   **Done and verified 2026-07-30** — see Implementation status above for the full
   design (JWT access-token-only, `role` column added early). `/dev/**` and `/admin/**`
   require ADMIN since 2026-11-21.
5. Angular dashboard wired to the live backend, matching the mockup, with both light
   and dark themes (see UI reference above). **Done and verified 2026-08-15** — see
   Implementation status above; `jobx-frontend/docs/uiux_plan.md` is the build plan
   and records the three approved deltas from the frozen mockup.
6. Tailoring feature (Spring AI + LLM), fast-follow after discovery validated.
7. Astro layer for SEO/public pages, only after product validated with real users.

## Open/unvalidated assumptions

- **Monetization: confirmed as of 2026-07-12** — user has verified PMF, Indian job
  seekers will pay. (Previously flagged as unvalidated; update if this changes.)
- ATS API shapes: Greenhouse verified. Lever, Ashby, Workable documented and partially
  spot-checked but not verified against this project's actual watchlist companies —
  verification for these now happens per-fetcher in step 3, not as a standalone step.
- **Shared app with logins means real auth security work — done as of 2026-07-30**: BCrypt
  hashing (never plaintext), JWT secret sourced from `JOBX_JWT_SECRET` env var (never
  committed), no server-side session state. No refresh-token revocation yet — accepted
  tradeoff for v1, revisit if a logout/revocation need shows up.
- **Theme toggle mechanics** (how the user switches, where the choice persists) are
  unspecified beyond the DECIDED light+dark requirement above — resolve during step 5
  implementation, not blocking.
