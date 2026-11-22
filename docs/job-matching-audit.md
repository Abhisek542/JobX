# Job Matching Algorithm Audit

**Application:** JobX  
**Audit date:** 2026-11-21  
**Scope:** Backend ingestion, normalization, scoring, match persistence, rescoring, feed ordering, frontend scoring parity, and automated tests.

## Executive summary

The current matching engine is a deterministic rule-based scorer. Its core keyword math is internally consistent and has good unit coverage, but it is not yet a reliable job-matching system for an India-first product.

The most important issue is that location is not part of matching at all. `Job.location` is explicitly display-only, and user profiles contain no location, country, city, or work-mode preference. A role outside India can therefore match and rank identically to an otherwise equivalent Indian role.

The second major issue is freshness: once a posting's external ID is known, the scheduler skips it permanently until TTL expiry. Changed descriptions, titles, locations, or experience requirements are not applied to the stored job, so existing matches can become stale without detection.

### Priority summary

| Priority | Finding | Consequence |
|---|---|---|
| P0 | Location is not modeled or scored | Non-Indian and unsuitable work locations can appear as valid matches |
| P1 | Known jobs are never refreshed | Changed postings and match scores remain stale |
| P1 | Unknown experience receives full experience credit | Incomplete data is treated as a perfect fit |
| P1 | Rescoring is synchronous and unbounded | Profile saves can become slow or time out as data grows |
| P2 | Experience parser uses the first incidental match | Scores can be based on the wrong requirement |
| P2 | Keyword score is diluted by unmatched keywords | Adding a preference lowers scores for unchanged jobs |
| P2 | Hard exclusions scan the entire description | Legitimate jobs can be removed due to incidental text |
| P3 | Unicode boundaries and locale handling are incomplete | Non-ASCII keywords can produce false positives/negatives |
| P3 | Match explanations are not persisted | False matches are difficult to diagnose from production data |

No source files were changed by this audit. This report is the only added artifact.

## 1. Matching pipeline

```text
ATS/career page
    |
    v
Fetcher translates title, description, location, dates, and experience
    |
    v
FetchScheduler deduplicates by (company, external_id)
    |
    +--> only newly inserted jobs reach MatchingService during a fetch
    |
    v
MatchingService loads each active watcher and FilterProfile
    |
    v
MatchScorer
    1. hard exclude-word scan
    2. OR keyword matching
    3. experience-distance score
    4. total score from 0 to 100
    |
    v
Match row persisted per (user, job)
    |
    v
GET /matches -> frontend filters/searches/sorts locally
```

Relevant implementation points:

- [FetchScheduler.java:202](../jobx-backend/src/main/java/com/jobx/scheduler/FetchScheduler.java:202) loads known IDs before fetching.
- [FetchScheduler.java:256](../jobx-backend/src/main/java/com/jobx/scheduler/FetchScheduler.java:256) skips known postings and only saves new jobs.
- [MatchingService.java:45](../jobx-backend/src/main/java/com/jobx/service/MatchingService.java:45) fans a new job out to active watchers.
- [MatchScorer.java:40](../jobx-backend/src/main/java/com/jobx/scorer/MatchScorer.java:40) calculates the score.
- [MatchController.java:33](../jobx-backend/src/main/java/com/jobx/controller/MatchController.java:33) returns all matches for local frontend ordering.

## 2. Current scoring model

### 2.1 Hard exclusions

Any exclude word found as a whole word in the title or full description immediately removes the job:

```text
if excludeWord appears in title OR description:
    excluded = true
    score = 0
```

The scorer correctly avoids ordinary substring bleed. For example, `lead` does not match `leading`, and `java` does not match `javascript`.

Implementation: [MatchScorer.java:47](../jobx-backend/src/main/java/com/jobx/scorer/MatchScorer.java:47).

### 2.2 Keyword matching

Keywords use OR semantics. At least one keyword must match. A title hit weighs twice as much as a description-only hit:

```text
actualWeight = titleHits * 2 + descriptionOnlyHits
maxWeight    = numberOfKeywords * 2
keywordScore = round(70 * min(1, actualWeight / maxWeight))
```

Implementation: [MatchScorer.java:58](../jobx-backend/src/main/java/com/jobx/scorer/MatchScorer.java:58).

### 2.3 Experience matching

Experience is soft rather than a gate:

```text
if job and profile ranges overlap:
    experienceScore = 30
else:
    experienceScore = max(0, 30 - gapYears * 10)
```

The final score is:

```text
total = keywordScore + experienceScore
```

Implementation: [MatchScorer.java:81](../jobx-backend/src/main/java/com/jobx/scorer/MatchScorer.java:81).

### 2.4 Lifecycle behavior

- New jobs are scored for every active watcher.
- Adding a watch backfills existing jobs.
- Saving a profile rescans jobs on active watches.
- NEW matches that no longer pass after a profile edit are deleted.
- SEEN, APPLIED, and DISMISSED matches are retained even if the profile no longer matches them.

The rescore behavior is implemented in [MatchingService.java:134](../jobx-backend/src/main/java/com/jobx/service/MatchingService.java:134).

## 3. Findings

### P0 — Location is completely absent from matching

`Job.location` is explicitly marked display-only and `MatchScorer` never reads it. `FilterProfile` has only keywords, exclude words, and experience bounds; it has no country, city, remote, hybrid, or onsite preference.

Evidence:

- [Job.java:50](../jobx-backend/src/main/java/com/jobx/entity/Job.java:50)
- [FilterProfile.java:13](../jobx-backend/src/main/java/com/jobx/entity/FilterProfile.java:13)
- [MatchScorer.java:40](../jobx-backend/src/main/java/com/jobx/scorer/MatchScorer.java:40)
- [V1__create_schema.sql:31](../jobx-backend/src/main/resources/db/migration/V1__create_schema.sql:31)

#### Impact

For a global board, these postings are equivalent to the scorer:

```text
Senior Java Engineer — Bengaluru, India
Senior Java Engineer — New York, United States
Senior Java Engineer — London, United Kingdom
```

If the keyword and experience data are the same, all receive the same score. Board-level country tokens for some platforms reduce the problem but do not solve it for multi-country boards or jobs with multiple locations.

#### Recommendation

Add normalized job fields rather than relying on display strings:

- `countryCode` / ISO-2 or ISO-3
- normalized `city`
- `workplaceType`: `REMOTE`, `HYBRID`, `ONSITE`, `UNKNOWN`
- a collection of locations for multi-location postings

Add profile preferences such as allowed countries, cities, and work modes. Apply location as a hard eligibility filter when the user explicitly restricts it; otherwise use it as a separately explainable score component. Preserve `UNKNOWN` rather than silently treating it as India or as a match.

### P1 — Known postings are never refreshed

The scheduler builds a set of known external IDs and skips every known posting. The fetchers also use the same filter before detail calls. There is no upsert or content-change path for an existing job.

Evidence:

- [FetchScheduler.java:214](../jobx-backend/src/main/java/com/jobx/scheduler/FetchScheduler.java:214)
- [FetchScheduler.java:256](../jobx-backend/src/main/java/com/jobx/scheduler/FetchScheduler.java:256)
- [Job.java:41](../jobx-backend/src/main/java/com/jobx/entity/Job.java:41)

#### Impact

An employer can change:

- title
- description or required skills
- location or work mode
- experience requirement
- application URL

JobX continues using the original snapshot. Existing match scores and matched keywords remain stale until the job is removed by TTL. A posting initially ingested without a description may also never become enriched.

#### Recommendation

Separate “already seen” from “needs refresh.” For each fetched posting:

1. Compute a normalized content fingerprint over scoring-relevant fields.
2. Upsert changed fields for the existing external ID.
3. Rescore matches only when relevant fields changed.
4. Keep `firstSeenAt` and match `createdAt` stable.
5. Record `lastObservedAt` and optionally `lastChangedAt` for diagnostics.

Add a regression test proving that a changed description changes `matchedKeywords` and score without creating a duplicate match.

### P1 — Unknown experience receives the maximum 30 points

When either the job experience range is missing or the profile range is open, `distance` stays zero and the job receives the full experience score. This is especially significant because experience parsing is explicitly best-effort.

Evidence:

- [MatchScorer.java:81](../jobx-backend/src/main/java/com/jobx/scorer/MatchScorer.java:81)
- [Job.java:72](../jobx-backend/src/main/java/com/jobx/entity/Job.java:72)
- [ExperienceParser.java:12](../jobx-backend/src/main/java/com/jobx/fetcher/ExperienceParser.java:12)

#### Impact

A job with no parseable experience information can score 100 from a single title keyword, exactly like a job whose requirement overlaps the user's range. Missing data is therefore interpreted as strong evidence.

#### Recommendation

Use three states instead of treating missing as overlap:

- known overlap: full experience credit
- known gap: penalty
- unknown: neutral or reduced credit, with an explanation such as `experience unavailable`

Do not make this a silent behavior change. Existing scores should be versioned or rescored in a controlled migration.

### P1 — Profile rescoring is synchronous and unbounded

`PUT /profile/filter` saves the profile and immediately scans every job for every active watch. Each job can run up to 50 keyword checks and 50 exclusion checks against a potentially large description.

Evidence:

- [FilterProfileController.java:75](../jobx-backend/src/main/java/com/jobx/controller/FilterProfileController.java:75)
- [MatchingService.java:137](../jobx-backend/src/main/java/com/jobx/service/MatchingService.java:137)
- [MatchingService.java:149](../jobx-backend/src/main/java/com/jobx/service/MatchingService.java:149)
- [FilterProfileRequest.java:14](../jobx-backend/src/main/java/com/jobx/dto/FilterProfileRequest.java:14)

The new-job path also performs an existence query per watcher/job before scoring:

- [MatchingService.java:98](../jobx-backend/src/main/java/com/jobx/service/MatchingService.java:98)

#### Impact

Profile saves can hold a request thread and transaction while doing a large amount of CPU and database work. The current approach is likely acceptable for small beta feeds but will degrade with many watched boards or long-lived feeds.

#### Recommendation

- Compile normalized keyword/exclusion patterns once per scoring operation, not once per text lookup.
- Load profiles for all active watchers in batches during a fetch cycle.
- Batch existing match IDs instead of issuing one existence query per user/job.
- Move large profile rescoring to an asynchronous job with status/progress.
- Add maximum description length or precomputed searchable text if needed.
- Add metrics for jobs scanned, matches created/removed/updated, and rescore duration.

### P2 — Experience parsing uses the first incidental expression

`ExperienceParser` searches the entire description and returns the first matching range. It does not identify the requirements section or distinguish mandatory qualifications from benefits, company history, or unrelated experience statements.

Evidence:

- [ExperienceParser.java:32](../jobx-backend/src/main/java/com/jobx/fetcher/ExperienceParser.java:32)
- [ExperienceParser.java:34](../jobx-backend/src/main/java/com/jobx/fetcher/ExperienceParser.java:34)

The parser supports only a small set of forms:

- `3-5 years`
- `5+ years`
- `minimum 2 years`
- `at least 2 years`

It does not support common variants such as `2 to 4 years`, `2–4 years` with every dash variant, `2 years minimum`, structured ATS fields, or multiple requirement ranges with a selection policy.

#### Recommendation

Prefer structured ATS fields where available. For free text, extract candidates with context and choose from requirement sections, or retain an uncertainty flag when multiple contradictory ranges are found. Add fixtures containing competing ranges and non-requirement numbers.

### P2 — Adding an unmatched keyword lowers an unchanged job's score

Because `maxWeight` is based on the full keyword list, a job's score changes when the user adds a keyword that the job does not contain.

Example:

| Profile | Job | Score |
|---|---|---:|
| `java` | `Java Engineer` | 100 |
| `java`, `kubernetes` | same job | 65 |

Evidence: [MatchScorer.java:77](../jobx-backend/src/main/java/com/jobx/scorer/MatchScorer.java:77).

This is a legitimate coverage metric, but it is not a stable relevance score. The frontend also describes extra keywords as adding reach, which is incomplete because they reduce scores for existing roles.

#### Recommendation

Choose and document one of these models:

1. Keep coverage scoring but rename the metric and explain it clearly.
2. Score matched keywords independently, then apply a bounded coverage bonus.
3. Normalize by matched keyword importance rather than the total number of configured keywords.

Whichever model is selected should be backed by ranking examples, not only arithmetic tests.

### P2 — Hard exclusions scan the entire description

Exclude words are absolute vetoes anywhere in title or description:

- [MatchScorer.java:47](../jobx-backend/src/main/java/com/jobx/scorer/MatchScorer.java:47)

This is useful for explicit constraints such as `internship` or `contract`, but it can produce false negatives when the word appears in:

- “we support interns in our community”
- legal or equal-opportunity boilerplate
- a comparison to a technology or employment type
- a list of unrelated team roles

Word boundaries fix substring bleed but do not fix semantic context. Consider field-aware exclusions: title and structured employment type should carry more weight than arbitrary description mentions. At minimum, persist the excluded word and field for diagnostics.

### P2 — Keyword matching is lexical only

The engine does not normalize aliases, abbreviations, morphology, or skill relationships. Examples:

- `JS` versus `JavaScript`
- `SRE` versus `site reliability engineering`
- `Postgres` versus `PostgreSQL`
- `Spring Boot` versus `Spring`
- `Bengaluru` versus `Bangalore`

This is consistent with the product's stated rule-based v1 scope, but it limits recall and is particularly relevant to Indian location names and ATS-specific terminology. Any synonym layer should be explicit, versioned, and explainable; do not silently introduce opaque semantic matching.

### P3 — Unicode word boundaries and locale handling are incomplete

The backend's `isWordChar` recognizes only ASCII letters, digits, and underscore:

- [MatchScorer.java:123](../jobx-backend/src/main/java/com/jobx/scorer/MatchScorer.java:123)

Consequently, a non-ASCII keyword can match inside a larger word because no trailing boundary is added. Lowercasing also uses the JVM default locale rather than `Locale.ROOT`:

- [MatchScorer.java:41](../jobx-backend/src/main/java/com/jobx/scorer/MatchScorer.java:41)

The frontend has a similar ASCII boundary implementation:

- [landing-scorer.ts:45](../jobx-frontend/src/app/features/landing/landing-scorer.ts:45)

#### Recommendation

Use a consistent Unicode-aware tokenization strategy in both backend and frontend, or keep scoring server-authoritative and make the frontend playground consume shared test vectors. Add Turkish-locale and non-ASCII regression cases.

### P3 — Match explanations are not sufficient for production diagnosis

`ScoredJob` creates a human-readable reason, but `Match` stores only the numeric score and matched keyword list:

- [MatchScorer.java:32](../jobx-backend/src/main/java/com/jobx/scorer/MatchScorer.java:32)
- [Match.java:69](../jobx-backend/src/main/java/com/jobx/entity/Match.java:69)

The persisted result does not say whether each keyword matched in the title or description, which exclusion fired, whether experience was unknown, or which scoring version generated the score.

#### Recommendation

Persist a compact explanation structure or a versioned scoring snapshot, for example:

```json
{
  "scoringVersion": 2,
  "keywordHits": [{"keyword": "java", "field": "title"}],
  "experience": {"state": "unknown"},
  "location": {"state": "matched", "country": "IN"}
}
```

This makes support investigations and score migrations materially safer.

## 4. Ranking and feed behavior

The backend exposes matches ordered by `createdAt` descending:

- [MatchController.java:33](../jobx-backend/src/main/java/com/jobx/controller/MatchController.java:33)

The frontend defaults to score sorting and can switch to newest sorting. This is acceptable for the current small-feed design, but there are two implications:

1. `MatchScorer.rank()` exists but is not part of the production path.
2. Ties have no explicit deterministic secondary key in either the backend scorer or frontend score sort.

Recommendation: define a stable order such as `score DESC, firstSeenAt DESC, id ASC` and use it consistently. If ranking is intentionally client-side, document that the API order is transport order rather than relevance order.

## 5. Rescoring and user-state semantics

The profile-save reconciliation is a strong improvement: it creates missing matches, refreshes changed scores, and removes NEW matches that no longer pass.

However, it deliberately leaves SEEN, APPLIED, and DISMISSED matches untouched when a profile excludes them:

- [MatchingService.java:153](../jobx-backend/src/main/java/com/jobx/service/MatchingService.java:153)

That is correct for preserving user history, but it means those rows can contain scores and matched keywords that no longer correspond to the current profile. The UI must treat them as historical snapshots, not current recommendations.

Recommendation: store `profileVersion` or `scoringVersion` on matches so historical and current scores are distinguishable.

## 6. What is already strong

- Whole-word matching avoids the previous `Java`/`JavaScript` and `lead`/`leading` failures.
- Symbol-edged keywords such as `C++`, `C#`, and `.NET` are explicitly covered.
- Keyword, exclusion, and experience behavior are deterministic and explainable.
- New jobs are scored for all active watchers, not just the fetch initiator.
- Adding a watcher backfills existing jobs.
- Saving a profile triggers rescore immediately.
- Database uniqueness protects one live match per `(user, job)`.
- Backend and frontend landing-page scoring intentionally mirror the same rules.

## 7. Test coverage audit

The repository has substantial unit coverage for the existing rules, especially in:

- [MatchScorerTest.java](../jobx-backend/src/test/java/com/jobx/scorer/MatchScorerTest.java)
- [MatchingServiceTest.java](../jobx-backend/src/test/java/com/jobx/service/MatchingServiceTest.java)
- [ExperienceParserTest.java](../jobx-backend/src/test/java/com/jobx/fetcher/ExperienceParserTest.java)
- [landing-scorer.spec.ts](../jobx-frontend/src/app/features/landing/landing-scorer.spec.ts)

Important missing or under-specified tests:

| Area | Missing test |
|---|---|
| Location | India versus non-India, city aliases, remote/hybrid, multi-location jobs |
| Refresh | Existing external ID with changed title/description/location/experience |
| Unknown data | Missing experience versus known overlap |
| Parser | Competing ranges, `to` ranges, contextual sections, structured ATS fields |
| Unicode | Non-ASCII keywords and Turkish locale behavior |
| Ranking | Stable tie ordering and score-version changes |
| Performance | Large profile rescore and large watcher fanout |
| Cross-ATS | Same logical posting normalized consistently across fetchers |
| Explanation | Title hit versus description hit persisted and rendered |
| Safety | Malformed job ranges such as `expMin > expMax` |

The backend test suite could not be executed in this environment: both Maven wrapper commands failed before starting Maven (`Cannot start maven from wrapper`), and `mvn` is not installed. The conclusions above are based on source inspection and existing test source, not a fresh test run.

## 8. Recommended implementation plan

### Phase 1 — Correct eligibility and data quality

1. Add normalized location/workplace fields to `Job`.
2. Add location preferences to `FilterProfile` and request/response DTOs.
3. Apply explicit location eligibility before keyword scoring.
4. Treat missing experience as unknown, not full credit.
5. Add scoring explanations and a scoring version.

### Phase 2 — Keep jobs and scores fresh

1. Stop treating a known external ID as permanently immutable.
2. Upsert changed job snapshots.
3. Rescore only when scoring-relevant content changes.
4. Preserve match status and creation time across refreshes.
5. Add refresh and stale-data metrics.

### Phase 3 — Improve recall and ranking quality

1. Replace first-match experience parsing with structured/context-aware extraction.
2. Define keyword coverage versus relevance semantics.
3. Add a curated, explainable synonym/alias dictionary.
4. Add deterministic tie-breakers.
5. Evaluate rankings against labeled examples from real Indian postings.

### Phase 4 — Scale the matching path

1. Batch watcher/profile loading.
2. Cache compiled patterns per profile version.
3. Batch match existence checks and writes where practical.
4. Move large rescoring operations off the request thread.
5. Add latency and match-quality dashboards.

## 9. Acceptance criteria for a production-ready matcher

- A user can specify India, selected Indian cities, and remote/hybrid preferences.
- A non-eligible location cannot appear as a normal recommendation when a hard location constraint is active.
- A changed ATS posting updates its stored scoring fields without creating a duplicate job or match.
- Unknown experience is visibly distinguished from a confirmed experience fit.
- Every match can explain its keyword fields, experience state, and location decision.
- Profile saves remain responsive for the expected beta feed size.
- Backend and frontend use shared scoring test vectors.
- Real labeled examples measure precision, recall, and ranking quality by location and ATS.


---

## 10. Resolution (2026-11-21, branch `task/job-matching-fix`)

Every finding was addressed. The scoring-rule changes (keywords, excludes,
unknown experience, location) were approved by Abhisek before implementation,
superseding the v1 rules that `jobx-backend/CLAUDE.md` marked DECIDED.
Migration: `V16__matching_v2.sql`. `MatchScorer.SCORING_VERSION = 2`.

| Finding | Resolution |
|---|---|
| P0 Location absent | `LocationNormalizer` derives `country_codes`, `cities`, `workplace_type` on every job (ATS hints from Lever/Ashby win). Profiles gain `countries`, `cities`, `work_modes`, **opt-in**: existing profiles have none; the frontend prefills India for new profiles. A role outside the chosen countries/cities/modes is excluded; an unknown location passes and is labelled, never assumed Indian. Remote roles skip the city check. |
| P1 Known jobs never refreshed | Each job carries a SHA-256 `content_hash`. List-only fetchers (Greenhouse, Lever, Ashby, Amazon, Capgemini) re-offer every stored posting; detail-call fetchers get a budget (every incomplete job plus the 10 least recently checked per board, `jobx.fetch.refresh-per-board`). Unchanged → `last_checked_at` only; changed → updated **in place** (no duplicate, `first_seen_at` and the TTL clock untouched), `last_changed_at` stamped, matches reconciled and their denormalized title/apply URL refreshed. |
| P1 Unknown experience = full credit | Unknown job experience scores 15/30 and is labelled "experience unknown". A profile with no experience preference still scores 30. |
| P1 Synchronous, unbounded rescore | Profiles compile once (`CompiledProfile`); watcher profiles load in one batch. `ProfileRescoreCoordinator` rescores inline up to `jobx.matching.sync-rescore-max-jobs` (2000) jobs, otherwise on one background thread, coalesced per user. PUT returns `rescore: {state: DONE|QUEUED, …}`; the frontend polls `GET /profile/filter/rescore`. Micrometer timers/counters: `jobx.matching.*`. |
| P2 Experience parser takes first match | Candidates are ranked by context (requirement words, requirements section) and negative context (founded, years ago, leave, …) is rejected. New forms: "2 to 4", every dash variant, "N years minimum", "N years of experience". min>max swapped, >40 ignored. JSON-LD `experienceRequirements` is preferred where present (Avature, Cognizant, Gusto, JazzHR, Jobvite). |
| P2 Keyword dilution | Strength + bonus: strongest hit 60 (title) / 40 (description), +5 per extra hit weight, capped at +10, max 70. A keyword the job lacks never lowers its score. |
| P2 Excludes scan whole description | Field-aware: title or employment-type hit drops the role; description-only hit costs 20 and the role stays. The word and field are persisted. |
| P2 Lexical only | `KeywordAliases` — a small, versioned list of true equivalents (k8s, postgres, node.js, front-end, Bengaluru/Bangalore, …). The explanation records the spelling that hit. No stemming, no semantics. |
| P3 Unicode / locale | Word class is `[\p{L}\p{M}\p{N}_]`; lower-casing uses `Locale.ROOT`. Description scanning is capped at 50,000 chars. |
| P3 Explanations | `matches.explanation` (jsonb): keyword hits with field and alias, keyword points, exclusions, penalty, experience state, location state. The drawer renders it as "Why this score". |
| §4 Ranking ties | Server feed: score desc, created desc, id asc (`idx_matches_user_score`). Frontend sorts are total with the same tie-breakers. |
| §5 Historical scores | `matches.scoring_version` and `scored_at`. `MatchResponse.stale` is true when the version is old, or the score predates the profile's or the posting's last change. Card shows "Older score"; drawer explains. |
| §7 Test gaps | `shared/scoring-vectors.json` is run by `SharedScoringVectorsTest` and `landing-scorer.spec.ts`. New: `LocationNormalizerTest`, `ProfileRescoreCoordinatorTest`, `MatchResponseStaleTest`, refresh/budget cases in `FetchSchedulerSharedJobsTest`, parser, alias, Unicode/Turkish and tie-break cases. Backend suite 893 → 996; frontend suite 126 (both include the 25 shared vectors). |

**Still open / known limitations**

- Existing matches keep their v1 scores (flagged stale) until the user next
  saves their profile or an admin runs `POST /admin/rescore`, which queues a
  background rescore for every user. Run it once after deploying V16.
- Existing jobs get location fields on their next refresh; until then the
  scorer normalizes `location` on the fly.
- The `CUSTOM` crawler path does not read JSON-LD `experienceRequirements` yet.
- Detail-call fetchers (Workable, SmartRecruiters, Workday, …) refresh on a
  budget, so an edit to a posting there can take several cycles to land.
- The rescore queue is in memory: a restart drops queued work (the next save
  or `POST /admin/rescore` re-queues).
- Not done: precision/recall measurement against labelled real examples
  (§9's last criterion) — needs a hand-labelled set.
- Not live-verified against the dev database or in a browser; unit and
  build verification only.
