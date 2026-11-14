# Add the missing companies (Amazon, Capgemini, Persistent, Deloitte USI), then add them and PwC to the beta list

> Status (2026-11-14): **PRs 1, 2 and 4 built**, **PR 3 stopped at its recon gate** (Zwayam not supported), and **PR 5 built** as part of V12 (see its outcome note). See the outcome notes under PR 3, PR 4 and PR 5.
>
> Original status (2026-11-13): planned, not implemented. Decisions:
> - **4 companies**, skipping Google and EPAM because their robots.txt tells crawlers to stay away (Google: `/jobs/results?page=`; EPAM: `/api`).
> - **One new `AtsPlatform` per source**, with its own fetcher, the same way Workday and Lever are built.
> - The beta "Choose companies" plan is separate and lives in `JobX/beta-company-list.md`.

## Context
Of the 7 companies the user sent, only PwC passed (it's on Workday, which Jobx already supports). Here's what happened to the rest when tested on 2026-11-13 with the local resolver:
- **Capgemini and Amazon:** they fell back to the generic CUSTOM crawler. It reads one page only, so it saw 11 of Capgemini's 728 India jobs and 10 of Amazon's 2,106.
- **Persistent (Zwayam) and Deloitte USI (Avature):** they run on ATS platforms Jobx doesn't know. For Deloitte USI, the resolver fell back to the wrong boards (Deloitte Africa and Deloitte Ireland).

The fix is a dedicated fetcher for each source. The result should be that all 4 companies fetch their complete India job lists. They then join PwC in a featured-companies batch.

## Recon results so far (read-only probes; all work with Jobx's honest user agent)

| Source | Endpoint | Paging | ID / date | Notes |
|---|---|---|---|---|
| Amazon | `GET https://www.amazon.jobs/en/search.json?country=IND&sort=recent&result_limit=100&offset=N` | offset, `hits` = 2,106 | `id_icims`; `posted_date` "November  4, 2026" | List already includes `description`, `normalized_location`, `job_path`. robots.txt allows it. About 78 India posts in 6 days, so usually 1 page. |
| Capgemini | `GET https://cg-jobstream-api.azurewebsites.net/api/job-search?page=N&size=100&country_code=in-en` | page/size, `count` = 728 | `id`; `indexed_at` (first indexed), `updated_at` (changes daily) | List includes `description_stripped`, `location`, `apply_job_url` (careers.capgemini.com). The host is fixed. |
| Persistent | Zwayam SPA: `POST {serverHostUrl}/jobs/search` (form data, `companyId`, `filterCri`, `sortCriteria: modifiedDate desc`) | TBD | TBD | `serverHostUrl` and `companyId` are loaded from the app's config at runtime. **Still needs recon** (see PR 3). |
| Deloitte USI | Avature: RSS `…/careersusi/SearchJobs/feed/` returns only 20 items, with no paging. HTML `…/SearchJobs/?jobOffset=N` returns 200 | TBD | job id is the last path segment of `/JobDetail/{slug}/{id}`; RSS `pubDate` looks unreliable (2025) | robots.txt allows it. The board sits on a **customer-owned domain**, so it needs SSRF care (see PR 4). |

## Shared recipe for each new platform
Follow the existing checklist in `jobx-backend/new-ats-add.md`. Model each fetcher on `fetcher/gusto/GustoFetcher.java` and `fetcher/workday/*` (paging).

**No DB migration is needed:** `ats_platform` is plain TEXT, and `FetcherRegistry` picks up new `@Component` fetchers automatically.

1. **Recon:**
   - Save live fixtures to `src/test/resources/fixtures/`.
   - Add a `## {Platform} — VERIFIED` section to `docs/ats-api-reference.md`.
   - Add a test company to `docs/ats-test-data.md`.
2. **Enum:** add the value to `enums/AtsPlatform.java`.
3. **Token:** validate it in `fetcher/BoardTokens.java`. A multi-part token gets its own record, following the `WorkdayToken` pattern.
4. **`resolve/AtsUrlParser.java`:**
   - a `Rule` in `PATTERNS`;
   - a narrow `HOST_HINTS` entry;
   - a `boardUrl()` case (the switch is exhaustive, so the build breaks without it);
   - `RESERVED` words if needed;
   - cases in `AtsUrlParserTest`.

   **Not** added to `CompanyResolver.PROBEABLE`: these are tenant-specific, so a token can't be guessed from a name.
5. **The fetcher `fetcher/{platform}/{Platform}Fetcher.java`:**
   - Inject `WebClient.Builder`, `ObjectMapper` and `PastTtlMemo`.
   - Paginate up to a configurable cap (`jobx.fetch.{platform}.max-pages`), logging a WARN when the cap is hit.
   - **Stop early once postings are older than `FetchFilter.isTooOld`** (sort by newest wherever the API allows it).
   - Skip `filter.isKnown` postings.
   - `previewBoard` makes exactly one request.
   - Map onto `Job`: `externalId`, `title`, `location`, `applyUrl`, `description` with `ExperienceParser.parse`, `platformPostedAt`, `rawJson`, `firstSeenAt`.
   - Package-private seams for tests: `fetchPage`, `parseList`.
6. **Tests:**
   - fixture mapping;
   - filter test (known and too-old postings are skipped, paging stops early);
   - dead/invalid-token test;
   - token hostile-input tests in `BoardTokensTest`.
7. **Frontend** (`jobx-frontend/src/app/core/models/watchlist.model.ts`):
   - the `AtsPlatform` union;
   - `PLATFORM_LABEL` (TypeScript fails without it);
   - `TOKEN_HINTS`;
   - `SUPPORTED_PLATFORMS`.

   Add **Zwayam and Avature only** to `shared/ui/auth-hero.ts` and `features/landing/landing-data.ts` `READABLE_BOARDS`. Amazon and Capgemini are single-company sources, not ATSes, so they stay out of the marketing platform lists.
8. **Docs:** the "ATS integration approach" section and the platform count in both `CLAUDE.md` files.

## PRs, in order (one PR each, easiest first)

### PR 1: `AMAZON` (Amazon India)
- **Token:** ISO-3 country, `IND`, validated `[A-Z]{3}`. The stored board is (`AMAZON`, `IND`).
- **Parser rule:** `amazon\.jobs/.*[?&]country=([A-Z]{3})`. A plain `amazon.jobs` India page maps to `IND` through a team-page rule, `amazon\.jobs/content/.+/india`.
- **Fetch:**
  - `search.json?country={token}&sort=recent&result_limit=100&offset=N`, with a page cap of 25 (2,500 jobs).
  - `externalId` = `id_icims`.
  - `applyUrl` = `https://www.amazon.jobs` + `job_path`.
  - `location` = `normalized_location`.
  - `platformPostedAt` parsed from `posted_date` (collapse the double spaces, `MMMM d, yyyy`).
  - `description` = `description` + `basic_qualifications` (HTML converted to text through Jsoup).
  - No detail calls.

### PR 2: `CAPGEMINI` (Capgemini India)
- **Token:** country site code, `in-en`, validated `[a-z]{2}-[a-z]{2}`.
- **Parser rule:** `capgemini\.com/([a-z]{2}-[a-z]{2})/careers`.
- **Fetch:**
  - `job-search?page=N&size=100&country_code={token}`, with a page cap of 20.
  - The API has no posted date. Recon must confirm that `indexed_at` means "first published" and that it can be used as `platformPostedAt`. If it doesn't, leave `platformPostedAt` null so the TTL falls back to `first_seen_at`, and accept that the first fetch imports the whole backlog of about 728 jobs.
  - `externalId` = `id`, `applyUrl` = `apply_job_url`, `description` = `description_stripped`.
  - Brand (Capgemini, Capgemini Engineering, Sogeti…) goes into `department`.

### PR 3: `ZWAYAM` (Persistent), gated on recon — STOPPED AT THE GATE 2026-11-14

> **Outcome: no-go.** With Jobx's honest user agent (and with none at all),
> `careers.persistent.com`, its `robots.txt` and `public.zwayam.com` never
> answer: the connection hangs until timeout, or is reset after ~2 minutes.
> Only a browser user agent got a response. That is a bot wall, and the API config
> (`serverHostUrl`, `companyId`) lives in the SPA bundle behind it, so the search
> API was never reached. `persistent.zwayam.com` is a "stealth mode" placeholder.
> Per the go/no-go rule, Persistent is marked unsupported. No `ZWAYAM` enum value
> was added. Details: `jobx-backend/docs/ats-api-reference.md`, "Zwayam (Persistent)".
> The PR 5 row for Persistent is dropped.
- **Recon:**
  - Find `API_LIST.serverHostUrl` (in the app's config JSON or `environment` chunk) and how `companyId` is set for careers.persistent.com.
  - Capture one `jobs/search` request and response: paging, job id, posted date, apply URL.
- **Token:** `{companyId}` on a **fixed Zwayam host**, so there's no custom-domain SSRF. If the API needs a tenant header (`TenantGroupId`), the token becomes multi-part (`companyId/tenantGroupId`) with a `ZwayamToken` record.
- **Parser rule:** custom domains can't be detected from the URL, so detect them from page HTML: a `public.zwayam.com` reference plus a companyId in the page or config. If the companyId only exists at runtime, add Persistent through the catalog/seed (featured row) instead of URL resolve.
- **Go/no-go:** if the search API needs a reCAPTCHA token or a session cookie, **stop** and mark Persistent unsupported (we never bypass bot protection).

### PR 4: `AVATURE` (Deloitte USI), gated on recon — BUILT 2026-11-14

> **Outcome: built.** Recon answers to the questions below:
> - the HTML list is server-rendered (10 cards a page, fixed);
> - it is sorted by job id, newest first;
> - detail pages carry a JSON-LD `JobPosting` with a date-only `datePosted`;
> - the RSS feed is *not* newest first, so it isn't used.
>
> Differences from the plan:
> - the token is lower-cased (`usijobs.deloitte.com/careersusi`), and requests omit the locale until the first page reveals it (`avature.portal.lang`);
> - detail URLs are rebuilt as `/{locale}/{portal}/JobDetail/{id}`;
> - robots.txt is honoured too, on every scheduled request and at add time;
> - a redirect off the token's host is refused;
> - the add-company parser reads the custom domain from the `avature.portal.urlPath` meta tag plus the page's own links to that portal;
> - `SafeUrlFetcher.fetchServed` was added so the fetcher gets the status and the final URL.
>
> Live check: 617 listed, 26 inside 6 days. The first fetch took ~170 s; a re-fetch took 2 list requests and found nothing new.
> Field notes: `jobx-backend/docs/ats-api-reference.md`, "Avature".
- **Recon:**
  - Check whether `SearchJobs/?jobOffset=N&jobRecordsPerPage=…` HTML lists jobs server-side. The static fetch returned 93 KB, but the "0 results" text needs checking.
  - Check whether job detail pages carry a JSON-LD `JobPosting` with `datePosted`.
  - If the HTML is client-rendered, the RSS feed (20 newest) is the fallback. It's enough for a frequently polled board only if the feed is newest-first. Check that.
- **Token:** `host/portal`, e.g. `usijobs.deloitte.com/careersusi` (an `AvatureToken` record).
- **Security:** the host is customer-owned, which was the reason iCIMS was dropped. Do **every** Avature request through `resolve/SafeUrlFetcher` (it has the `PrivateAddressGuard`, redirect re-checks, the 2 MB body cap and the 64 KB header limit), not the plain WebClient. Also accept only hosts that answer with Avature fingerprints (`avature.portal.*` in the HTML).
- **Parser:** detect from page HTML with the `avature\.portal\.` fingerprint plus the URL path `/{locale}/{portal}`. Add a `HOST_HINTS` entry for `avature\.net`.
- **Go/no-go:** if neither the HTML nor the feed can give the full or newest list, stop and leave Deloitte USI unsupported.

### PR 5: Featured batch (PwC + the companies that passed) — BUILT 2026-11-14

> **Outcome: built.** The beta plan hadn't shipped, so, per the dependency note
> below, the batch went into **`V12__featured_companies.sql`**. That migration
> adds the `featured` column and upserts the beta plan's 22 companies plus PwC,
> Amazon, Capgemini and Deloitte USI (26 rows). `Company` gained the `featured`
> field. Nothing reads the flag yet; the catalog endpoint, curated gates and
> chooser are still the beta plan's job (its V12 step is done).
>
> In-app test, 2026-11-14, open mode, against a scratch copy of the dev DB with
> Flyway applying V12 at startup:
>
> | Company | Resolve (URL mode) | Check now #1 | Check now #2 |
> |---|---|---|---|
> | PwC | `pwc.in/careers/experienced-jobs.html` → SNIFF WORKDAY, 3,730 roles. `pwc.in/careers.html` finds nothing | 265 new (49 in India), 184 s | 0 new |
> | Amazon | URL → AMAZON `IND`, 2,084 roles, India titles | 181 new (173 India), 41 s | 0 new, 50 s |
> | Capgemini | URL → CAPGEMINI `in-en`, 708 roles | 60 new (all India), 6 s | 0 new |
> | Deloitte USI | SNIFF → AVATURE `usijobs.deloitte.com/careersusi`, 617 roles | 26 new, 129 s | 0 new |
>
> No stored job was older than 6 days, and every board's health was SUCCESS.
> The same branch also repairs merge damage on main from the PR 1+2 / PR 3+4
> merges: `AtsPlatform.java`, `AtsUrlParserTest.java` and `watchlist.model.ts`
> no longer compiled.
Run the beta plan's testing steps on each company in open mode (`jobx.catalog.curated=false`):
1. paste the URL;
2. check the confirm card has the right company name and sample titles;
3. Watch it;
4. click "Check now";
5. check that India jobs appear in the feed.

Then write `V1x__featured_companies_batch_1.sql` with the beta plan's upsert (`ON CONFLICT (ats_platform, board_token) DO UPDATE SET featured = true, display_name = EXCLUDED.display_name`):

| Display name | Platform | Token |
|---|---|---|
| PwC | WORKDAY | pwc/wd3/Global_Experienced_Careers |
| Amazon | AMAZON | IND |
| Capgemini | CAPGEMINI | in-en |
| Deloitte USI | AVATURE | usijobs.deloitte.com/careersusi |

- **Dependency:** this needs the `featured` column from the beta plan (V12). If the beta plan hasn't shipped yet, add these rows to V12's list instead.
- **PwC needs no code and can go in right away**, ahead of the other PRs, if wanted.
- **Caveats:** PwC and Amazon (like Accenture) are large boards, so their feed relies on the user's location and role filters. Update the Candidate companies table in `beta-company-list.md` as each company passes.

## Verification (per PR)
1. `cd jobx-backend && ./mvnw test`. The new fetcher, parser, token and filter tests pass, and nothing existing breaks.
2. `cd jobx-frontend && npm test` and `ng build`. The union and `PLATFORM_LABEL` must be complete.
3. Live check against the local backend:
   - `POST /watchlist/resolve` with the careers URL returns the new platform and token, a real `jobCount` and India sample titles (using the same signed dev-token script as the 2026-11-13 tests).
   - Watch the company, then call `POST /watchlist/{id}/fetch`. India jobs are stored, and none are older than 6 days.
   - A second fetch inserts nothing new.
4. A bogus token returns 400 on add. A broken board shows FAILED health.
5. PR 4 only: a token pointing at a private or localhost host is refused by `SafeUrlFetcher`.
