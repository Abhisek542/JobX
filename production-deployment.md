# Production deployment — plan

Status: **code done (PRs 1–5 merged by 2026-12-06); Render service created 2026-12-06 (`jobx-api-m0rn.onrender.com`), not yet deployed successfully.**
Agreed 2026-11-21 in a grilling session.
Scope: take Jobx from local-only to a public beta on Vercel + Render + Supabase,
with profile-based configuration that refuses to start when misconfigured.

Each section under "Implementation" is one PR; they were ordered so every
merge leaves `main` deployable.

---

## 1. Decisions

| # | Decision | Why |
|---|----------|-----|
| D1 | **Frontend on Vercel** (`job-x-ten.vercel.app`) | Angular builds to static files; Vercel's CDN is free and fast. |
| D2 | **Backend on Render Free** (`jobx-api-m0rn.onrender.com`; the planned `jobx-api.onrender.com` belongs to someone else), Docker image from `mcr.microsoft.com/playwright/java` | Vercel can't host it: long-running schedulers, Flyway at boot, Chromium, Java. |
| D3 | **Chromium rendering off in prod** (`JOBX_CRAWLER_RENDER=false`) | Free = 512 MB total; JVM + one Chromium lane (100–200 MB) would OOM. No featured company (V12/V14) is `CUSTOM`/`RENDER`, so nothing is lost. Flip back on a bigger tier. |
| D4 | **Database on Supabase Free**, via the **session pooler** (IPv4, port 5432), **Hikari pool = 5** | Supabase's direct connection is IPv6-only; Render has no outbound IPv6. Transaction pooler breaks prepared statements and Flyway locking. |
| D5 | **Render and Supabase both in Singapore** | Every query is a round trip; same region ≈ 1–2 ms vs 60–250 ms cross-region. Neither host has India; Singapore is the closest common region to users. |
| D6 | **Empty prod database** | Flyway (V1–V17 as of 2026-12-06) builds the schema and seeds the featured catalog. No local test users or stale jobs carried over. |
| D7 | **Keep-alive pinger on cron-job.org** every 5 min; `keepalive.yml` demoted to an **hourly backup health alert** (changed 2026-12-06) | Render Free sleeps after 15 min without inbound traffic, which would stop the scheduler. GitHub's `schedule` can't prevent that: the original `*/10` cron ran only 38 times in 15 days, 4–26 h apart. 750 free hours ≥ 744 h/month for one service. Scheduler traffic also stops Supabase Free's 7-day pause. |
| D8 | **Exactly two profiles: `dev`, `prod`** | No staging on free tiers (second Render service would blow the hour budget). Anything else refuses to start. |
| D9 | **Prod startup validation: 10 rules** (§3), checked before Flyway/Hikari touch the DB | A bad env var fails a deploy in ~1 s with one message listing all problems; Render keeps the old version serving. |
| D10 | **`/admin/**` requires `ADMIN`**; one endpoint `POST /admin/fetch`. `/dev/**` also requires `ADMIN` (still dev-only). First admin is promoted by **SQL only**. | Nothing in the app can grant admin — no bootstrap secret, no setting. |
| D11 | **Default subdomains; Vercel previews blocked by CORS** | Previews have per-push URLs and rule 5 forbids wildcards. Previews still build (catches build breaks). |
| D12 | **Manual deploys** via a `workflow_dispatch` "Deploy to prod" workflow, gated by CI and a **required reviewer** on the `production` GitHub environment | Merging to `main` ≠ shipping. Backend deploys first and must be `live` before the frontend goes out. Picking an older SHA is the rollback. |
| D13 | **Proxy-aware client IP in prod** (`server.forward-headers-strategy: native`) | Behind Render's load balancer every request has the same `getRemoteAddr()`, so `RateLimitFilter` would make one global bucket — 10 logins/min for the whole site, and a trivial lockout for everyone. |
| D14 | **Scheduler staleness in `/actuator/health`** | A stalled scheduler with a live HTTP server is the silent failure mode. DOWN → the pinger fails and emails you (the hourly GitHub check emails too, as backup); Render restarts on sustained DOWN. |
| D15 | **Supabase Data API disabled** (dashboard toggle, setup runbook) | Supabase exposes every `public` table over REST with the public anon key; with RLS off, `users` (emails + bcrypt hashes) would be readable by anyone. Jobx never uses that API. |
| D16 | **Open registration** | Fetch cost scales with the featured list, not users (fetches are per company). Existing limits: 10 auth attempts/min/IP, 50 watches/account, curated catalog. |

### Accepted risks (deferred to the next phase)

- **No backups.** Supabase Free has none you can restore. Lost-forever data: `users`, `watched_companies`, `filter_profiles`, match statuses. Jobs/catalog are rebuildable. Fix: Supabase Pro, when real users arrive.
- **No RLS defense in depth.** Next phase: a new migration (V18 or later; V16–V17 are taken) enabling RLS (no policies) on every table, plus an 11th prod startup rule refusing to boot if any `public` table has RLS off. Until then D15 (Data API off) is the only lock on Supabase's REST door.
- **No staging environment.**
- **Cold starts** (~30–60 s) on every deploy/restart.
- **Keep-alive depends on a third party** (cron-job.org). If it stops, the backend sleeps; the hourly GitHub check is not frequent enough to prevent that, but its failure email can still tell you.
- **Repo is public** (since 2026-12-06). History was scanned for secrets that day: none. App secrets live only in Render, deploy secrets only in the `production` environment.
- **GitHub disables scheduled workflows after 60 days with no repo activity** — the hourly backup alert would stop silently. Any commit re-enables it.

---

## 2. Target architecture

```
Browser ──HTTPS──▶ Vercel CDN  (job-x-ten.vercel.app, static Angular build)
   │
   └──HTTPS (CORS: only https://job-x-ten.vercel.app)──▶ Render, Singapore
                                                    (jobx-api-m0rn.onrender.com)
                                                    Spring Boot, profile=prod
                                                    schedulers, no Chromium
                                                        │ JDBC, sslmode=require
                                                        ▼
                                          Supabase session pooler, Singapore
                                          aws-1-ap-southeast-1.pooler.supabase.com:5432
                                          Data API: OFF

GitHub Actions: ci.yml (PR + main) · keepalive.yml (hourly backup alert) · deploy.yml (manual, approved)
cron-job.org: GET /actuator/health every 5 min (keeps Render awake, emails on failure)
```

---

## 3. Prod startup validation rules

Run by an `EnvironmentPostProcessor` (registered in `META-INF/spring.factories`),
so they fire **before** the DataSource, Flyway or any bean exists. All rules are
evaluated, then one `IllegalStateException` lists every failure. Logging isn't
initialised yet at that point, so the message goes in the exception (Spring
prints it as the startup failure).

| # | Rule | Property / env |
|---|------|----------------|
| R1 | Exactly one active profile, and it is `dev` or `prod` (runs in every environment, not only prod) | `SPRING_PROFILES_ACTIVE` |
| R2 | DB URL starts `jdbc:postgresql://`, host isn't `localhost`/`127.0.0.1`, and contains `sslmode=require` | `JOBX_DB_URL` |
| R3 | DB username and password non-blank; password ≠ `jobx` | `JOBX_DB_USERNAME`, `JOBX_DB_PASSWORD` |
| R4 | JWT secret ≥ 32 bytes, ≠ `JwtService.DEV_ONLY_SECRET`, not a placeholder (`changeme`, `secret`, `your-secret`…, case-insensitive substring) | `JOBX_JWT_SECRET` |
| R5 | CORS list non-empty; every entry `https://`; no `*`; no `localhost`/`127.0.0.1` | `JOBX_CORS_ORIGINS` |
| R6 | `jobx.crawler.render.enabled=false` (a future bigger tier lifts this with an explicit override property, e.g. `jobx.guard.allow-render=true`) | `JOBX_CRAWLER_RENDER` |
| R7 | `jobx.catalog.curated=true` during the beta | `JOBX_CATALOG_CURATED` |
| R8 | `spring.datasource.hikari.maximum-pool-size ≤ 5` | — |
| R9 | `logging.level.com.jobx` is `INFO`, `WARN`, `ERROR` or `OFF` | — |
| R10 | `management.endpoints.web.exposure.include` is exactly `health`; `management.endpoint.health.show-details` is `never` | — |
| R11 | Google OAuth client id set and ends with `.apps.googleusercontent.com` (Google-only sign-in, `new-features-plan.md` §1) | `JOBX_GOOGLE_CLIENT_ID` |

In **dev**: only R1 plus `@Validated` shape checks on `@ConfigurationProperties`
(positive timeouts, non-empty lists, etc.). Local fallbacks in
`application-dev.yml` stay as they are.

The existing `JwtService` check (blank/dev secret outside `dev`) stays as a
second net.

---

## 4. Implementation (PR by PR)

### PR 1 — `prod` profile + startup validation

Backend only. After merge nothing deploys (deploys are manual), and local dev is unchanged.

1. **`application-prod.yml`** (new):
   - `server.port: ${PORT:8080}` (Render injects `PORT`)
   - `server.forward-headers-strategy: native` (D13)
   - `spring.datasource.hikari.maximum-pool-size: 5`
   - `jobx.crawler.render.enabled: false`
   - `logging.level.com.jobx: INFO`
   - `management.endpoints.web.exposure.include: health`, `management.endpoint.health.show-details: never`
2. **`pom.xml`**: add `spring-boot-starter-actuator`.
3. **`application.yml`**: actuator off by default for non-prod beyond health (keep dev usable).
4. **`SecurityConfig`**: permit `GET /actuator/health` anonymously.
5. **`ProdConfigValidator`** (`EnvironmentPostProcessor`) implementing R1–R10; register in `META-INF/spring.factories`.
6. **`@Validated` on existing config-binding classes** for shape checks (where `@Value` is used today, convert the hot spots — JWT, CORS, catalog — to `@ConfigurationProperties` only if it stays small; otherwise leave to the post-processor).
7. **`FetchSchedulerHealthIndicator`**: `DOWN` if the last *completed* fetch cycle is older than `2.5 × jobx.fetch.interval-ms` (≈75 min); `UP` during a startup grace period of the same length. Needs `FetchScheduler` to record an in-memory `lastCompletedAt` (`AtomicReference<Instant>`), set in a `finally` only when the cycle finished.
8. **Tests** (there are no `@SpringBootTest`s today; keep it that way): unit tests for each rule against a `MockEnvironment` — one passing prod env, one failing case per rule, and "all failures reported together". Unit test for the health indicator with a fixed `Clock`.

Verify: `./mvnw verify`; run locally with `SPRING_PROFILES_ACTIVE=prod` and a deliberately bad env → one clear failure listing every broken rule; no profile → refuses; `dev,prod` → refuses.

### PR 2 — admin slice

1. **`SecurityConfig`**: `.requestMatchers("/admin/**", "/dev/**").hasRole("ADMIN")` before `anyRequest().authenticated()`. 403 body in the `ApiError` shape (add an `accessDeniedHandler` next to the existing entry point).
2. **`AdminController`** (`/admin`, no profile restriction): `POST /admin/fetch` → `fetchScheduler.fetchAllCompanies()`. Run it async (or reject with 409 if a cycle is already running) so the request doesn't hold the caller for a full cycle and two cycles can't overlap.
3. `DevController` unchanged apart from now needing `ADMIN`.
4. Update the V2 migration comment's claim ("Role isn't enforced by any endpoint yet") in docs/CLAUDE.md — **not** the migration file itself (Flyway checksums).
5. Tests: `USER` → 403 on `/admin/fetch`; `ADMIN` → 202; anonymous → 401.

### PR 3 — Docker image

Built 2026-11-21. Differs from the original plan in the JVM flags and the build tool (below).

1. **`jobx-backend/Dockerfile`**, multi-stage:
   - build: `maven:3.9-eclipse-temurin-17`, `mvn -B -DskipTests package` (not `./mvnw`: it is checked in with CRLF line endings and won't run on Linux)
   - run: `mcr.microsoft.com/playwright/java:v1.63.0-noble` (match the `playwright` version in `pom.xml`; bump both together). Its JVM is Java 25; the jar targets 17 and runs fine on it.
   - `ENV SPRING_PROFILES_ACTIVE=prod`, `MALLOC_ARENA_MAX=2`
   - `JAVA_TOOL_OPTIONS="-Xmx224m -Xss512k -XX:MaxMetaspaceSize=128m -XX:ReservedCodeCacheSize=48m -XX:MaxDirectMemorySize=64m -XX:TieredStopAtLevel=1 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError"`.
     The originally planned `-Xmx300m` (and `-Xmx256m` with the full JIT) was **OOM-killed** under `docker run --memory=512m --cpus=1` during a first fetch cycle over the 28 featured boards: about 210 MB of native memory is fixed (metaspace ~80, C2 compiler ~29, code cache ~28 MB…), and the heap grows to its cap. The Dockerfile comment has the measurements; re-measure the same way before changing the flags.
   - non-root user (`pwuser`); `EXPOSE 8080`; `ENTRYPOINT ["java","-jar","/app/app.jar"]`
2. **`.dockerignore`** (`target/`, `.idea/`, `*.iml`, docs, mockups).
3. Verify locally: `docker build`, then `docker run` with prod env vars against a local Postgres using `sslmode=disable` → R2 must reject it (proves the guard); then with a throwaway Supabase connection string → boots, `/actuator/health` = UP, and memory stays under the 512 MB cap (`--memory=512m`) through one fetch cycle. A first cycle on an empty database takes ~47 min, mostly NTT DATA's per-request politeness pause.

### PR 4 — frontend config

1. **`src/environments/environment.ts`** (`apiBase: 'http://localhost:8080'`) and **`environment.prod.ts`** (`apiBase: 'https://jobx-api-m0rn.onrender.com'` since 2026-12-06).
2. **`angular.json`** production config: `fileReplacements` swapping the two.
3. **`core/api/api-base.ts`**: factory returns `environment.apiBase`.
4. **`core/interceptors/error-mapping.ts`**: the "can't reach … localhost:8080" message names the configured API base instead; update `error-mapping.spec.ts`.
5. **`jobx-frontend/vercel.json`**: SPA fallback — `{"rewrites":[{"source":"/(.*)","destination":"/index.html"}]}` (static files are served before rewrites apply).
6. Verify: `ng test`; `ng build --configuration production` and grep the bundle for `jobx-api-m0rn.onrender.com` and absence of `localhost:8080`.

### PR 5 — GitHub Actions

1. **`.github/workflows/ci.yml`** — on `pull_request` and `push` to `main`:
   - `backend`: `actions/setup-java@v4` (temurin 17, maven cache), `cd jobx-backend && ./mvnw -B verify`. Tests need no DB.
   - `frontend`: `actions/setup-node@v4` (node version from `packageManager`/LTS, npm cache), `npm ci`, `npx ng test --watch=false`, `npx ng build --configuration production`.
   - Docker build check (`docker build jobx-backend`, no push) so a broken Dockerfile fails CI, not a deploy.
2. **`.github/workflows/keepalive.yml`** — `schedule: '17 * * * *'` (hourly; originally `*/10`, see D7) + `workflow_dispatch`:
   `curl --fail --silent --show-error --retry 3 --retry-delay 20 --max-time 90 "$API_URL/actuator/health"`, with `API_URL` from the repository variable `vars.API_URL` (since 2026-12-06).
   Failure → GitHub's default failed-workflow email (D14). Backup alert only; it does not keep Render awake.
3. **`.github/workflows/deploy.yml`** — `workflow_dispatch` with input `sha` (default: `main` HEAD); `environment: production` (required reviewer); `concurrency: { group: prod-deploy, cancel-in-progress: false }`:
   1. **Gate**: resolve SHA; GitHub API → the `ci.yml` run for that SHA must be `success`, else stop.
   2. **Backend**: `POST https://api.render.com/v1/services/$RENDER_SERVICE_ID/deploys` with `{"commitId":"<sha>"}`; poll `GET …/deploys/{id}` until `live` (continue) or `build_failed`/`update_failed`/`canceled` (stop; Render keeps the old version). Timeout 15 min.
   3. **Frontend**: checkout SHA; `vercel pull --yes --environment=production`, `vercel build --prod`, `vercel deploy --prebuilt --prod` (working dir `jobx-frontend`).
   4. **Smoke**: health = `UP`; `https://job-x-ten.vercel.app/` → 200; `curl -X OPTIONS` preflight to the API with `Origin: https://job-x-ten.vercel.app` and `Access-Control-Request-Method: GET` → `Access-Control-Allow-Origin` echoes it.
   - Secrets (in the `production` environment): `RENDER_API_KEY`, `RENDER_SERVICE_ID`, `VERCEL_TOKEN`, `VERCEL_ORG_ID`, `VERCEL_PROJECT_ID`. App secrets (DB, JWT) live **only** in Render.
4. **Branch protection on `main`**: require `ci.yml` checks to pass before merging.

**As built (2026-11-21, branch `task/prod_impl_pr5`).** Differences from the steps above:
- CI runs the backend with `sh ./mvnw -B verify`, because `mvnw` is committed without the executable bit. Node is 22.
- The Docker job needs PR 3's `jobx-backend/Dockerfile`, so **merge PR 3 before PR 5**. Otherwise CI on `main` goes red.
- Keepalive adds `--retry-all-errors`, so a 503 from a cold start or a DOWN scheduler is retried before the run fails.
- Deploy is two jobs. `gate` has no environment, so a SHA without green CI fails before anyone is asked to approve. `deploy` (environment `production`) does backend, frontend and smoke in one job, so there is one approval per run.
- The Vercel CLI (pinned `vercel@65.9.0`) runs from the **repo root**, not `jobx-frontend`, because the project's Root Directory setting is applied relative to where the CLI runs.
- `WEB_URL` is set once at the top of `deploy.yml`; change it together with `JOBX_CORS_ORIGINS`. `API_URL` comes from the repository variable `vars.API_URL` (shared with `keepalive.yml`, since 2026-12-06); change it together with `environment.prod.ts` and the cron-job.org job. Both workflows fail early with a clear error if the variable is unset.
- The CORS smoke preflights `OPTIONS /matches`. Step 4 (branch protection) is a GitHub setting. Require the checks **Backend tests**, **Frontend tests + prod build** and **Backend Docker image builds**.

---

## 5. Setup runbook (one time, after PRs 1–5 are merged)

### Supabase
1. New project, region **Southeast Asia (Singapore)**, strong DB password (password manager).
2. **Settings → API → Data API → disable.** (D15 — do not skip.)
3. Connect → **Session pooler** → copy host and user (`postgres.<project-ref>`).
   `JOBX_DB_URL=jdbc:postgresql://aws-1-ap-southeast-1.pooler.supabase.com:5432/postgres?sslmode=require`

### Render
1. New **Web Service** from the GitHub repo, region **Singapore**, plan **Free**, runtime **Docker**, root dir `jobx-backend`.
2. **Auto-Deploy: off.** Health check path: `/actuator/health`.
3. Environment:
   | Var | Value |
   |-----|-------|
   | `SPRING_PROFILES_ACTIVE` | `prod` (also set in the Dockerfile; explicit here too) |
   | `JOBX_DB_URL` | from Supabase step 3 |
   | `JOBX_DB_USERNAME` | `postgres.<project-ref>` |
   | `JOBX_DB_PASSWORD` | Supabase DB password |
   | `JOBX_JWT_SECRET` | `openssl rand -base64 48` |
   | `JOBX_CORS_ORIGINS` | `https://job-x-ten.vercel.app` |
   | `JOBX_CRAWLER_RENDER` | `false` |
   | `JOBX_CATALOG_CURATED` | `true` |
   | `JOBX_GOOGLE_CLIENT_ID` | the OAuth 2.0 **Web** client id (`….apps.googleusercontent.com`) from Google Cloud Console → APIs & Services → Credentials. Authorized JavaScript origins: `https://job-x-ten.vercel.app` and `http://localhost:4200`; no redirect URIs. Public, not a secret; the same value goes in `jobx-frontend/src/environments/environment*.ts` (`googleClientId`). Before publishing the consent screen (Google Auth Platform → Audience → Publish app; in Testing only listed test users can sign in), fill Branding: home page `https://job-x-ten.vercel.app`, privacy policy `…/privacy`, terms of service `…/terms`, authorised domain `job-x-ten.vercel.app`. Leave the logo empty: uploading one requires Google's brand verification. |
4. Create an API key (Account settings) → GitHub secret `RENDER_API_KEY`; service id (`srv-…`) → `RENDER_SERVICE_ID`.

### Vercel
1. Import the repo; root directory `jobx-frontend`; framework Angular; output `dist/jobx-frontend/browser` (confirm against the actual build output).
2. Git deploys of `main` are switched off in `jobx-frontend/vercel.json` (`git.deploymentEnabled.main: false`); previews on other branches stay on. Production ships only through `deploy.yml`.
3. Domain is `job-x-ten.vercel.app` (`jobx` was taken; assigned 2026-12-06). If it ever changes, update `JOBX_CORS_ORIGINS` on Render, `WEB_URL` in `deploy.yml` and the Google OAuth client's authorized JavaScript origins together.
4. Token → `VERCEL_TOKEN`; `.vercel/project.json` (from `vercel link`) → `VERCEL_ORG_ID`, `VERCEL_PROJECT_ID`.

### GitHub
1. Environment `production`: add yourself as **required reviewer**; add the five secrets.
2. Branch protection on `main` (PR 5, step 4).
3. Repository **variable** (Settings → Secrets and variables → Actions → Variables) `API_URL` = `https://jobx-api-m0rn.onrender.com` (no trailing slash). Read by `deploy.yml` and `keepalive.yml`.
4. Leave the **Keep-alive** workflow disabled until the first deploy is live (it was disabled on 2026-12-06 because it pinged a URL that isn't ours yet). Re-enable it in checklist step 11.

### cron-job.org (keep-alive, D7)
Full setup, settings and verification: **`cron-plan.md`** (the steps below are the short version; if they disagree, that file wins).
Do this after the first deploy is live, so it doesn't fail while there is nothing to ping.
1. Free account; new cronjob: URL `<API_URL>/actuator/health`, every **5 minutes**, method GET.
2. Request timeout: the maximum the free plan allows (a cold start takes 30–60 s; an occasional timeout right after a deploy is expected).
3. Notifications: email on failure, and on recovery.
4. Its address is a third place to update if the backend URL changes (with the `API_URL` repository variable and `environment.prod.ts`).
5. Record here once set up: job owner account: _(fill in, no password)_; enabled on: _(date)_.

---

## 6. First deploy checklist

1. Actions → **Deploy to prod** → run on `main` → approve.
2. Render logs: Flyway applies V1–V17 (or whatever is latest on the deployed SHA); no validator failure; scheduler starts.
   - **V19 (Google-only accounts) deletes every user**, the admin included, with their watches, profiles and matches. Tell testers first. Right after a deploy that applies V19, do steps 4 and 5 again.
3. `curl https://jobx-api-m0rn.onrender.com/actuator/health` → `{"status":"UP"}` (and nothing else).
4. Open `https://job-x-ten.vercel.app` and **sign in with Google** (that creates your account).
5. **Promote yourself** in Supabase SQL editor:
   `UPDATE users SET role = 'ADMIN' WHERE email = '<your email>';` — takes effect on the next request (the role is re-read from the DB), no re-login needed.
6. `POST /admin/fetch` with your token → jobs appear without waiting 30 min.
7. **Verify client IP (D13)**: make a request and compare the IP Spring sees (temporary log line or the rate-limit WARN) with your real public IP. If it's a Render/Cloudflare edge IP instead, extend `server.tomcat.remoteip.internal-proxies` with Render's documented ranges and redeploy.
8. Check `https://<project-ref>.supabase.co/rest/v1/users` with the anon key → must **not** return data (D15).
9. Confirm a Vercel preview URL gets a CORS error against the prod API (D11).
10. Watch memory in Render metrics over a few fetch cycles; expect well under 512 MB.
11. Set up cron-job.org (runbook above) and confirm its first runs are green. Re-enable the **Keep-alive** workflow, run it once by hand and confirm it's green.
12. After 30 min of no browser traffic, confirm the backend didn't sleep (the next request answers without a 30–60 s cold start).

## 7. Next phase (not in this plan)

- RLS on all tables (new migration) + startup rule R12.
- Supabase Pro for backups (or nightly encrypted `pg_dump`).
- Bigger Render tier → re-enable Chromium (lift R6), raise heap.
- Custom domain (`environment.prod.ts`, `JOBX_CORS_ORIGINS`, deploy smoke URLs).
- Staging environment.
