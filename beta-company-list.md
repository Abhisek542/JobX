# Beta company list: replace "Add company" with "Choose companies"

> **Status (2026-11-14): step 1 (`V12__featured_companies.sql`) built**, with batch 1 from `docs/add-missing-companies-plan.md` PR 5 (PwC, Amazon, Capgemini, Deloitte USI) folded in: 26 featured companies. **Steps 2–11 built 2026-11-14** on `task/company_list_impl`: V13 cleanup, `jobx.catalog.curated` (env `JOBX_CATALOG_CURATED`, default true), `GET /companies/catalog`, the 403 gates, `CatalogStore`, the `ChooseCompaniesModal` and the landing copy. V12+V13 were checked on a copy of the dev DB (26 featured; 6 watches and 3 matches removed) and the API was checked live in both modes. Not yet clicked through in a browser.
>
> Original status (2026-11-13): planned, not implemented. Next step: test the companies the user provides one at a time (see "Candidate companies" at the end), then add the ones that pass to the list.

## Context
For the beta, users should watch only companies we have checked, not add their own. Live checks on 2026-11-13 confirmed 22 Indian companies (Accenture included) as real, correctly identified, and fetching. Everything to do with add-company (resolver, smart crawler, URL mode, the 712-line `add-company-modal.ts`) **stays in the codebase untouched**. It is switched off by one config flag and comes back later. More companies will join the list in batches, after each one is tested.

The existing design already supports this:
- Since V4, a `companies` row is a shared board.
- `POST /watchlist` with an existing platform and token joins that row with no ATS probe and backfills its jobs.
- `FetchScheduler` only polls companies that have an ACTIVE watcher, so listing a company costs nothing until someone picks it.

## The list (22)
These tokens are copied exactly from the DB; case matters. Display names are corrected in the migration.

| Display name | Platform | Token |
|---|---|---|
| PhonePe | SMARTRECRUITERS | PHONEPELIMITED |
| Freshworks | SMARTRECRUITERS | Freshworks |
| Bosch | SMARTRECRUITERS | BoschGroup |
| Accenture | WORKDAY | accenture/wd103/AccentureCareers |
| Paytm | LEVER | paytm |
| Meesho | LEVER | meesho |
| CRED | LEVER | cred |
| Zeta | LEVER | zeta |
| Sprinto | LEVER | Sprinto |
| FamPay | LEVER | fampay |
| MindTickle | LEVER | mindtickle |
| Netomi | LEVER | netomi |
| Razorpay | GREENHOUSE | razorpaysoftwareprivatelimited |
| Groww | GREENHOUSE | groww |
| GitLab | GREENHOUSE | gitlab |
| Mixpanel | GREENHOUSE | mixpanel |
| Crunchyroll | GREENHOUSE | crunchyroll |
| Thoughtworks | GREENHOUSE | thoughtworks |
| Apna | WORKABLE | apna |
| Atlan | ASHBY | atlan |
| Aspora | ASHBY | Aspora |
| Notion | ASHBY | notion |

## Backend (`jobx-backend`)

### 1. `V12__featured_companies.sql`
- `ALTER TABLE companies ADD COLUMN featured BOOLEAN NOT NULL DEFAULT false;`
- Upsert the 22 companies, using the same pattern as `db/seed/company-catalog.sql`:
  `INSERT INTO companies (id, ats_platform, board_token, display_name, created_at, featured) VALUES (gen_random_uuid(), …, NOW(), true) … ON CONFLICT (ats_platform, board_token) DO UPDATE SET featured = true, display_name = EXCLUDED.display_name;`
- The upsert works on any database. On a fresh one it inserts the rows; on this one it flags them and renames them (Grow→Groww, cred→CRED, paytm→Paytm, Gitlab→GitLab, etc.).

### 2. `V13__remove_unlisted_watches.sql`
This is the "remove them" decision, kept in its own file because it deletes user data.
- First delete matches for every watch on a non-featured company: `DELETE FROM matches m USING watched_companies w JOIN companies c ON c.id = w.company_id WHERE NOT c.featured AND m.user_id = w.user_id AND m.company_id = w.company_id;`. This mirrors what `WatchlistController.remove()` does through `matchRepository.deleteByUserAndCompany`.
- Then delete those watch rows: `DELETE FROM watched_companies w USING companies c WHERE c.id = w.company_id AND NOT c.featured;`.
- Company rows and jobs stay in place, as the existing remove path leaves them; they become unwatched and are no longer polled.
- Locally this hits about 6 watches: the BambooHR `accenture` board, Deloitte6, and 3 JazzHR boards. The rule is generic, so it also cleans any other environment it runs in.

### 3. Config flag
In `application.yml`:
```yaml
jobx:
  catalog:
    curated: true   # beta: users choose from featured companies only; false = old add-company flow
```

### 4. Entity and repository
- `Company.java`: add `@Column(nullable=false) private boolean featured;`.
- `CompanyRepository`: add `List<Company> findByFeaturedTrueOrderByDisplayNameAsc();`.

### 5. `GET /companies/catalog`
In `CompanyController`:
- It returns `CatalogResponse(boolean curated, List<CatalogCompanyResponse> companies)`.
- Each `CatalogCompanyResponse` is `(UUID companyId, String companyName, AtsPlatform atsPlatform, String boardToken, boolean alreadyWatched)`, the same shape as `CompanySearchResponse`.
- `alreadyWatched` is filled from `WatchedCompanyRepository.findByUser(user)`.
- The endpoint only reads the database; it makes no network calls.
- The frontend reads `curated` here, so the config flag is the single source of truth.

### 6. Gates in `WatchlistController` (only when `curated`)
- Read the flag with **field** injection: `@Value("${jobx.catalog.curated:false}") private boolean curated;`. The six existing controller tests build the controller by constructor, so they still compile and run in open mode with no changes.
- Rejected requests return 403 with a clear message: "During the beta you can watch companies from the list".
- `POST /watchlist` (`add`): before calling `getOrCreateCompany`, look the company up with the existing `findCompany(platform, token)`. If it's missing or not featured, return 403. Featured companies already exist as rows, so no `validateBoard` ATS call ever happens.
- `POST /watchlist/resolve`, `GET /watchlist/resolve/catalog/{id}` and `POST /watchlist/{id}/move` return 403. This closes the network, crawler and SSRF paths while the beta runs.
- These stay open: `GET /watchlist`, `PATCH` (pause), `DELETE`, `POST /{id}/fetch`, `POST /watchlist/unsupported` (the new "Request a company" link uses it) and `GET /companies/search`.
- `BoardRedetector` still runs. A move proposal on a featured company tells *us* a board needs updating; the banner for it is hidden in the UI.

## Frontend (`jobx-frontend`)

### 7. Models and API
- `core/models/watchlist.model.ts`: add `CatalogResponse` and `CatalogCompany`.
- `core/api/watchlist.api.ts`: add `catalog()` for `GET /companies/catalog`.

### 8. `core/services/catalog.store.ts` (new, small)
- Signals: `curated`, `companies` and `loaded`, plus `load()`.
- It is loaded in `app-shell.ts` next to the existing `watchlist.load()` call (around line 76) and reset on sign-out, the same way other stores are reset (see `session-reset.spec.ts`).

### 9. `shared/overlays/choose-companies-modal.ts` (new)
- Wraps `OverlayShell`, the same way `filter-profile-modal.ts` does.
- A client-side filter box sits above a grid of company cards. Each card shows `CompanyLogo`, the name and the platform label (`PLATFORM_LABEL`).
- Cards are multi-select. Companies the user already watches show "Watching" and can't be selected.
- The footer button "Watch N companies" calls the existing `WatchlistStore.add()` once per selected company, one after another. When all are done it shows a success toast through `ToastService` and closes. If one add fails, the others still go ahead and the toast lists the ones that failed.
- Unwatching stays on the Watchlist page, which already has a remove confirmation that warns the user's matches will be deleted.
- A "Can't find your company? Request it" input calls `WatchlistApi.reportUnsupported({ query, mode: 'NAME' })` and shows a thank-you toast. These requests feed the next batch of companies.

### 10. Wiring
- `app-shell.ts` (around line 57): when `addCompanyOpen()` is true, render `<app-choose-companies-modal>` if `catalog.curated()`, otherwise the existing `<app-add-company-modal>` unchanged.
- The buttons stay where they are. Their label comes from the store ("Choose companies" when curated, "Add company" otherwise) in `action-bar.ts`, `sidebar.ts`, `watchlist.page.ts`, `match-feed.ts` (empty state) and `watchlist-health-card.ts`.
- `watchlist.page.ts`: hide the move banner (`moveBannerCopy`) when curated.

### 11. Landing copy
- `features/landing/landing.page.ts`, around line 186: change "Type a company's name, or paste its careers page…" to beta wording, for example "Pick from companies Jobx already watches. More added every week."
- Also check the `boardList` / "CAREERS PAGES" strings around line 349.
- Copy changes only; the demo visuals stay.

## Adding more companies later
For each batch:
1. **Test locally in open mode.** Set `jobx.catalog.curated: false` locally (env var `JOBX_CATALOG_CURATED=false`). Add the company through the old Add-company flow, which shows real job titles to confirm the board belongs to the right company, as the earlier "Porter" mix-up showed. Then let one fetch cycle run and check the feed.
2. Check how many roles it posted in the last 6 days. Jobs older than 6 days are deleted, so a company that rarely posts gives an empty feed.
3. Add a migration `V1x__featured_companies_batch_N.sql` with the same upsert as step 1, and ship it. Taking a company off the list is `UPDATE companies SET featured=false …`, plus the V13-style cleanup if its watches should go too.
4. Use the requests stored in `unsupported_board_requests` to choose what goes in the next batch.

## Tests
- **Backend:**
  - New `WatchlistControllerCuratedTest`: set `curated=true` with `ReflectionTestUtils.setField` and check that adding a non-featured or unknown board gives 403 with no `validateBoard` call, that adding a featured one works, and that resolve, resolve-catalog and move give 403.
  - New `CompanyControllerCatalogTest` for the catalog endpoint, including `alreadyWatched`.
  - All existing tests should pass unchanged.
- **Frontend:** a spec for the chooser covering the filter, the disabled state for watched companies, sequential adds with a partial failure, and the request link. Also add the catalog store to the session-reset spec.

## Verification
1. `cd jobx-backend && ./mvnw test`, then start the app. Flyway applies V12 and V13.
2. Check the data with SQL:
   - `SELECT count(*) FROM companies WHERE featured` returns 22.
   - No `watched_companies` row points at a non-featured company.
   - Display names are corrected.
3. Run the frontend (`npm test` and `ng serve`) and sign in as a test user:
   - The "Choose companies" modal lists 22 companies.
   - Pick 3 that nobody watches yet (for example Notion, Atlan and Apna). Within one fetch cycle or a manual "Check now", jobs appear in the feed.
   - Already-watched companies show "Watching".
   - The request link creates an `unsupported_board_requests` row.
4. Send `POST /watchlist` with a non-featured token (for example `tcs`) using curl. It returns 403, and no new `companies` row is created.
5. Set `curated: false` and restart. The old Add-company modal and its resolve flow work exactly as before.

## Candidate companies (tested one by one before joining the list)
How each candidate is tested:
- **Live:** the ATS API answers for that token.
- **Right company:** sample job titles and locations match the company we expect. This catches mix-ups like the US "porter" or the UK "tcs" boards.
- **India roles:** how many of its jobs are located in India.
- **Posts often:** roles posted in the last 6 and 30 days (jobs older than 6 days are deleted, so a company that rarely posts gives an empty feed).
- **Fetches in Jobx:** after adding it locally in open mode, one fetch cycle succeeds.

| Company | Platform | Token | Live | Right company | India roles | New 6d / 30d | Fetches in Jobx | Verdict |
|---|---|---|---|---|---|---|---|---|
| PwC (India) | WORKDAY | pwc/wd3/Global_Experienced_Careers | Yes | Yes. Global PwC board; India roles are at the Bengaluru and Kolkata centres | ~108 of 3,731 | ~8 / ~35 (India) | Yes (2026-11-14): resolved from `pwc.in/careers/experienced-jobs.html` (not `careers.html`); first fetch 265 jobs, 49 India; re-fetch 0 new | **Pass, in V12.** Caveat: the board is global, like Accenture, so India-only users rely on their location filter |
| Capgemini | CAPGEMINI | in-en | Yes | Yes ("Capgemini India") | 708 | ~172 / ~518 (by `updated_at`) | Yes (2026-11-14, after PR 2): 708 roles on resolve; first fetch 60 jobs in the TTL, all India; re-fetch 0 new | **Pass, in V12** |
| Persistent | Zwayam (unsupported) | careers.persistent.com | Yes | n/a | n/a | n/a | No. The resolver finds nothing (Angular app on the Zwayam ATS) | **Fail, final (2026-11-14):** PR 3 recon showed careers.persistent.com and public.zwayam.com never answer Jobx's honest client (bot wall), so Zwayam won't be built |
| Deloitte USI | AVATURE | usijobs.deloitte.com/careersusi | Yes | Yes (2026-11-14, PR 4). The resolver sniffs the page's Avature meta tags to this board | All 617 (India offices of Deloitte US) | 26 in 6 days | Yes (2026-11-14): first fetch 26 jobs; re-fetch 0 new | **Pass, in V12** |
| EPAM | Own site | careers.epam.com | Yes | n/a | 703 total (API) | n/a | No. The crawler is stopped as `BOT_PROTECTED` | **Fail:** the site blocks crawlers |
| Amazon (India) | AMAZON | IND | Yes | Yes | 2,084 | 78 of the newest 100 posted in the last 6 days | Yes (2026-11-14, after PR 1): first fetch 181 jobs, 173 India; re-fetch 0 new | **Pass, in V12.** Caveat: a large board, so the feed relies on role filters |
| NTT DATA | SUCCESSFACTORS | careers-inc.nttdata.com | Yes | Yes ("NTT DATA Services", global board) | 815 of 1,361 | ~360 in 6 days (all countries), 221 of them India | Yes (2026-11-15, live fetcher check): first fetch 360 jobs in ~14 min; re-fetch 0 new in 4 s | **Pass, in V14.** Caveat: global board, so India-only users rely on their location filter |
| Cognizant | COGNIZANT | IN | Yes | Yes | 558 (India filter) | 61 in 6 days | Yes (2026-11-15, live fetcher check): first fetch 61 jobs in ~7 min (558 detail calls, the list has no dates); re-fetch 0 new in 8 s | **Pass, in V14** |
| Deloitte USI (AI&E link) | AVATURE | usijobs.deloitte.com/careersusi | Yes | Same board as the Deloitte USI row | n/a | n/a | n/a | **Already in V12**: the link is a filtered view of that board |
| Google | Own site | google.com/about/careers | Yes | n/a | n/a | n/a | No. The resolver finds nothing, even with `?location=India` | **Fail:** the site is JavaScript-only and the crawler finds no jobs |

Tested 2026-11-13 with the real local resolver (`POST /watchlist/resolve`, URL mode, read-only) and the public APIs.

Companies that pass go into the next `V1x__featured_companies_batch_N.sql` migration.
