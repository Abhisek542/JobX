# cron-job.org keep-alive — setup plan

Status (2026-12-06): **Phase A done.** Render service created:
`jobx-api` (`srv-dcald7lg1s2s73bhhdlg`), Singapore, Free, Docker, auto-deploy off,
URL **`https://jobx-api-m0rn.onrender.com`**. Still to do in Render: health check
path and the three Supabase DB vars (Supabase not set up yet). C1–C4 done on
branch `task/api-url-swap` (not merged); repository variable `API_URL` set.
Parent plan: `production-deployment.md` (decision D7, runbook section
"cron-job.org", first-deploy checklist steps 11–12). PR #57 made the GitHub
`keepalive.yml` an hourly backup; this document covers the pinger that
replaces it as the thing that keeps the backend awake.

---

## 1. Why we need it

- Render Free puts a web service to sleep after **15 minutes without inbound
  HTTP requests**. The fetch scheduler runs inside that process, so while it
  sleeps no board is fetched and feeds go stale. Outbound traffic (our fetches
  to job boards) does not count as activity.
- So something outside Render must call the backend at least once in every
  15-minute window, all day, every day.
- GitHub's scheduled workflows can't do it: the `*/10` cron ran only 38 times
  in 15 days, 4–26 h apart. GitHub treats `schedule` as best effort.
- cron-job.org is a free service built for exactly this: it calls a URL on a
  fixed schedule, keeps a history of every call, and emails you when calls
  fail.

### What each piece does after this

| Piece | Interval | Keeps Render awake? | Alerts you? |
|---|---|---|---|
| cron-job.org | every 5 min | **Yes** (main job) | Yes, email on failure and on recovery |
| `keepalive.yml` (GitHub) | hourly, best effort | No | Yes, GitHub's failed-workflow email (backup) |
| Render's own health check | Render decides | No (internal) | No; it restarts the service on a sustained DOWN |

---

## 2. What the pinger calls

`GET <API_URL>/actuator/health`, where `<API_URL>` is the Render service's
real address (see §5, it is **not** going to be `jobx-api.onrender.com`).

Why this endpoint, checked against the code on `main`:

- **No login needed.** `SecurityConfig` permits `GET /actuator/health` for
  everyone. It must be **GET**: other methods (HEAD, POST) aren't permitted
  and would fail with 401/403.
- **Not rate-limited.** `RateLimitFilter` only budgets `/auth/` and the
  outbound-fetch endpoints; `/actuator/health` skips it. One call every
  5 minutes is far below any limit anyway.
- **Tells the truth about the scheduler.** It includes
  `FetchSchedulerHealthIndicator` (decision D14): when no fetch cycle has
  completed for 75 min it answers **503 DOWN**. cron-job.org counts a non-2xx
  answer as a failure, so a stalled scheduler emails you, not only a dead
  server.
- **Leaks nothing.** The `prod` profile sets `show-details: never`, so the
  body is just `{"status":"UP"}` (or `DOWN`).
- **Also keeps Supabase active.** Spring's database health check runs a query
  on every call, and Supabase Free pauses after 7 days of inactivity. The
  scheduler already prevents that; this is a second guarantee.

---

## 3. Setup steps

### Phase A: now, before the first deploy

1. Create a free account at cron-job.org with the email you want alerts sent
   to. Use a password manager; this account can turn your keep-alive off.
2. Account settings → notifications: confirm email notifications are enabled
   for the account.
3. Create the job (fields as cron-job.org names them, roughly):

   | Field | Value | Why |
   |---|---|---|
   | Title | `Jobx prod keep-alive` | |
   | URL | `https://example.com/` placeholder for now | The real URL exists only after Render creates the service (§5) |
   | Enabled | **Off** | Nothing to ping yet; an enabled job would fail every 5 min |
   | Schedule | Every **5 minutes** | Three tries per 15-min sleep window: one late or failed call doesn't let it sleep |
   | Time zone | Any | Irrelevant for a 5-minute interval |
   | Request method | **GET** | See §2 |
   | Request timeout | The **maximum** the free plan allows (30 s at the time of writing) | A cold start takes 30–60 s; give it the longest chance |
   | Treat 3xx redirects as success | Off | Health never redirects; a redirect would mean a wrong URL |
   | Custom headers / auth | None | The endpoint is public |
   | Save responses in history | On | Lets you see `UP`/`DOWN` and status codes when debugging |

4. Notifications for the job:

   | Setting | Value | Why |
   |---|---|---|
   | Notify on failure | On, after **2 consecutive failures** | One failed call right after a deploy or restart is expected; two in a row (10 min) is a real problem |
   | Notify on success after failure | On | Tells you it recovered without you checking |
   | Notify when the job gets disabled | On | cron-job.org **disables a job automatically after too many failures in a row**. That silently stops the keep-alive, so you must hear about it |

Check each limit in the UI as you go: free-plan limits (timeout, history
size, auto-disable threshold) can change, and this plan was written without
logging in.

### Phase B: during the first deploy

Order matters, so the pinger never runs against a URL that isn't ours:

1. Create the Render service (runbook, "Render"). Note the address Render
   gives it, e.g. `https://jobx-api-xxxx.onrender.com`.
2. Make the codebase changes in §4 (one small PR), merge it, deploy it.
3. Confirm by hand: `curl https://<real-api>/actuator/health` →
   `{"status":"UP"}`.
4. In cron-job.org: set the job URL to `https://<real-api>/actuator/health`,
   use **Test run** (or "Run now"), check the result is HTTP 200 with
   `{"status":"UP"}`.
5. **Enable** the job.
6. Re-enable the GitHub **Keep-alive** workflow and run it once by hand
   (checklist step 11).

### Phase C: verify it works (first day)

1. After 30 min: cron-job.org history shows ~6 calls, all 200.
2. Leave the app alone (no browser visits) for 30+ min, then open it: the
   first request should answer immediately, not after a 30–60 s cold start
   (checklist step 12).
3. Render dashboard → Events: no "service suspended / spun down" entries.
4. Render logs: fetch cycles keep starting every ~30 min while nobody uses
   the app.
5. Optional failure drill: point the job at `https://<real-api>/does-not-exist`
   for 10 minutes, confirm the failure email arrives, point it back, confirm
   the recovery email. Do not leave it pointing at a bad URL long enough to
   be auto-disabled.

---

## 4. Required codebase changes (done 2026-12-06, branch `task/api-url-swap`)

None of these are needed for the pinger itself; cron-job.org is configured
entirely in its own UI. They are needed because the backend URL the whole
setup points at is going to change.

### C1. Replace the backend URL everywhere (required, blocks the first deploy)

`jobx-api.onrender.com` is taken: it answers 503 with
`x-render-routing: suspend-by-user`, i.e. someone else's suspended Render
service. Once Render gives our service its real address, update it in one PR:

| File | What | Why |
|---|---|---|
| `jobx-frontend/src/environments/environment.prod.ts` | `apiBase` | The browser app calls this |
| `.github/workflows/deploy.yml` | `API_URL` (top-level `env`) | Post-deploy smoke tests |
| `.github/workflows/keepalive.yml` | URL in the `curl` | Hourly backup check |
| `production-deployment.md` | Architecture diagram, runbook, checklist examples | Docs match reality |
| cron-job.org job (not code) | Job URL | Phase B step 4 |
| Render env `JOBX_CORS_ORIGINS` (not code) | Only if the **frontend** URL changes too | CORS allows the frontend origin, not the API's |

This PR's commit is the one to deploy first, because the deploy workflow only
ships a commit whose CI passed.

### C2. Optional: one place for the URL in GitHub workflows

Today the URL is typed twice in workflows (`deploy.yml`, `keepalive.yml`).
A repository **variable** (Settings → Secrets and variables → Actions →
Variables, e.g. `API_URL`) read as `${{ vars.API_URL }}` in both files would
make the next URL change a settings edit instead of a PR. Still separate:
`environment.prod.ts` (compiled into the frontend) and the cron-job.org job.
Worth doing in the same PR as C1, since both files are touched anyway.

### C3. Stale comment (small, same PR)

`jobx-backend/.../scheduler/FetchSchedulerHealthIndicator.java` class comment
says a stalled scheduler "makes the keep-alive pinger fail (GitHub emails)".
It should say the cron-job.org pinger emails, with GitHub's hourly check as
backup. Comment only, no behavior change.

### C4. Docs

- `production-deployment.md` runbook section "cron-job.org" should point to
  this file for the details, so the two don't drift.
- After setup, record in `production-deployment.md` which account owns the
  job (not the password) and the date it was enabled.

### Not changing (checked, no change needed)

- `SecurityConfig`: `GET /actuator/health` is already public.
- `RateLimitFilter`: doesn't apply to `/actuator/health`.
- `application-prod.yml`: health already exposed with details hidden.
- `FetchSchedulerHealthIndicator` thresholds: 75 min still fits a 5-minute
  pinger. (The open 0.1-CPU question may change this; that's a separate
  item.)
- No cron-job.org API integration. Its REST API could manage the job from
  the repo, but that adds an API key secret for a job that's set up once.

---

## 5. Risks and how they show up

| Risk | What you'd see | What to do |
|---|---|---|
| cron-job.org outage or account problem | Render shows the service spun down; first visit is slow; GitHub hourly check may fail during a cold start | Check cron-job.org status; if prolonged, a second free pinger (e.g. UptimeRobot) can be added as a fallback |
| Job auto-disabled after repeated failures | "Job disabled" email (if Phase A step 4 is on); backend then sleeps | Fix the cause, re-enable the job |
| Cold start longer than the 30 s timeout | One failed call after each deploy/restart | Expected; notifications only fire after 2 in a row |
| Scheduler stalls (health DOWN) | Failure emails from cron-job.org and GitHub; Render restarts the service | Check Render logs for the last fetch cycle |
| Backend URL changes again (custom domain, new service) | Pinger and smoke tests hit the old URL | Repeat C1 (and C2 makes it smaller) |
| Repo inactive 60 days | GitHub disables the hourly backup only; pinger unaffected | Any commit re-enables it |
| Render Free hour budget | 750 h/month ≥ 744 h for one always-on service | Don't add a second Render Free service |

---

## 6. Done when

- [x] Phase A: account created, job created **disabled**, notifications set (failure after 2, recovery, auto-disable).
- [ ] C1 (+ C2, C3, C4) merged with the real backend URL. (Written on `task/api-url-swap`; `vars.API_URL` set.)
- [ ] Phase B: job points at the real `/actuator/health`, test run is 200 `UP`, job enabled, GitHub Keep-alive re-enabled.
- [ ] Phase C: a day of green history, no spin-downs, fetch cycles every ~30 min.
