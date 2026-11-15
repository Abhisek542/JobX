# JobX Security Audit

Date: 2026-11-14

## Scope

Static review of the Spring Boot backend and Angular frontend, plus:

- `npm audit --omit=dev`
- Angular production build
- Review of authentication, authorization, SSRF protection, input validation, outbound requests, dependency configuration, and frontend token handling

No files were modified during the audit other than this report.

## Findings

### 1. High — dev mode can be enabled accidentally in production

The default Spring profile is `dev`. In that profile, `/dev/**` is permitted anonymously and `POST /dev/fetch` can trigger a complete fetch cycle. The committed fallback JWT secret is also accepted in dev mode.

Evidence:

- [application.yml:5](../jobx-backend/src/main/resources/application.yml#L5)
- [SecurityConfig.java:77](../jobx-backend/src/main/java/com/jobx/config/SecurityConfig.java#L77)
- [DevController.java:22](../jobx-backend/src/main/java/com/jobx/controller/DevController.java#L22)
- [JwtService.java:28](../jobx-backend/src/main/java/com/jobx/security/JwtService.java#L28)

Impact: if the application is deployed without explicitly selecting a non-dev profile, an unauthenticated caller can trigger expensive outbound requests and database work. The known JWT secret also weakens authentication if user identifiers become known.

Recommended action: remove `dev` as the default profile, require an explicit production profile, disable or authenticate dev tooling, and fail startup whenever the fallback JWT secret is used outside local development.

### 2. Medium — hard-coded database credentials

The datasource uses the committed credentials `jobx` / `jobx` without a non-dev startup guard.

Evidence:

- [application.yml:11](../jobx-backend/src/main/resources/application.yml#L11)

Impact: deployments that fail to override datasource settings may expose or reuse predictable database credentials.

Recommended action: externalize the URL, username, and password through environment variables or a secrets manager; rotate the credentials anywhere this configuration has been used outside local development.

### 3. Medium — outbound request abuse is insufficiently rate-limited

Rate limiting covers authentication and `/watchlist/resolve`, but adding, fetching, and moving watchlist entries can also trigger outbound ATS or careers-page requests without per-user quotas.

Evidence:

- [RateLimitFilter.java:70](../jobx-backend/src/main/java/com/jobx/security/RateLimitFilter.java#L70)
- [WatchlistController.java:177](../jobx-backend/src/main/java/com/jobx/controller/WatchlistController.java#L177)
- [WatchlistController.java:213](../jobx-backend/src/main/java/com/jobx/controller/WatchlistController.java#L213)
- [WatchlistController.java:299](../jobx-backend/src/main/java/com/jobx/controller/WatchlistController.java#L299)

Impact: an authenticated user can create many watch entries or repeatedly invoke fetch-related flows, consuming server resources and potentially abusing third-party ATS endpoints.

Recommended action: add per-user and global rate limits, active-watch quotas, concurrency limits, and outbound request budgets for all routes that perform external calls.

### 4. Medium — unbounded request inputs

Several request fields have no maximum size:

- Registration and login passwords have no upper bound.
- Filter keyword and exclusion lists have no list or entry limits.
- Company names and board tokens have no maximum size.
- No server request-body size limit is configured.

Evidence:

- [RegisterRequest.java:10](../jobx-backend/src/main/java/com/jobx/dto/RegisterRequest.java#L10)
- [LoginRequest.java:9](../jobx-backend/src/main/java/com/jobx/dto/LoginRequest.java#L9)
- [FilterProfileRequest.java:12](../jobx-backend/src/main/java/com/jobx/dto/FilterProfileRequest.java#L12)
- [WatchedCompanyRequest.java:19](../jobx-backend/src/main/java/com/jobx/dto/WatchedCompanyRequest.java#L19)
- [FilterProfileController.java:72](../jobx-backend/src/main/java/com/jobx/controller/FilterProfileController.java#L72)

Impact: oversized requests can consume memory, CPU, database storage, and matching time. Profile updates are especially expensive because they rescore existing jobs.

Recommended action: configure a maximum HTTP request size and add limits for password length, list size, entry length, company names, and board tokens.

### 5. Medium — DNS-rebinding SSRF residual risk

The application validates that user-supplied URLs resolve to public addresses, but DNS is checked once and resolved again when the connection is made.

Evidence:

- [SafeUrlFetcher.java:53](../jobx-backend/src/main/java/com/jobx/resolve/SafeUrlFetcher.java#L53)
- [SafeUrlFetcher.java:280](../jobx-backend/src/main/java/com/jobx/resolve/SafeUrlFetcher.java#L280)

Impact: an attacker-controlled hostname could theoretically resolve to a public address during validation and a private address during connection, allowing SSRF against internal services.

Recommended action: connect using a pinned, validated IP while preserving the intended Host header, and enforce network-level egress restrictions as defense in depth.

### 6. Dependency advisory — Angular Router

`@angular/router@21.2.20` was flagged by `npm audit --omit=dev` for high-severity SSR denial-of-service advisories. The current application is browser-only and does not include `@angular/ssr`, so the advisories are likely not exploitable in the current deployment. Upgrade regardless to the fixed release.

Evidence:

- [package-lock.json:587](../jobx-frontend/package-lock.json#L587)
- [Angular Router advisory](https://github.com/advisories/GHSA-ff3f-86qr-9cv3)

### 7. Low — account enumeration during registration

Registration returns a distinct `409 email already registered` response, allowing callers to determine whether an email address has an account.

Evidence:

- [AuthController.java:31](../jobx-backend/src/main/java/com/jobx/controller/AuthController.java#L31)

Recommended action: use a generic registration response if account privacy is important, while retaining rate limiting and monitoring.

### 8. Hardening — long-lived JWT in localStorage

The frontend stores the bearer token in `localStorage`, and tokens remain valid for seven days. Any successful frontend XSS would expose the token, and logout cannot revoke it server-side.

Evidence:

- [auth.store.ts:71](../jobx-frontend/src/app/core/services/auth.store.ts#L71)
- [application.yml:165](../jobx-backend/src/main/resources/application.yml#L165)

Recommended action: consider short-lived access tokens with refresh-token rotation using secure, HttpOnly cookies, or implement server-side token revocation for higher-risk deployments.

## Controls that were found working

- Passwords are stored using BCrypt rather than plaintext.
- Login failures use a generic response.
- Authentication endpoints have IP-based rate limiting.
- User-owned watchlist, match, and profile resources perform ownership checks.
- CORS uses an explicit origin allow-list and credentials are disabled.
- SSRF protection checks schemes, DNS results, redirects, timeouts, response sizes, and browser-rendered subrequests.
- Angular templates use normal binding; no unsafe `innerHTML` or sanitizer bypass was found.

## Verification limitations

- The Angular production build passed.
- `npm audit --omit=dev` completed and reported the Angular Router advisory above.
- Backend tests and Maven dependency auditing were not completed because Maven was unavailable and the Maven wrapper failed in the current environment.
- No live penetration test or production infrastructure review was performed.

## Resolution (2026-11-15, branch `task/security_audit_fix`)

| # | Status | What changed |
|---|---|---|
| 1 | Fixed | No default profile. Dev fallbacks moved to `application-dev.yml`; `./mvnw spring-boot:run` opts into `dev` via pom.xml. `/dev/**` needs a Bearer token even in dev. Verified live: the packaged jar with no profile refuses to start. |
| 2 | Fixed | Datasource is `JOBX_DB_URL` / `JOBX_DB_USERNAME` / `JOBX_DB_PASSWORD` with no committed defaults outside `dev`. **Rotate `jobx/jobx` anywhere it was used outside local development.** |
| 3 | Fixed | `OutboundRateLimiter`: per-user (30/min) and global (300/min) budgets on add, Check now and move; 429 + Retry-After. Per-user watch quota (50). |
| 4 | Fixed | `RequestSizeLimitFilter` caps bodies at 64 KB (413). Passwords 8–72 (register) / ≤128 (login); ≤50 keywords and ≤50 excludes of ≤100 chars; exp ≤60; company name ≤200; board tokens ≤2000. |
| 5 | Fixed | `GuardedAddressResolverGroup` is the Netty resolver for `SafeUrlFetcher`, so the address check runs on the lookup the connection uses. Verified with a local server: a guarded client refuses `localhost`. Egress firewalling is still recommended. Residual: the Playwright render path resolves in Chromium and is still guarded per request route only. |
| 6 | Fixed | Angular 21.2.26 (router included), CLI/build 21.2.30. `npm audit --omit=dev`: 0 vulnerabilities. |
| 7 | Fixed in part, rest accepted | Login now runs bcrypt for unknown emails too, so timing no longer reveals accounts. Register still returns 409 for a taken email. **Accepted risk (2026-11-15):** hiding it needs email verification, and email sending will not be set up. The per-IP rate limit on `/auth/*` stays as the mitigation. |
| 8 | Partly | Server-side revocation: `POST /auth/logout` stamps `users.tokens_valid_after` (V14); the JWT filter refuses older tokens. The sign-out button calls it. Tokens are still 7-day bearer tokens in localStorage; refresh-token rotation in HttpOnly cookies was not built. |
