# ATS test data — companies, board tokens, fetchers

Manual-testing reference for a **clean database**. Every token below was hit live
against its public ATS API on **2026-08-22** and returned HTTP 200 with the job
count shown. Field-level API notes live in `ats-api-reference.md`; this file is
just "what to type into the app".

> **Board tokens are case-sensitive.** `Sprinto`, `Aspora` and
> `razorpaysoftwareprivatelimited` are exactly as written. Lever and Ashby 404 on
> the wrong case, which the app surfaces as **502 / Refresh issue** — not a bug.

---

## The companies

`Usable jobs` = what actually lands in the `jobs` table after the fetcher's own
filtering (Greenhouse drops prospect posts, Ashby drops `isListed: false`,
Workable dedupes repeated shortcodes). Counts drift as boards change — they are a
sanity check, not an assertion.

### GREENHOUSE — `GreenhouseFetcher`

| Company  | Board token                      | Usable jobs | Notes |
|----------|----------------------------------|-------------|-------|
| Razorpay | `razorpaysoftwareprivatelimited` | 25          | India fintech; the original verification board |
| PhonePe  | `phonepe`                        | 68          | 1 prospect post filtered out (`internal_job_id: null`) |
| Groww    | `groww`                          | 5           | Tiny board — good for a fast end-to-end pass |
| Mixpanel | `mixpanel`                       | 96          | Non-India, engineering-heavy titles |
| GitLab   | `gitlab`                         | 204         | Largest board here; use it to feel pagination + scoring at volume |

### LEVER — `LeverFetcher`

| Company    | Board token  | Usable jobs | Notes |
|------------|--------------|-------------|-------|
| FamPay     | `fampay`     | 14          | Small, India, mixed eng/design/marketing |
| Sprinto    | `Sprinto`    | 35          | **Capital S** |
| Meesho     | `meesho`     | 49          | India e-commerce |
| Zeta       | `zeta`       | 23          | India fintech |
| Porter     | `porter`     | 28          | India logistics |
| Netomi     | `netomi`     | 24          | AI / customer support |
| MindTickle | `mindtickle` | 21          | India SaaS |

### ASHBY — `AshbyFetcher`

| Company | Board token | Usable jobs | Notes |
|---------|-------------|-------------|-------|
| Aspora  | `Aspora`    | 6           | **Capital A**; was 18 on 2026-08-02, the board shrank |
| Atlan   | `atlan`     | 5           | India data-catalog startup |
| Linear  | `linear`    | 32          | |
| Sardine | `sardine`   | 35          | Fintech / risk |
| Notion  | `notion`    | 128         | Large board |
| Ramp    | `ramp`      | 136         | Large board |

### WORKABLE — `WorkableFetcher`

**Workable is the slow one.** The list endpoint carries no descriptions, so the
first fetch of a board makes one extra detail call per job. Apna's first fetch
takes roughly a minute; later fetches are near-instant because the N+1 guard only
fetches details for shortcodes not already stored.

| Company   | Board token | List rows | Unique jobs | Notes |
|-----------|-------------|-----------|-------------|-------|
| Epignosis | `epignosis` | 5         | 4           | **Start here** — smallest Workable board, whole flow in seconds |
| Foodics   | `foodics`   | 22        | 21          | MENA; 1 duplicate shortcode |
| Apna      | `apna`      | 158       | 126         | India; 32 duplicate rows — the board that proves shortcode dedup works |

### JAZZHR — `JazzHrFetcher` (counted 2026-10-04)

HTML tier, two calls like Workable: a first fetch pays one detail page per posting.
The token is the subdomain of `{token}.applytojob.com`.

| Company                     | Board token     | Jobs | Notes |
|-----------------------------|-----------------|------|-------|
| Sciaky                      | `sciakyinc`     | 2    | **Start here** — smallest live board |
| Associated Metal Forming    | `associatedspring` | 7 | |
| Illinois Secretary of State | `ilsos`         | 18   | |
| Brennan Center for Justice  | `brennancenter` | 21   | The fixture board |
| MRA Recruiting Services     | `mra`           | 122  | Largest seen; still one page, no pagination |
| Inflow                      | `getinflow`     | 0    | Real but empty — rejected at add time (no live roles) |

**End to end in the app, 2026-10-25** (test account `html-e2e@jobx.dev`, the
password from the curl example below). Pasting each careers URL into the add-company
modal gave a real confirmation card (Sciaky 1 role, Brennan Center 22, Illinois SoS 19).
Watching ran the first fetch at once: Sciaky and Brennan Center stored 0 because every
posting was past the 6-day TTL (real dates, Oct 3–6), and **`ilsos` stored 7** (4 dated, 3
with no JSON-LD through the page-body fallback) and scored 3 matches into the feed.
A second "Check now" cost 1 detail call. That call is the TTL-boundary bug below; the 7
stored and 10 stale postings cost nothing. A bogus token, a hostile `evil.com#` and an
`ICIMS` add all answered 400. A token broken in the DB turned the board FAILED ("does
not exist (redirected to …)", shown as "Refresh issue"), and restoring it brought it back
to SUCCESS. **`ilsos` is the board to use for a live check:** it has fresh postings.

**Known bug (found 2026-10-25):** JazzHR (and Jobvite) judge a date-only posting by
the *end* of its day, but `FetchScheduler` judges it at midnight. A posting dated on the
cutoff day passes the fetcher, is dropped by the scheduler and is never put in
`PastTtlMemo`, so it costs a detail call every cycle that day. Workday hit the same bug
and fixed it by reading the date at midnight.

### GUSTO — `GustoFetcher` (counted 2026-10-04)

HTML tier, two calls, and every detail call waits 1 s (`robots.txt` Crawl-delay).
The token is the whole board slug, company name plus UUID — copy it from the
board URL, or open any posting and follow its link to the board.

| Company                 | Board token | Jobs | Notes |
|-------------------------|-------------|------|-------|
| Alexandria Electric     | `alexandria-electric-llc-7ca8ffc5-3b8d-421b-a0ed-c7e3dfc7303d` | 1 | Smallest |
| Sage Veterinary Imaging | `sage-veterinary-imaging-07e81227-32b5-482d-9fc0-c99bc9ad2f96` | 14 | The fixture board; many postings are months old, so most are dropped by the 6-day TTL |

**2026-10-25: Cloudflare now challenges the app's own client.** Adding Sage through the
modal hit `ChallengedException` on both resolve attempts (on 2026-10-04 the same client
got 20/20 × 200). Gusto boards can't be added or fetched until that changes. No other
client or user agent was tried (CLAUDE.md: never bypass bot protection). Two UI
consequences: the modal says "We can't watch this one yet" and the request is logged in
`unsupported_board_requests`, because the resolver reads a challenge as "no live roles".
Rippling, BambooHR and Jobvite are two-call fetchers too, so the first fetch of a
board pays one detail call per job. Verified live 2026-10-04.

### RIPPLING — `RipplingFetcher`

| Company  | Board token | List rows | Unique jobs | Notes |
|----------|-------------|-----------|-------------|-------|
| Rippling | `rippling`  | 651       | 331         | Rows repeat once per location. **Case-sensitive**: `Rippling` is a 404. Careers URL `ats.rippling.com/rippling/jobs` |

### BAMBOOHR — `BambooHrFetcher`

| Company             | Board token         | Jobs | Notes |
|---------------------|---------------------|------|-------|
| Off Duty Management | `offdutymanagement` | 2    | Small board; careers URL `offdutymanagement.bamboohr.com/careers` |
| Andela              | `andela`            | 0    | Real but empty (dormant). Add is rejected with 400 (no live roles) |

### JOBVITE — `JobviteFetcher`

| Company | Board token | Jobs | Notes |
|---------|-------------|------|-------|
| Egnyte  | `egnyte`    | 26   | **Start here**: one search page. Careers URL `jobs.jobvite.com/egnyte/jobs` |
| Nutanix | `nutanix`   | 266  | 6 search pages of 50 — the pagination case. First fetch takes a few minutes |
### WORKDAY — `WorkdayFetcher` (verified 2026-10-04)

The token has three parts, `tenant/wdN/site`, all read off the careers URL
`https://{tenant}.{wdN}.myworkdayjobs.com/en-US/{site}`. Pasting that URL into
the add-company modal fills them in. Like Workable, the first fetch makes one
detail call per posting, but only for postings inside the 6-day TTL. The list is
newest-first, so paging stops once it has run past that window.

| Company    | Board token                            | Listed (`total`) | Notes |
|------------|----------------------------------------|------------------|-------|
| Salesforce | `salesforce/wd12/External_Career_Site` | 1,523            | The recon board; ~300 postings inside 6 days, so the first fetch pages ~16 times |
| NVIDIA     | `nvidia/wd5/NVIDIAExternalCareerSite`  | 2,000            | `total` looks capped at 2000; paging is bounded by `jobx.fetch.workday.max-pages` anyway |

Dead boards fail loudly: an unknown site is a 404 (`salesforce/wd12/NoSuchSite`)
and an unknown tenant is a 422. Both give a 400 at add time and FAILED health on a
watched board.

### AVATURE — `AvatureFetcher` (verified 2026-11-14)

The token is `host/portal`, read off the careers page. Pasting
`https://usijobs.deloitte.com/en_US/careersUSI/SearchJobs` into the add-company
modal (URL mode) sniffs it: the URL alone doesn't say Avature, the page's meta
tags do.

| Company      | Board token                       | Listed (`data-total`) | Notes |
|--------------|-----------------------------------|-----------------------|-------|
| Deloitte USI | `usijobs.deloitte.com/careersusi` | 617                   | ~26 postings inside 6 days. The first fetch takes ~3 minutes (one detail call per posting plus a 500 ms pause); later fetches take two list requests |

Dead boards: `usijobs.deloitte.com/nosuchportalxyz` is refused at add time
(robots.txt on that host allows only real portals; the portal itself 404s).
A host that isn't an Avature portal (`www.example.com/careers`) fails the
fingerprint check. `127.0.0.1/careers` and `localhost/careers` are rejected by
token validation before any request.
### AMAZON — `AmazonFetcher` (verified 2026-11-14)

Not an ATS: the token is the country code. Paste
`https://www.amazon.jobs/en/search?base_query=&loc_query=India&country=IND`.

| Company | Board token | Listed (`hits`) | Notes |
|---------|-------------|-----------------|-------|
| Amazon  | `IND`       | 2,085           | ~180 inside 6 days; the first fetch took ~22 s live. `ZZZ` → 400 (no live roles) |

### CAPGEMINI — `CapgeminiFetcher` (verified 2026-11-14)

Not an ATS: the token is the site code. Paste `https://www.capgemini.com/in-en/careers/`.

| Company   | Board token | Listed (`count`) | Notes |
|-----------|-------------|------------------|-------|
| Capgemini | `in-en`     | 708              | Every page is read (8). ~60 inside 6 days by `indexed_at`. `zz-zz` → 400 (no live roles) |

### SUCCESSFACTORS — `SuccessFactorsFetcher` (verified 2026-11-15)

Paste `https://careers-inc.nttdata.com/default/go/View-All-Jobs/3020100/`. The site
is recognised from its page (`j2w.init` plus the canonical link); the page also links
an iCIMS board, which is skipped.

| Company  | Board token               | Listed | Notes |
|----------|---------------------------|--------|-------|
| NTT DATA | `careers-inc.nttdata.com` | 1,361  | ~360 inside 6 days (221 India); the first fetch took ~14 min live; a re-fetch is 2 list pages |

### COGNIZANT — `CognizantFetcher` (verified 2026-11-15)

Not an ATS: the token is the country. Paste `https://careers.cognizant.com/india-en/`.

| Company   | Board token | Listed (`data-results`) | Notes |
|-----------|-------------|-------------------------|-------|
| Cognizant | `IN`        | 558                     | Every page is read (12). 61 inside 6 days; the first fetch took ~7 min (a detail call per id). `US` → 400 (unknown country) |

---

## Fast manual run (clean DB)

1. **Register** a fresh user in the app (`/register`). A brand-new account should
   land on the onboarding state, not an error — the `GET /profile/filter` 404 is
   expected and handled.
2. **Set a filter profile** (Profile page, or `PUT /profile/filter`). See the
   suggested profile below — a bad one silently yields zero matches.
3. **Add companies** (Add company button, or `POST /watchlist`). Suggested minimum
   spread, one per fetcher, all small boards: Groww · FamPay · Atlan · Epignosis.
4. **Check now** on each row, or wait for `FetchScheduler` (every 30 min).
5. Feed should populate with scored matches. Save / Mark applied / Dismiss, reload,
   confirm they persisted.

### Suggested filter profile that actually matches

```json
{
  "keywords": ["engineer", "software", "backend", "java", "python", "data", "product", "designer"],
  "excludeWords": ["sales", "recruiter"],
  "expMin": 2,
  "expMax": 6
}
```

**Why the exclude list is so short:** hard exclusion scans the *whole
description*, and ATS boilerplate is full of innocent words. `lead` and `intern`
once matched every Razorpay/PhonePe posting through their "About us" text and
zeroed the entire matches table (CLAUDE.md, 2026-07-18). Word-boundary matching
fixed the `Java`-inside-`JavaScript` class of false positive, but a *real
standalone* word sitting in boilerplate still excludes the job. If the feed comes
back empty, suspect `excludeWords` first.

Symbol keywords (`C++`, `C#`, `.NET`) work since 2026-08-15 — worth one test
profile of their own.

---

## Via API instead of the UI

```bash
TOKEN=$(curl -s -X POST localhost:8080/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"email":"manual-test@jobx.dev","password":"testpass123"}' | jq -r .token)

curl -X PUT localhost:8080/profile/filter \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"keywords":["engineer","backend","data"],"excludeWords":["sales"],"expMin":2,"expMax":6}'

add() { curl -s -X POST localhost:8080/watchlist \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d "{\"companyName\":\"$1\",\"atsPlatform\":\"$2\",\"boardToken\":\"$3\"}"; echo; }

add Groww     GREENHOUSE groww
add FamPay    LEVER      fampay
add Atlan     ASHBY      atlan
add Epignosis WORKABLE   epignosis
```

Then `POST /watchlist/{id}/fetch` per row, and `GET /matches`.

### Or seed straight into Postgres

`src/main/resources/db/seed/test-watchlist.sql` inserts the older six-company set.
For the spread above, replace `:test_user_id` with your real UUID:

```sql
INSERT INTO watched_companies (id, user_id, company_name, ats_platform, board_token, status, created_at)
VALUES
  (gen_random_uuid(), :test_user_id, 'Groww',     'GREENHOUSE', 'groww',     'ACTIVE', now()),
  (gen_random_uuid(), :test_user_id, 'FamPay',    'LEVER',      'fampay',    'ACTIVE', now()),
  (gen_random_uuid(), :test_user_id, 'Atlan',     'ASHBY',      'atlan',     'ACTIVE', now()),
  (gen_random_uuid(), :test_user_id, 'Epignosis', 'WORKABLE',   'epignosis', 'ACTIVE', now());
```

---

## Deliberately broken inputs (for the error states)

| Goal | What to add | Expected |
|------|-------------|----------|
| **502 + "Refresh issue"** | `GREENHOUSE` / `definitely-not-a-real-board` | Fetch fails, `lastFetchStatus: FAILED`, rail shows "Refresh issue · last tried Nm ago" |
| **502 via wrong case** | `LEVER` / `sprinto` (lowercase) | Lever 404s — same failure path, easy to mistake for a code bug |
| **409 duplicate** | Add `groww` twice | Second add rejected |
| **429 cooldown** | Press "Check now" twice inside 5 min | Cooldown is `jobx.fetch.manual-cooldown-ms` (default 5 min), tracked via `last_fetched_at` |
| **UNSUPPORTED platform** | `UNSUPPORTED` / anything | Currently accepted and set ACTIVE — a known gap, not a passing test |
| **400 via wrong case (Rippling)** | `RIPPLING` / `Rippling` | Rippling slugs are case-sensitive; the capital-R slug 404s |
| **400 via redirect** | `BAMBOOHR` / `zzqqbogus123`, or `JOBVITE` / `zzqqbogus123` | Unknown boards answer a 302; the fetcher reports "does not exist" |
| **400 hostile token** | `BAMBOOHR` / `evil.com#` | Rejected before any request — host tokens go through `BoardTokens` |

| **400 on a dead JazzHR board** | `JAZZHR` / `jazzhr` | A cancelled account ("Inactive Career Page"); an unknown subdomain redirects instead and is rejected the same way |

Dead tokens confirmed dead, don't retry: Lever `postman`, Ashby `hasura`,
Workable `zerodha`, JazzHR `jazzhr` (inactive).

---

## Re-verifying these tokens later

Boards go dead. This regenerates the counts above (needs Node, no dependencies):

```bash
node --input-type=module -e '
const t=[["GREENHOUSE","groww"],["LEVER","fampay"],["ASHBY","atlan"],["WORKABLE","epignosis"]];
const u=(p,x)=>({GREENHOUSE:`https://boards-api.greenhouse.io/v1/boards/${x}/jobs`,
 LEVER:`https://api.lever.co/v0/postings/${x}?mode=json`,
 ASHBY:`https://api.ashbyhq.com/posting-api/job-board/${x}`,
 WORKABLE:`https://apply.workable.com/api/v1/widget/accounts/${x}`}[p]);
for (const [p,x] of t) { const r = await fetch(u(p,x)); const j = await r.json();
 console.log(p, x, r.status, p === "LEVER" ? j.length : j.jobs.length); }
'
```
