# ATS API reference (verified field-level notes)

Not loaded by Claude Code by default — read this when resuming Lever/Ashby/Workable
fetcher work, or when touching Greenhouse field-parsing logic. Summary decisions live
in `CLAUDE.md`; this file is the detailed backup.

## Greenhouse — VERIFIED (Phase 0 complete)

Confirmed against a real live board (Razorpay, token
`razorpaysoftwareprivatelimited` — board token must be read from the real careers page
URL, never guessed from company name) and cross-checked against
developers.greenhouse.io/job-board.html.

- **List endpoint** `GET /v1/boards/{token}/jobs` returns: `id`, `internal_job_id`,
  `title`, `updated_at` (ISO 8601 with tz offset, e.g. `2016-01-14T10:55:28-05:00` —
  usable directly for `posted_at`), `requisition_id`, `location.name`, `absolute_url`,
  `language`, `metadata`.
- **Add `?content=true`** for: `content` (full HTML description, entity-escaped),
  `departments[]`, `offices[]`.
- **`metadata` is per-company, not a fixed schema** — e.g. Razorpay uses `"Job
  Location"`, PhonePe uses `"Requisition Location"`. Don't design the data model
  assuming a consistent shape; treat as optional/inspect-per-company, or skip for v1 matching.
- **Prospect posts pollute the `jobs` array** — "register your interest" pages with
  `internal_job_id: null`. Filter with `WHERE internal_job_id IS NOT NULL`.
- **No pagination** — full response in one call, `meta.total` gives count.
- **`first_published` is a stable cross-company field**, good for `platform_posted_at`.
- Harvest API v1/v2 deprecation (Aug 31, 2026) does **not** affect this — that's a
  separate authenticated internal-recruiter API. The public Job Board API is unaffected.

## Lever — VERIFIED (fetcher built + live-tested 2026-08-02)

`GET api.lever.co/v0/postings/{company}?mode=json`. Verified live against FamPay
(`fampay`, 14 jobs) and Sprinto (`Sprinto`, 29 jobs); identical key sets on both.
**Postman (`postman`) is dead — 404 as of 2026-08-02, dropped as a test target.**

- **Root is a bare JSON array**, not `{jobs: []}`.
- Field shape: `id` (UUID), `text` (title), `categories.{team, department, location,
  allLocations, commitment}` (`commitment` per-board optional — null-safe access),
  `createdAt` (epoch **milliseconds**, needs conversion), `hostedUrl` (posting page →
  applyUrl), `applyUrl` (bare form), `descriptionPlain`, `lists[]`, `additionalPlain`,
  plus newer `openingPlain`/`descriptionBodyPlain`. **No `updated_at` field at all.**
- **`descriptionPlain` alone is only the intro** (~1.8k chars) — the requirement
  bullets ("Must Haves" incl. "3-5 years..." experience strings) are **HTML inside
  `lists[].content`**. The fetcher assembles: `descriptionPlain` + `lists[].text` +
  stripped `lists[].content` + `additionalPlain`. Don't "simplify" this back to
  `descriptionPlain` only — it silently guts keyword and experience matching.

## Ashby — VERIFIED (fetcher built + live-tested 2026-08-02)

`GET api.ashbyhq.com/posting-api/job-board/{token}` (public path — NOT the
`jobPosting.list` RPC, which needs an API key). Verified live against Aspora
(`Aspora`, 18 jobs). Root: `{jobs: [], apiVersion}`.

Field shape: `jobs[]` with `id` (UUID), `title`, `department`, `team`,
`employmentType`, `location`, `secondaryLocations[]`, `address`, `publishedAt`
(proper ISO with offset → `platform_posted_at`), `isListed` (**filter false out**),
`isRemote`, `workplaceType`, `descriptionHtml`/`descriptionPlain`, `jobUrl`
(posting page → applyUrl), `applyUrl` (bare form).

- **Use `descriptionPlain` directly** — no HTML stripping needed.
- **`location` has trailing whitespace live** ("Bangalore ") — trim it.
- Hasura's board token is likely dead (careers page redirects to `hasura.io/careers/`
  under PromptQL branding) — Aspora is the confirmed working target.

## Workable — VERIFIED (fetcher built + live-tested 2026-08-02); TWO-CALL DESIGN

Verified live against Apna. **The list endpoint carries no description at all**, so
the fetcher makes two kinds of calls:

- **List:** `GET apply.workable.com/api/v1/widget/accounts/{token}` — root
  `{name, description, jobs: []}`. Items: `shortcode` (**the external id**), `title`,
  `city`/`country`/`state`, `url` (→ applyUrl), `published_on` (**date-only**, parsed
  as midnight UTC fallback), `created_at`, `department`, `experience` (**a seniority
  label like "Associate", NOT years — ignore it**), `locations[]`.
  **The list repeats a job once per posting location with the same `shortcode`** —
  observed live: 128 rows, 96 unique. Fetcher dedupes within the batch.
- **Detail:** `GET apply.workable.com/api/v2/accounts/{token}/jobs/{shortcode}` —
  `description` + `requirements` + `benefits` (all HTML, stripped and concatenated),
  `published` (full ISO → `platform_posted_at`), `location`, `remote`, `workplace`.
  (`/api/v1/widget/accounts/{t}/jobs/{code}` and `/api/v3/...` both 404 — v2 is the
  only working public detail path.)
- **N+1 guard:** detail is fetched only for shortcodes not already in the DB
  (`JobRepository` check inside `WorkableFetcher`). First fetch of a board pays full
  price (~96 calls for Apna, ~50s); steady state is ~0 per cycle. If a detail call
  fails, the job is still emitted from list data (null description), not dropped.

- **A TOKEN THAT WAS NEVER THEIRS RETURNS 200 WITH THE RIGHT COMPANY NAME.**
  Verified live 2026-09-06: `apply.workable.com/api/v1/widget/accounts/razorpay`
  answers `{"name":"Razorpay","description":null,"jobs":[]}`. Razorpay is a
  Greenhouse customer. The same is true for `groww`, `atlan`, `meesho` and
  `sprinto` — none of them Workable customers. These are dormant or never-used
  accounts, and Workable is happy to name them.
  This is the SmartRecruiters empty-200 problem with a sting: the echoed name
  makes a wrong token look *confirmed*. A Workable board is therefore only
  believed when it has at least one live posting — `validateBoard` (inherited
  from `AtsFetcher`, driven by `previewBoard`) rejects a zero count at add time,
  and the add-company resolver applies the same rule before it will propose a
  board. Fixture: `workable-ghost-account.json`.

Zerodha's careers page is custom-built, not Workable-hosted — Apna (`apna`) is the
confirmed working target.

## SmartRecruiters — VERIFIED (fetcher built + live-tested 2026-08-29); TWO-CALL DESIGN

Added because **PhonePe migrated here off Greenhouse**. Their old token `phonepe`
now 404s at both `boards-api.greenhouse.io` and `job-boards.greenhouse.io` (their
individual job pages 404 too, even ones still in Google's index), while their
careers feed at `phonepe.com/apollo/job-postings/latest.json` links every live
role to `jobs.smartrecruiters.com/PHONEPELIMITED/...`. Verified live against
PhonePe (`PHONEPELIMITED`, 6 postings) and Bosch (`BoschGroup`, 4,774 postings —
the pagination target).

- **List:** `GET api.smartrecruiters.com/v1/companies/{token}/postings?limit=100&offset=N`
  → `{ offset, limit, totalFound, content: [] }`. Items carry `id` → `external_id`,
  `name` → `title` (not `title`), `releasedDate` (full ISO with millis,
  `2026-08-28T11:20:45.290Z`) → `platform_posted_at`, `location.fullLocation` →
  `location` (falls back to `location.city`), plus `experienceLevel`, `function`,
  `typeOfEmployment`, `ref`.
- **PAGINATION IS MANDATORY — `limit` is silently capped at 100.** Asking for 500
  returns 100 rows with `"limit":100` echoed back, and no error. A single call
  against Bosch would quietly return the first 2% of the board and look completely
  successful. The fetcher pages on `offset` until a short or empty page arrives,
  rather than trusting `totalFound`, which can shift mid-pagination.
- **A BOGUS TOKEN RETURNS `200 {"totalFound":0,"content":[]}`, NOT 404.** Verified
  against a nonsense company id. This is unique among the five platforms and it
  breaks the `AtsFetcher` contract's assumption that an empty list means the board
  is genuinely empty — a typo'd token would look perfectly healthy and simply never
  produce a job, the same silent-empty-feed shape as the 07-18 and C++ bugs.
  Handled by `AtsFetcher.validateBoard` (default no-op, overridden here), called
  from `POST /watchlist` only when creating a company nobody watches yet; it
  rejects with **400** naming the token. Deliberately NOT enforced inside `fetch`,
  so a real board that has zero openings this week keeps working.
- **There is no company-metadata endpoint to validate against** —
  `GET /v1/companies/{token}` 404s for valid and invalid ids alike. The postings
  list is the only probe available.
- **Detail:** `GET api.smartrecruiters.com/v1/companies/{token}/postings/{id}` —
  needed because the list carries **neither a description nor an apply URL**.
  Gives `postingUrl` → `apply_url` (preferred; `applyUrl` is the same page with an
  `?oga=true` tracking param), and `jobAd.sections.{companyDescription,
  jobDescription, qualifications, additionalInformation}` — each an HTML blob with
  a `.text`, stripped and concatenated in that order, the way Lever's multi-field
  body is assembled.
- **N+1 guard:** as with Workable, detail is fetched only for ids not already in
  the DB. On Bosch that is the difference between ~2 calls and 4,774 per cycle. A
  failed detail call SKIPS the job, same reasoning as Workable — a row persisted
  without a description would never be revisited, because the guard keys off row
  existence.
- `experienceLevel` is a seniority label (`director`, `mid_senior_level`), NOT
  years — ignored, exactly like Workable's. Years come from description text via
  `ExperienceParser`.

## JazzHR — VERIFIED (fetcher built 2026-10-04); HTML TIER, TWO-CALL DESIGN

No public JSON API, so `JazzHrFetcher` parses the board page with jsoup. Verified
against Brennan Center (`brennancenter`, 21 roles), Sciaky (`sciakyinc`, 2), MRA
(`mra`, 122), Illinois SoS (`ilsos`, 18) and Inflow (`getinflow`, a real board with
nothing open).

- **Token** is the subdomain: `{sub}.applytojob.com`. It is a hostname, so it goes
  through `BoardTokens.requireSubdomainLabel` before any request. Case-insensitive
  (`BrennanCenter` serves the same board).
- **List:** `GET https://{sub}.applytojob.com/apply` → server-rendered HTML. Each
  posting is `li.list-group-item > h3.list-group-item-heading > a[href]`, the link
  being `https://{sub}.applytojob.com/apply/{code}/{slug}`. The location is the
  `<li>` holding `i.fa-map-marker`. **The whole board is one page** — 122 cards on
  `mra`, no pagination. No dates, no descriptions. `externalId` = `{code}`
  (10 alphanumerics, e.g. `KJ32rbHkxr`). Only links on the board's own host count.
- **Detail:** `GET https://{sub}.applytojob.com/apply/{code}` (the slug is
  cosmetic; the bare code returns the same page). The page carries a JSON-LD
  `JobPosting`: `title`, `description` (HTML), `datePosted` (**date-only**,
  `2026-10-01`), `validThrough`, `employmentType`, `jobLocation.address`,
  `baseSalary`. The fetcher reads JSON-LD, not CSS — it is the part of the page
  that exists for Google and least likely to move.
- **Not every detail page has the JobPosting.** 2 of Brennan Center's 21 carry
  only the `Organization` block. Those fall back to the rendered
  `#job-description` text, with no date (the TTL then runs from `first_seen_at`).
  Skipping them would lose them for good *and* cost a detail call every cycle,
  because a skipped posting is never stored.
- **Board name:** the board page has a JSON-LD `Organization` block with `name`
  ("Brennan Center for Justice"); the `<title>` is "{name} - Career Page".
- **Dead-board signals — every one throws, none is an empty list:**
  - an unknown subdomain → **302 → `https://info.jazzhr.com/job-seekers.html`**.
    The target moved since the 2026-09-27 recon (it was `jazzhr.com/job-seekers`),
    so the fetcher treats **any 3xx** as dead, not one URL. The shared WebClient
    never follows redirects, so `HtmlPage` keeps the status and `Location`;
  - a cancelled account → **200** with `<title>JazzHR - Inactive Career Page`
    (seen live on the `jazzhr` subdomain itself);
  - a 200 page with zero cards and no empty-board marker → a layout change.
- **A real empty board** says "There are no open positions at this time." in an
  `h2.page-title` and has no `li.list-group-item`. That is the only zero-card page
  read as a quiet board. It previews as 0, so `validateBoard` rejects it at add
  time, like every platform.
- **No public feed:** `/apply/jobs/feed` is a 302.
- **TTL cost:** the list has no date, so a posting past the TTL costs one detail
  call the first time it is seen. `PastTtlMemo` remembers it so it never costs
  another (it is never stored or tombstoned, so nothing else would).

## Gusto — VERIFIED (fetcher built 2026-10-04); HTML TIER, CLOUDFLARE-FRONTED

Gusto Recruiting's hosted boards. Verified against Sage Veterinary Imaging
(14 postings) and Alexandria Electric (1).

- **Token** is the board slug: the company name plus a UUID,
  `sage-veterinary-imaging-07e81227-32b5-482d-9fc0-c99bc9ad2f96`. It can never be
  guessed, so Gusto is never probed. Validated as `[a-z0-9-]{1,150}` before it goes
  into the URL path.
- **List:** `GET https://jobs.gusto.com/boards/{slug}` → server-rendered HTML,
  `<title>Careers at {Company}`. Each posting is an `a[href^=/postings/]` with an
  `h3` title, then a `p` with the location (a second `p` has pay and type). The
  link is `/postings/{company}-{title}-{uuid}`; `externalId` is that trailing
  UUID. No dates, no descriptions. An unknown board is a **404**.
- **Detail:** `GET https://jobs.gusto.com/postings/{slug}` → JSON-LD `JobPosting`:
  `description` (HTML), `datePosted` (**full ISO with offset**,
  `2026-05-14T13:01:59.000-07:00`), `validThrough`, `employmentType`,
  `hiringOrganization.name`, `jobLocation.address` (street, locality, region,
  country). The detail URL is rebuilt on the fixed host from a slug that matched
  `^/postings/[a-z0-9-]*{uuid}$`; a scraped href is never requested as-is.
- **Not every posting has JSON-LD.** 3 of Sage's 14 — all contractor roles — have
  none. Those fall back to the rendered body (`div.max-w-prose > div.mt-8`), with
  no date, for the same reason as JazzHR.
- A card can list several locations, one per `<br>` line; they are joined as
  "Round Rock, TX / Spring, TX".
- **Empty board:** not seen live (none was found during recon). A `Careers at …`
  page with the `ul.divide-y` job list rendered and empty is read as quiet; any
  other zero-posting page throws.
- **`sitemap.xml`** lists ~1,200 postings and no boards — no use for discovery,
  though a posting page links back to its board (`href="/boards/…"`).
- **BOT PROTECTION.** `jobs.gusto.com` is behind Cloudflare. It challenges some
  clients and not others:
  - curl's default user agent: **403 `Cf-Mitigated: challenge`**, "Just a
    moment…" (captured as `gusto-challenge.html`), every time;
  - a Chrome user agent: challenged on the first request;
  - this app's default client (`ReactorNetty/…`) and an honest `JobX/1.0` agent:
    **200**. Gate check: 20 of 20 board and posting requests, 1 s apart.

  The fetcher never sends a browser user agent, never retries around a challenge
  and never tries to solve one. A challenge (403/503 with a "Just a moment" or
  `challenge-platform` body) is a FAILED fetch, and a challenge during the detail
  calls stops the fetch instead of continuing to hit the site.
- **`robots.txt`** allows everything but `/login/*` and asks for **`Crawl-delay:
  1`**. Every detail call waits 1 s. Gusto boards are small businesses, so this
  costs seconds per new posting, and only for postings not already known.
- **TTL cost:** as on JazzHR, a stale posting costs one detail call ever, via
  `PastTtlMemo`.

## iCIMS — INVESTIGATED 2026-10-04; DROPPED 2026-10-25 (will not be built)

Two findings change the 2026-09-27 picture.

- **The CAPTCHA was caused by our own user agent.** With a Chrome user agent,
  every `{host}.icims.com/jobs/search?ss=1` — a made-up host included — answered
  **405 with `x-amzn-waf-action: captcha`** (an AWS WAF "Human Verification"
  page). With an honest agent (`Mozilla/5.0 (compatible; JobX/1.0)`) there was no
  challenge: guessed hosts (`careers-tesla`, `jobs-cvshealth`, a bogus one)
  returned a plain **404**, and a real one returned 200. Another reason never to
  send a browser user agent.
- **Customers are moving off the classic portal.** The real host found by
  following UCLA's careers page (`jobs.ucla.edu` links
  `careers-ucla.icims.com/jobs/login`) serves UCLA's new site, and the classic
  `in_iframe=1` search form returns only a script redirecting to
  `jobs.ucla.edu/jobs`. That new site is **iCIMS Career Sites** (formerly Jibe —
  the page is full of `jibe` references; iCIMS's own careers site is the same
  product). It has a JSON API on the **customer's own domain**:
  `GET https://jobs.ucla.edu/api/jobs?page=1&sortBy=posted_date&descending=true`
  → `{"jobs":[{"data":{slug, req_id, title, description (HTML), …}}]}`.

Why it isn't built: no live classic-portal board was found to build the planned
HTML fetcher against, and the Career Sites API needs a different design — the
token would be a whole customer domain taken from user input, which needs the
`SafeUrlFetcher`/`PrivateAddressGuard` treatment rather than `BoardTokens`. That
is a design call, not a recon gap. **Decided 2026-10-25: not worth it, iCIMS is
dropped.** `ICIMS` stays recognised but not watchable: a pasted iCIMS link gets the
honest "uses iCIMS, can't watch yet" answer.

## Rippling — VERIFIED (fetcher built + live-tested 2026-10-04); TWO-CALL DESIGN

Verified against Rippling's own board (`rippling`, 331 jobs).

- **List:** `GET api.rippling.com/platform/api/ats/v1/board/{slug}/jobs` → a bare
  JSON array, the whole board in one call (no paging). Items: `uuid` (**the
  external id**), `name` → title, `url` → apply URL
  (`ats.rippling.com/{slug}/jobs/{uuid}`), `department{id,label}`,
  `workLocation{label,id}`. **No date and no description.**
- **THE LIST REPEATS A JOB ONCE PER LOCATION** under the same `uuid`: 651 rows,
  331 jobs. The fetcher groups rows by uuid and joins their location labels
  (three shown, then "+N more"). The preview counts uuids, not rows.
- **SLUGS ARE CASE-SENSITIVE.** `rippling` is a board; `Rippling` is a 404.
- **Dead board:** an unknown slug is `404 {"error_code":"RESOURCE_NOT_FOUND",
  "message":"Job Board not found"}` on v1 (and on v2). That is a clean dead
  signal, so Rippling is in `CompanyResolver.PROBEABLE`.
- **Detail:** `GET ats.rippling.com/api/v2/board/{slug}/jobs/{uuid}` →
  `description.role` + `description.company` (HTML, stripped and joined, role
  first), `createdOn` (`2026-08-13T08:54:48.317000-07:00`, full ISO with offset)
  → `platform_posted_at`, `workLocations[]` (strings), `employmentType`,
  `companyName`. `activeJobApplication` (the application form) is dropped
  from `raw_json`. An unknown uuid is a 404.
- **Age gate runs after the detail call**, because only the detail has a date. It
  saves storing a stale posting, not the request. Known ids are still filtered
  before it.
- A paged list also exists (`ats.rippling.com/api/v2/board/{slug}/jobs`,
  `page, pageSize=20, totalItems`). It isn't used, because v1 returns everything
  in one call.

## BambooHR — VERIFIED (fetcher built + live-tested 2026-10-04); TWO-CALL DESIGN

Verified against Off Duty Management (`offdutymanagement`, 2 jobs).

- **The token is a subdomain** (`{sub}.bamboohr.com`). It goes through
  `BoardTokens.requireSubdomainLabel` before any request. The host is built only
  as `label + ".bamboohr.com"`.
- **List:** `GET {sub}.bamboohr.com/careers/list` →
  `{"meta":{"totalCount":N},"result":[…]}`. Items: `id` (**the external id**,
  a numeric string), `jobOpeningName` → title, `departmentLabel`,
  `employmentStatusLabel`, `location{city,state}`, `atsLocation{country,state,
  province,city}`, `isRemote`, `locationType`. **No date and no description.**
  A posting fills `location` *or* `atsLocation`; live, one board used both. The
  fetcher reads `location` first, then `atsLocation`.
- **Detail:** `GET {sub}.bamboohr.com/careers/{id}/detail` (JSON) →
  `result.jobOpening{description (HTML), datePosted ("2026-07-16", DATE-ONLY),
  jobOpeningShareUrl, location, atsLocation, compensation, minimumExperience}`
  plus `result.formFields` (the application form, not stored).
  `minimumExperience` is a label ("Mid-level"), NOT years, so it is ignored.
  `/careers/{id}` without `/detail` is the HTML page (used as the apply URL).
  An unknown id is a 404.
- **DEAD BOARD = 302 → `https://www.bamboohr.com/`.** Every one of ~30 random
  labels did this. WebClient doesn't follow redirects, and `retrieve()` treats a
  3xx as success, so the fetcher reads `toEntity` and checks the status itself.
- **DORMANT ACCOUNTS ANSWER 200 WITH ZERO JOBS**, like Workable's ghosts: `andela`,
  `zapier`, `toggl`, `asana`, `vercel` and `netlify` all return
  `{"meta":{"totalCount":0},"result":[]}`. `validateBoard` rejects them at add
  time, and the probe ignores them. Fixture: `bamboohr-andela-empty.json`.
- `datePosted` is judged by the **end** of its day for the TTL, as with Workable.

## Jobvite — VERIFIED (fetcher built + live-tested 2026-10-04); HTML TIER

Verified against Egnyte (`egnyte`, 26 jobs) and Nutanix (`nutanix`, 266 jobs).
**This is the first HTML-tier fetcher.** There is no public JSON API, so the
server-rendered career site is parsed with jsoup.

- **List: `GET jobs.jobvite.com/{co}/search?p={N}`, NOT `/{co}/jobs`.** The
  `/jobs` page groups jobs by category and cuts long categories off behind a
  "Show More" link. On Nutanix it showed 117 of 266 jobs. The search pages list
  everything, 50 per page:
  - cards: `td.jv-job-list-name a[href=/{co}/job/{id}]` (title and **external
    id**) and `td.jv-job-list-location` (text; a multi-site job reads
    "2 Locations");
  - `.jv-pagination-text`: "1-50 of 266";
  - `a.jv-pagination-next` is present on every page but the last.

  Pages are capped at `jobx.fetch.jobvite.max-pages` (default 20, so 1,000
  jobs), with a WARN when the cap is hit.
- **FAIL LOUDLY.** A 200 page with zero cards throws `AtsFetchException`, unless
  `.jv-page-body` contains "No results found" (Jobvite's empty-state text). That
  marker was captured from a search that matched nothing
  (`jobvite-egnyte-noresults.html`); no live board with zero openings could be
  found. Treat it as the best available signal, not a verified one.
- **Detail:** `GET jobs.jobvite.com/{co}/job/{id}` →
  `.jv-job-detail-description` (HTML; its "Description" heading is dropped)
  and **a JSON-LD `JobPosting` block** (the 2026-09-27 recon said there was none;
  there is now). From it come `datePosted` ("2026-07-14", **date-only**) →
  `platform_posted_at`, and `jobLocation[].address{addressLocality,
  addressRegion}` → location. That replaces the list's "N Locations" text.
  `raw_json` stores the JSON-LD. A page with no description is a detail
  failure: the job is skipped and retried.
- **Dead board:** an unknown company is `302 → http://search.jobvite.com/?invalid=1`
  (no longer the `/support/` URL the first recon saw). A removed job is
  `303 → /careers/{co}/jobs?error=404`. Any 3xx is treated as gone.
- **Display name:** from `<title>{Name} Careers</title>`, not the page header.
  Nutanix replaces the standard header with its own.
- **The preview count** comes from the pagination text, so it covers the whole
  board from one page.
- Not probeable: found only from a pasted URL or a sniffed careers page.
## Workday — VERIFIED (fetcher built + live-tested 2026-10-04); TWO-CALL DESIGN

Verified live against Salesforce (`salesforce/wd12/External_Career_Site`, 1,523
postings). NVIDIA (`nvidia/wd5/NVIDIAExternalCareerSite`) was spot-checked.

- **Token** is composite, `tenant/wdN/site`, because the board is addressed by
  three things that can't be derived from each other. It ends up in the **host**,
  so `WorkdayFetcher` runs it through `BoardTokens.WorkdayToken.parse` before any
  request and builds every URL from the validated parts. The site name is
  case-insensitive (`external_career_site` works too).
- **List:** `POST https://{tenant}.{wdN}.myworkdayjobs.com/wday/cxs/{tenant}/{site}/jobs`,
  body `{"appliedFacets":{},"limit":20,"offset":N,"searchText":""}` →
  `{ total, jobPostings: [{title, externalPath, locationsText, postedOn, bulletFields:[reqId]}], facets }`.
  - **`Content-Type: application/json` is required.** Without it you get a 500.
  - **`limit` above 20 is a 400**, not a silent clamp. Pages are 20.
  - **`total` is only set at offset 0.** Every later page says `0`. NVIDIA's
    `total` is exactly 2000, which looks like a cap.
  - **Newest-first.** Sampled offsets 0 / 100 / 300 / 600 / 1000 / 1500 read
    "Posted Today" → "3 Days" → "6 Days" → "17 Days" → "30+ Days". The order jitters
    at day boundaries, e.g. "Posted Yesterday" after "Posted 2 Days Ago" on page 0.
    The fetcher stops after **two** consecutive pages that are entirely past the
    TTL, so on Salesforce it pages ~16 times, not 76. `jobx.fetch.workday.max-pages`
    (default 60) only bounds a board whose dates can't be read.
  - `postedOn` is **relative text**: "Posted Today", "Posted Yesterday", "Posted N
    Days Ago", "Posted 30+ Days Ago". `WorkdayPostedOn` reads it as that day's
    midnight UTC, the same clock as the stored `startDate`, and the fetcher skips
    too-old postings before the detail call. Unknown text (another locale) is never
    "too old".
  - `locationsText` is a place, or a count ("3 Locations") for multi-location
    postings. A count is never stored as a location.
- **Detail:** `GET https://{host}/wday/cxs/{tenant}/{site}{externalPath}` →
  `{ jobPostingInfo, hiringOrganization, similarJobs }`. From `jobPostingInfo`:
  - `jobDescription` (HTML, ~5–12k chars) → stripped → `description`;
  - `startDate` (date-only, `2026-10-03`) → `platform_posted_at` at midnight UTC.
    It is in the tenant's time zone, so an Australian posting can be dated
    "tomorrow" in UTC;
  - `location` plus `additionalLocations[]` → `location`, joined with `; `;
  - also present: `jobReqId`, `timeType`, `remoteType`, `externalUrl`, `endDate`.
  Only `jobPostingInfo` is kept as `raw_json`, because `similarJobs` is noise.
  `hiringOrganization.name` is a legal entity ("621 Salesforce.com India Private
  Limited Hyderabad Branch"), so it is **not** used as the display name.
- **`external_id` = `externalPath`** (e.g. `/job/India---Hyderabad/Performance-Engineer---Software-Engineering-SMTS_JR358291`).
  It's on the list, so the N+1 guard runs before the detail call. Paths that
  aren't a plain `/job/...` are dropped, because the path is appended to a URL on
  the board's host. The req id (`bulletFields[0]` / `jobReqId`) stays in `raw_json`.
- **Apply URL** = `https://{host}/{site}{externalPath}`, the public posting page.
  It's the same as the detail's `externalUrl`.
- **Dead board:** unknown site → **404** `{"errorCode":"S21","message":"not found:
  Job_Posting_Site_ID=…"}`, unknown tenant → **422**, unknown posting → 404. All of
  them throw out of `retrieve()`, so a dead board is a FAILED fetch and a 400 at add
  time, never an empty one.
- **Detail failure** skips the posting, which is retried next cycle. Same rule as
  Workable.
- **Never probed.** The token can't be guessed from a name, so Workday is not in
  `CompanyResolver.PROBEABLE`. A careers page that only mentions `myworkdayjobs.com`
  gets the platform hint and no probe. Boards are found from a pasted link or a
  sniffed board URL.

## Avature — VERIFIED (fetcher built + live-tested 2026-11-14); HTML TIER, CUSTOMER-OWNED HOST

Recon and live test against Deloitte USI, `usijobs.deloitte.com/careersusi`.
Every request used Jobx's honest user agent (`SafeUrlFetcher.USER_AGENT`).

- **Token:** `host/portal`, lower-cased, e.g. `usijobs.deloitte.com/careersusi`
  (`BoardTokens.AvatureToken`). Avature answers `careersusi` and `careersUSI`
  the same. The host is the **customer's own domain**, not a suffix Jobx
  controls, so the shape check only rules out ports, userinfo, paths and IP
  literals. Every request goes through `SafeUrlFetcher` (address guard on every
  hop, 2 MB body cap).
- **List:** `GET https://{host}/{locale}/{portal}/SearchJobs/?jobRecordsPerPage=10&jobOffset=N`
  returns server-rendered HTML:
  - each job is an `article.article--result` card;
  - the title is a link to `…/JobDetail/{slug}/{id}`;
  - the last `span` of `.article__header__text__subtitle` is the location;
  - `data-total` is the board total (617 on 2026-11-14).
- **Paging:**
  - pages are **always 10**, whatever `jobRecordsPerPage` asks for;
  - the list is sorted by job id, highest first, so it is **newest first**;
  - past the end, a page shows `article.article--result--nojobs` ("No jobs found"), the empty-board marker.
- **Locale:** `/{portal}/SearchJobs/` with no locale **301s** to `/en_US/…`. The
  first page of a fetch uses that redirect, then reads `avature.portal.lang`
  from the page and builds every later URL with it.
- **Detail:** `GET https://{host}/{locale}/{portal}/JobDetail/{id}` (the slug
  segment is optional). It has a JSON-LD `JobPosting` with:
  - `description` (HTML), copied verbatim into `qualifications`,
    `responsibilities` and `skills` too;
  - `datePosted`, date-only (`"2026-11-11"`), read as midnight UTC;
  - `identifier.value` = the id;
  - `jobLocation` with every field blank, so the card's location is kept.
- **Fingerprint:** every portal page carries `<meta name="avature.portal.urlPath" content="careersUSI"/>`,
  plus `avature.portal.lang`/`.id`/`.name`. The fetcher refuses a page whose
  `urlPath` doesn't name the token's portal, so a token can't make Jobx poll an
  arbitrary public page. `AtsUrlParser` uses the same meta tag, plus the page's
  own absolute links to that portal, to name the host. A custom-domain URL
  alone can't be recognised.
- **Dead board:** an unknown portal is a **404**. A bogus job id 302s to `/{portal}/Error`.
- **robots.txt:** `Disallow: /` with an allow-list. `Allow: /*/careers` and
  `Allow: /careers` prefix-match `/en_US/careersusi/…` and `/careersusi/…`, so
  the portal is allowed. The fetcher asks `RobotsTxt` before the scheduled list
  and detail requests and at add time (`validateBoard`). A bogus portal on this
  host fails that check first.
- **RSS** `…/SearchJobs/feed/` returns only 20 items. It is **not** newest first
  (it opens with May 2025) and has no paging, so it isn't used.
- **Cost:**
  - the first fetch pays one detail call per posting until two list pages in a row bring nothing new and in date;
  - live, that was 26 jobs inside 6 days in ~170 s, with a 500 ms pause between requests;
  - a second fetch is two list requests (~4 s);
  - postings already found too old are remembered (`PastTtlMemo`).
- **Known limitation:** a posting re-dated without a new id sorts where its old
  id puts it, and is seen only if paging reaches it.

## Zwayam (Persistent) — INVESTIGATED 2026-11-14; NOT SUPPORTED (bot wall)

Recon gate for add-missing-companies PR 3, run with Jobx's honest user agent.
**No-go.**

- `careers.persistent.com`, its `robots.txt` and `public.zwayam.com` **never
  answer** an honest client. With the Jobx UA or no UA, the connection hangs
  until timeout (20–30 s) or is reset after ~2 minutes. Only a browser user
  agent got an answer. That is user-agent filtering, a bot wall, and the
  project rule is to never get past one by spoofing a browser.
- The search API's `serverHostUrl` and `companyId` are only in the SPA bundle,
  which is behind the same wall, so the API was never reached.
- `persistent.zwayam.com` answers 200, but it is a "We're in stealth mode"
  placeholder with no jobs.
- Outcome: no `ZWAYAM` platform is added. Persistent stays unsupported. If
  their careers page ever answers an honest client, re-run the PR 3 recon in
  `docs/add-missing-companies-plan.md`.
## Amazon (amazon.jobs) — VERIFIED (fetcher built + live-tested 2026-11-14); ONE-CALL, NOT AN ATS

Amazon's own job search. One company, so the board token is the **country** the
search is narrowed to: an ISO-3 code, `IND`. Platform `AMAZON`.

- **List (everything we need):** `GET https://www.amazon.jobs/en/search.json?country={ISO3}&sort=recent&result_limit=100&offset=N`
  → `{error, hits, jobs:[…]}`. `hits` is the whole country (India: 2,085).
  robots.txt allows `/en/search.json` (it only disallows `/internal`). An honest
  user agent is served normally.
- **Row fields used:** `id_icims` (8 digits) → `external_id`; `title`;
  `job_path` (`/en/jobs/{id_icims}/{slug}`) → apply URL `https://www.amazon.jobs` + path;
  `normalized_location` (`Bengaluru, Karnataka, IND`) → location;
  `posted_date` → `platform_posted_at`; `description`, `basic_qualifications`,
  `preferred_qualifications` (HTML with `<br/>`) → description, joined with
  headings, HTML stripped. Experience lives in the qualification lists ("3+ years
  of…"). `job_category` → department; `job_schedule_type` (`full-time`) →
  employment type. No detail call.
- **`posted_date`** is `"November 13, 2026"`, and single-digit days have **two
  spaces** (`"November  6, 2026"`). Read as that day's midnight UTC, the same clock
  as Workday.
- **Paging:** `result_limit` above 100 returns `jobs: null` (not a clamp), so pages
  are 100. `sort=recent` is by creation date, newest first, but `posted_date`
  jitters around it ("November 14" after "November 13"), so paging stops after
  **two whole pages past the TTL**, as on Workday. Cap
  `jobx.fetch.amazon.max-pages` (25). Live: 181 India postings inside six days,
  ~22 s for the first fetch.
- **Dead signal:** an unknown country (`ZZZ`) is `200 {"hits":0,"jobs":[]}`, never
  a 404, so the default `validateBoard` rejects it at add time (zero live roles).
  `jobs: null` or a non-null `error` throws.
- **URL forms:** `amazon.jobs/en/search?…&country=IND`, also `country[]=IND` and
  `country%5B%5D=IND`. A link without `country` (e.g. `amazon.jobs/en/`) only
  gives the `AMAZON` platform hint. The plan's team-page form
  (`amazon.jobs/content/…/india`) was checked and 404s, so it is not parsed.
- Never probed (not in `PROBEABLE`).

## Capgemini — VERIFIED (fetcher built + live-tested 2026-11-14); ONE-CALL, NOT AN ATS

Capgemini's own job-search API, which its careers pages call. One company
(brands Capgemini, Capgemini Engineering, Capgemini Invent, Sogeti…), so the
board token is the **country site code** from its careers URL:
`capgemini.com/in-en/careers` → `in-en`. Platform `CAPGEMINI`.

- **List:** `GET https://cg-jobstream-api.azurewebsites.net/api/job-search?page=N&size=100&country_code={site}`
  → `{count, total, data:[…], took, …}`. India: `count` 708. Fixed host; the
  token only goes into a query parameter.
- **Row fields used:** `id` (`569641-en_GB_SAPBTP`) → `external_id`; `title`;
  `apply_job_url` (`https://careers.capgemini.com/job/…`, kept only if https on a
  `capgemini.com` host) → apply URL; `location` (a comma list of cities);
  `description_stripped` → description (falls back to `description` HTML);
  `indexed_at` → `platform_posted_at`; `brand` → department; `contract_type`
  (`Permanent`) → employment type. Rows with a `deleted_at` are skipped. The HTML
  `description` is dropped from `raw_json` (it repeats `description_stripped`).
- **`page` is 1-based.** `page=0` silently returns page 1, so paging starts at 1.
  `size=500` works, but pages of 100 keep each response small.
- **No order you can use.** Rows come roughly by `updated_at`, and `sort`,
  `sort_by`, `sort_order` change nothing. So every page is read (India: 8),
  capped by `jobx.fetch.capgemini.max-pages` (20).
- **No posting date. `indexed_at` is used instead.** Over all 708 India rows,
  `indexed_at` spreads from 2025-06 to today with ~10 a day (60 inside six days),
  which is what a first-published date looks like. `updated_at` is restamped in
  bulk (74 rows today). The careers site's own `datePosted` on a posting page is no
  better: it showed today for a posting indexed a month earlier. At worst
  `indexed_at` is later than the real date and keeps a posting a little longer.
  **Not yet confirmed over time**: re-check that a row's `indexed_at` does not
  change between days.
- **Dead signal:** an unknown site code (`zz-zz`) is `200 {"count":0,"data":[]}`,
  so the default `validateBoard` rejects it at add time.
- **URL forms:** `capgemini.com/{xx-xx}/careers/…` and the API URL itself
  (`…/api/job-search?…country_code=in-en`). The careers pages also contain
  `cg-jobstream-api.azurewebsites.net`, which is the `CAPGEMINI` hint. Never probed.

## SuccessFactors (RMK) — VERIFIED (fetcher built 2026-11-15); HTML TIER, CUSTOMER-OWNED HOST

SAP SuccessFactors Recruiting Marketing (RMK, formerly jobs2web) career sites.
Verified on NTT DATA, `careers-inc.nttdata.com` (add-missing-companies batch 2, PR 6).

- **Token:** the hostname (`BoardTokens.requireHostname`, lower-cased). As with Avature,
  the host is the customer's own domain, so every request goes through `SafeUrlFetcher`,
  a redirect off the host is refused, and robots.txt is honoured at add time and on every poll.
- **List:** `GET https://{host}/search/?q=&sortColumn=referencedate&sortDirection=desc&startrow=N`.
  It returns server-rendered `tr.data-row` rows:
  - `a.jobTitle-link` → `/job/{slug}/{id}/`;
  - `td.colLocation span.jobLocation` ("Hyderabad, TG, IN");
  - `td.colDate span.jobDate` ("Nov 15, 2026", English);
  - phone duplicates of each, which are ignored.

  Pages are a fixed 25. `.paginationLabel` reads "Results 1 – 25 of 1362". With
  `sortColumn=referencedate` the list is **newest first** (checked at rows 0, 100, 300
  and 600), so paging stops at the first row past the TTL, before that row's detail call.
- **Detail:** `GET https://{host}/job/x/{id}/`. The slug is ignored, so the URL is
  rebuilt from the id. The page carries schema.org microdata, not JSON-LD:
  `[itemprop=description]` (`.jobdescription`) and `datePosted`
  ("Sun Nov 15 08:00:00 UTC 2026"). The list's date is used. An unknown id is a
  **302 to `/errorpage/?errortype=Exception`**.
- **Fingerprint:** every page runs `j2w.init({...})` and has a
  `<link rel="canonical" href="https://{host}/...">`. The fetcher refuses a list
  page without `j2w.init(`. The resolver recognises a site from its page (both
  signals), never from its URL: `/default/go/View-All-Jobs/3020100/` looks like
  any careers page.
- **Empty search:** "There are currently no open positions matching …". A page
  past the end has 0 rows and is never reached, because paging stops on the total.
- **Display name:** the page `<title>` minus " Jobs" ("NTT DATA  Services Jobs" →
  "NTT DATA Services").
- **Quirks:**
  - `<meta name="robots" content="noindex">` only concerns indexing.
  - robots.txt disallows `/services/` (the RSS feeds), `/talentcommunity/` and
    similar, but allows `/search/` and `/job/`.
  - The NTT pages also link an iCIMS board (`quebec-nttdata.icims.com`). iCIMS has
    no fetcher, so the resolver skips it.
- **Volume:** NTT DATA lists 1,362 postings, all countries; 815 of them are in India.
  About 30–35 new postings a day.

## Cognizant (careers.cognizant.com) — VERIFIED (fetcher built 2026-11-15); HTML TIER, NOT AN ATS

Cognizant's own careers site (add-missing-companies batch 2, PR 7). The host is fixed.

- **Token:** an ISO-2 country with a known site. `BoardTokens.requireCognizantCountry`
  takes `IN`, which maps to site `india-en` and `cname=India`. Adding a country is one
  row, after checking it live.
- **List:** `GET https://careers.cognizant.com/{site}/jobs/?cname={name}&ccode={code}&pagesize=50&page=N`
  returns `div.card-job[data-id]` cards:
  - `a.js-view-job` → `/{site}/jobs/{id}/{slug}/`;
  - `ul.job-meta > li`: the location, then the category (stored as `team`);
  - `#js-job-search-results[data-results]` is the total (India: 558).

  `page` is 1-based, and `pagesize` is capped at 50. Ids are 11–12 digits
  (`00070228321`).
- **No date order and no dates in the list.** `orderby=0..3` gives the same order. So
  every page is read (12), a new id costs one detail call, and a stale one goes into
  `PastTtlMemo`. The first fetch therefore makes ~558 detail calls.
- **Detail:** JSON-LD `JobPosting` with `identifier`, HTML `description`, date-only
  `datePosted` ("2026-11-14") and `employmentType` ("FULL_TIME"). `/{site}/jobs/{id}/`
  without the slug is a 302 to the slugged URL. An unknown id is a 404.
- **Filters:**
  - without `cname`, the India site lists **global** jobs (1,945);
  - `location=India&ccode=IN` alone gives 0 results ("Sorry, there are no results
    that match your selected criteria"), the marker for an empty search;
  - a page past the end shows no cards and no message. It is accepted as empty only
    because its page number is past `data-results`.
- **Cloudflare:**
  - an **HTTP/2 client gets a challenge** (`403`, `cf-mitigated: challenge`, "Just a moment...");
  - plain HTTP/1.1 with the honest Jobx UA and an `Accept` header gets a 200.
    `SafeUrlFetcher` (reactor-netty, HTTP/1.1) sends exactly that;
  - a challenge page is a FAILED fetch, never worked around.
- **robots.txt:** allows `/{site}/jobs/`. `sitemap.xml` (7 MB) has a `lastmod` per job
  that matched `datePosted`, but it is over the 2 MB fetch cap and isn't used.

## Bogus-token behaviour (recon 2026-10-31, for empty-board watching)

Checked with curl and an honest user agent against the list endpoints the fetchers
call, using the made-up token `jobx-bogus-token-zz91` alongside a known-good one:

| Platform | Bogus token | Known-good token |
|---|---|---|
| Greenhouse | **404** `{"status":404,"error":"Job not found"}` | 200 (`razorpaysoftwareprivatelimited`) |
| Lever | **404** `{"ok":false,"error":"Document not found"}` | 200 (`fampay`) |
| Ashby | **404** `Not Found` (plain text) | 200 (`atlan`) |
| Workable | 200 with an empty `jobs` array (ghost account, see above) | |
| SmartRecruiters | 200 `{"totalFound":0,"content":[]}` (see above) | |

On these three platforms `previewBoard` throws on the 404, so an empty 200 proves
the board exists. They override `AtsFetcher.distinguishesMissingBoard()` to
`true`, which lets a board with zero open roles be watched when it came from a
pasted link (URL) or the company's own careers page (SNIFF). PROBE and CATALOG
candidates still need live roles. Rippling, BambooHR and Workday also have a clean
dead-board signal (above), but they haven't been opted in. Opting a platform in
means repeating this check and updating `ValidateBoardTest`.
## Department, team and employment type (display-only, V8, 2026-10-31)

Read by each fetcher into `jobs.department` / `team` / `employment_type` via
`JobLabels`. Never scored. Paths confirmed against the fixtures:

| Platform | department | team | employment type |
|---|---|---|---|
| Greenhouse (`?content=true`) | `departments[0].name` | none | none |
| Lever | `categories.department` (FamPay/Sprinto omit it) | `categories.team` | `categories.commitment` (`Full Time`; Sprinto puts `Remote` here, kept as-is) |
| Ashby | `department` | `team` (often equals department) | `employmentType` (`FullTime`) |
| SmartRecruiters (list item) | `department.label` (PhonePe sends `{}`) | none | `typeOfEmployment.label` (`Full-time`) |
| Workable (widget list row) | `department` | none | `employment_type` (`Full-time`) |
| BambooHR (list row) | `departmentLabel` | none | `employmentStatusLabel` (`employmentType` is usually null) |
| Rippling (v1 list row) | `department.label` | none | not mapped: the v2 detail's `employmentType` has label and id swapped (`{"label":"SALARIED_FT"}`) |
| Workday (detail `jobPostingInfo`) | none | none | `timeType` (`Full time`) |
| Amazon (list row) | `job_category` | none | `job_schedule_type` (`full-time`) |
| Capgemini (list row) | `brand` (Capgemini, Capgemini Engineering, …) | none | `contract_type` (`Permanent`, kept as written) |
| Jobvite, JazzHR, Gusto | not mapped (HTML tier) | | |

## Test fixtures

Real captured responses live in `src/test/resources/fixtures/` and back the fetcher
unit tests: `ashby-aspora.json`, `lever-fampay.json`, `lever-sprinto.json`,
`workable-apna.json` (list), `workable-v2-job.json` (detail) — all 2026-08-02 — plus
`smartrecruiters-phonepe.json` (list) and `smartrecruiters-phonepe-detail.json`
(detail), captured 2026-08-29. HTML-tier pages captured 2026-10-04:
`jazzhr-brennancenter-list.html`, `jazzhr-brennancenter-detail.html`,
`jazzhr-getinflow-empty.html` (a real empty board), `jazzhr-inactive.html` (a
cancelled account), `gusto-sage-board.html`, `gusto-sage-posting.html` and
`gusto-challenge.html` (the Cloudflare page curl's user agent is served). If a
board's live shape drifts, re-capture with curl and update both fixture and mapping.
(detail), captured 2026-08-29. Captured 2026-10-04:
- **Rippling:** `rippling-rippling-v1-list.json`, which is the first five jobs of
  the live list with every per-location row kept (15 rows), and
  `rippling-rippling-v2-detail.json`.
- **BambooHR:** `bamboohr-offdutymanagement-list.json`,
  `bamboohr-offdutymanagement-detail.json` and `bamboohr-andela-empty.json`.
- **Jobvite:** `jobvite-egnyte-search.html`, `jobvite-nutanix-search-p0.html`
  and `jobvite-nutanix-search-p5.html` (the last page), plus
  `jobvite-egnyte-detail.html` and `jobvite-egnyte-noresults.html`.

If a board's live shape drifts, re-capture with curl and update both fixture
and mapping.
(detail), captured 2026-08-29 — plus `workday-salesforce-list.json` (page 0,
`total` 1523) and `workday-salesforce-detail.json`, captured 2026-10-04. Avature,
captured 2026-11-14 from Deloitte USI: `avature-deloitteusi-list-p0.html` (page 0,
`data-total` 617), `avature-deloitteusi-list-last.html` (offset 610, 7 cards),
`avature-deloitteusi-list-nojobs.html` (offset 620, the no-jobs marker) and
`avature-deloitteusi-detail.html` (posting 375189). If a board's live shape drifts, re-capture with curl
`total` 1523) and `workday-salesforce-detail.json`, captured 2026-10-04 — plus,
captured 2026-11-14, `amazon-ind-list.json` (first four rows of the India page and
one with a two-space single-digit date), `amazon-unknown-country.json` (`ZZZ`),
`capgemini-in-en-list.json` (five rows, one per brand first) and
`capgemini-unknown-country.json` (`zz-zz`). If a board's live shape drifts, re-capture with curl
and update both fixture and mapping.

## Careers-page URL forms (for ATS detection, verified live 2026-09-06)

The add-company flow reads a board out of a careers page. These are the public
*page* hosts, distinct from the API hosts above, and `AtsUrlParser` matches both.

| Platform | Public board URL |
|---|---|
| Greenhouse | `job-boards.greenhouse.io/{token}`, `boards.greenhouse.io/{token}`, `boards.greenhouse.io/embed/job_board?for={token}` |
| Lever | `jobs.lever.co/{token}` |
| Ashby | `jobs.ashbyhq.com/{token}` |
| Workable | `apply.workable.com/{token}` |
| SmartRecruiters | `jobs.smartrecruiters.com/{token}` |
| JazzHR | `{token}.applytojob.com/apply`, `{token}.applytojob.com/apply/{code}/{slug}` |
| Gusto | `jobs.gusto.com/boards/{token}` (a posting link, `jobs.gusto.com/postings/…`, names only the platform) |
| Rippling | `ats.rippling.com/{token}/jobs` (token is case-sensitive) |
| BambooHR | `{token}.bamboohr.com/careers` |
| Jobvite | `jobs.jobvite.com/{token}/jobs` (also `/{token}/search`, `/{token}/job/{id}`) |
| Workday | `{tenant}.{wdN}.myworkdayjobs.com/{site}`, optionally with a locale (`/en-US/{site}`) → token `tenant/wdN/site` |
| Avature | `{label}.avature.net/{locale?}/{portal}` → token `{label}.avature.net/{portal}`. On a customer domain (`usijobs.deloitte.com/en_US/careersUSI`) only the page's `avature.portal.urlPath` meta tag identifies it → token `usijobs.deloitte.com/careersusi` |
| Amazon (not an ATS) | `www.amazon.jobs/en/search?…country=IND` (also `country[]=`, `country%5B%5D=`) → token `IND` |
| Capgemini (not an ATS) | `www.capgemini.com/in-en/careers/…` → token `in-en` |

**REGIONAL HOSTS ARE NOT OPTIONAL.** Groww's careers page links
`job-boards.**eu**.greenhouse.io/groww`. A pattern anchored on
`boards.greenhouse.io` finds nothing on the second company anyone tests. Lever
has `jobs.eu.lever.co` likewise.

What sniffing a live careers page actually yields, measured across four boards:

| Page | Outcome |
|---|---|
| `razorpay.com/jobs` | token found — `razorpaysoftwareprivatelimited`, which no guess from the name reaches |
| `groww.in/careers` | token found, via the EU host |
| `atlan.com/careers` | **platform only** — `*.ashbyhq.com` appears solely in a CSP header; the board is client-rendered |
| `fampay.in/careers` | nothing — SPA, no ATS reference in server HTML |

So sniffing hits about half of careers pages, and slug probing covers exactly the
half it misses (atlan → `atlan`, fampay → `fampay`). Neither is sufficient alone.
Page fixtures for the first three are in `src/test/resources/fixtures/careers-*.html`.
