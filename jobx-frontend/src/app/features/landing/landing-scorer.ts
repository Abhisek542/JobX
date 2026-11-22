/**
 * The landing page's "match receipt" playground runs the same rules as
 * com.jobx.scorer.MatchScorer (scoring v2, 2026-11-21), so the maths a
 * visitor plays with is the maths their feed will use. The two are pinned
 * together by shared/scoring-vectors.json, which both test suites run.
 *
 *  1. An exclude word in the title or employment type → excluded. One found
 *     only in the description costs 20 points and the role stays.
 *  2. Keywords are OR: ≥1 must match (directly or through a curated alias).
 *     The strongest hit sets the base (title 60, description 40); every other
 *     hit's weight (title 2, description 1) adds 5, capped at +10, max 70.
 *     A keyword the job lacks never lowers its score.
 *  3. Experience is soft. No preference → 30. Job range unknown → 15. A null
 *     job bound is open; a gap costs 10 a year: max(0, 30 - gap * 10).
 *  4. Total = keyword + experience − penalties, clamped to 0–100.
 *
 * Matching is whole-word with a Unicode word class (letters, marks, digits,
 * '_'), and a boundary is asserted only on a side that ends in a word
 * character, so "java" never hits "javascript" while "c++" and ".net" match.
 *
 * Location is backend-only: the playground's sample jobs don't carry one.
 */

export const SCORING_VERSION = 2;

export interface SampleJob {
  title: string;
  description: string;
  employmentType?: string | null;
  expMin: number | null;
  expMax: number | null;
}

export interface KeywordHit {
  keyword: string;
  where: 'title' | 'description' | 'none';
  /** The spelling that hit, when it was an alias rather than the keyword itself. */
  matchedAs?: string;
}

export type ExperienceState = 'fit' | 'gap' | 'unknown' | 'no_preference';

export type ScoreResult =
  | { excluded: true; reason: 'exclude-word'; word: string; field: 'title' | 'employment type' }
  | { excluded: true; reason: 'no-keyword'; hits: KeywordHit[] }
  | {
      excluded: false;
      hits: KeywordHit[];
      keywordBase: number;
      keywordBonus: number;
      keywordScore: number;
      experienceState: ExperienceState;
      gapYears: number;
      experienceScore: number;
      /** Exclude words found only in the description; each costs PENALTY. */
      penalties: string[];
      penalty: number;
      total: number;
    };

export const TITLE_BASE = 60;
export const DESCRIPTION_BASE = 40;
export const BONUS_PER_WEIGHT = 5;
export const BONUS_CAP = 10;
export const KEYWORD_MAX = 70;
export const EXPERIENCE_MAX = 30;
export const EXPERIENCE_UNKNOWN = 15;
export const DESCRIPTION_EXCLUDE_PENALTY = 20;
export const MAX_SCANNED_DESCRIPTION = 50_000;

/** Mirrors com.jobx.scorer.KeywordAliases.GROUPS (VERSION 1). */
export const ALIAS_GROUPS: readonly (readonly string[])[] = [
  ['javascript', 'js'],
  ['postgresql', 'postgres'],
  ['kubernetes', 'k8s'],
  ['node.js', 'nodejs', 'node js'],
  ['react', 'react.js', 'reactjs'],
  ['vue', 'vue.js', 'vuejs'],
  ['next.js', 'nextjs'],
  ['.net', 'dotnet'],
  ['c#', 'csharp'],
  ['golang', 'go lang'],
  ['site reliability engineering', 'site reliability engineer', 'sre'],
  ['machine learning', 'ml'],
  ['artificial intelligence', 'ai'],
  ['quality assurance', 'qa'],
  ['devops', 'dev ops'],
  ['frontend', 'front-end', 'front end'],
  ['backend', 'back-end', 'back end'],
  ['full stack', 'full-stack', 'fullstack'],
  ['ci/cd', 'cicd'],
  ['amazon web services', 'aws'],
  ['google cloud platform', 'google cloud', 'gcp'],
  ['bengaluru', 'bangalore'],
  ['gurugram', 'gurgaon'],
  ['mumbai', 'bombay'],
  ['chennai', 'madras'],
  ['kolkata', 'calcutta'],
  ['thiruvananthapuram', 'trivandrum'],
  ['kochi', 'cochin'],
  ['pune', 'poona'],
  ['mysuru', 'mysore'],
  ['vadodara', 'baroda'],
];

const BY_SPELLING = new Map<string, readonly string[]>();
for (const group of ALIAS_GROUPS) for (const s of group) BY_SPELLING.set(s, group);

/** The keyword first, then its group's other spellings. */
export function expandKeyword(keyword: string): string[] {
  const k = keyword.trim().toLowerCase();
  return [...new Set([k, ...(BY_SPELLING.get(k) ?? [])])];
}

const WORD_CLASS = '[\\p{L}\\p{M}\\p{N}_]';
const isWordChar = (c: string): boolean => new RegExp(`^${WORD_CLASS}$`, 'u').test(c);
const escapeRegExp = (s: string): string => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/** Whole-word, case-insensitive, with the same one-sided boundary rule as the backend. */
export function containsWord(textLc: string, word: string): boolean {
  const w = word.trim().toLowerCase();
  if (!w) return false;
  const chars = [...w];
  const pattern =
    (isWordChar(chars[0]) ? `(?<!${WORD_CLASS})` : '') +
    escapeRegExp(w) +
    (isWordChar(chars[chars.length - 1]) ? `(?!${WORD_CLASS})` : '');
  return new RegExp(pattern, 'u').test(textLc);
}

function experience(
  job: SampleJob,
  userMin: number | null,
  userMax: number | null,
): { state: ExperienceState; gapYears: number; points: number } {
  if (userMin == null && userMax == null)
    return { state: 'no_preference', gapYears: 0, points: EXPERIENCE_MAX };
  let jMin = job.expMin;
  let jMax = job.expMax;
  if (jMin == null && jMax == null)
    return { state: 'unknown', gapYears: 0, points: EXPERIENCE_UNKNOWN };
  if (jMin != null && jMax != null && jMin > jMax) [jMin, jMax] = [jMax, jMin];
  let gap = 0;
  if (jMax != null && userMin != null && jMax < userMin) gap = userMin - jMax;
  else if (jMin != null && userMax != null && jMin > userMax) gap = jMin - userMax;
  return gap === 0
    ? { state: 'fit', gapYears: 0, points: EXPERIENCE_MAX }
    : { state: 'gap', gapYears: gap, points: Math.max(0, EXPERIENCE_MAX - gap * 10) };
}

export function scoreJob(
  job: SampleJob,
  keywords: readonly string[],
  excludeWords: readonly string[],
  userMin: number | null,
  userMax: number | null,
): ScoreResult {
  const title = (job.title ?? '').toLowerCase();
  const desc = (job.description ?? '').slice(0, MAX_SCANNED_DESCRIPTION).toLowerCase();
  const type = (job.employmentType ?? '').toLowerCase();

  const penalties: string[] = [];
  for (const raw of excludeWords) {
    const word = raw.trim();
    if (!word) continue;
    if (containsWord(title, word))
      return { excluded: true, reason: 'exclude-word', word, field: 'title' };
    if (containsWord(type, word))
      return { excluded: true, reason: 'exclude-word', word, field: 'employment type' };
    if (containsWord(desc, word)) penalties.push(word);
  }

  let weight = 0;
  let anyTitle = false;
  const hits: KeywordHit[] = keywords
    .filter((k) => k.trim())
    .map((raw) => {
      const keyword = raw.trim();
      const spellings = expandKeyword(keyword);
      for (const where of ['title', 'description'] as const) {
        const text = where === 'title' ? title : desc;
        const s = spellings.find((sp) => containsWord(text, sp));
        if (s != null) {
          weight += where === 'title' ? 2 : 1;
          anyTitle ||= where === 'title';
          return s === keyword.toLowerCase()
            ? { keyword, where }
            : { keyword, where, matchedAs: s };
        }
      }
      return { keyword, where: 'none' as const };
    });

  if (weight === 0) return { excluded: true, reason: 'no-keyword', hits };

  const keywordBase = anyTitle ? TITLE_BASE : DESCRIPTION_BASE;
  const keywordBonus = Math.min(BONUS_CAP, BONUS_PER_WEIGHT * (weight - (anyTitle ? 2 : 1)));
  const keywordScore = Math.min(KEYWORD_MAX, keywordBase + keywordBonus);
  const exp = experience(job, userMin, userMax);
  const penalty = DESCRIPTION_EXCLUDE_PENALTY * penalties.length;

  return {
    excluded: false,
    hits,
    keywordBase,
    keywordBonus: keywordScore - keywordBase,
    keywordScore,
    experienceState: exp.state,
    gapYears: exp.gapYears,
    experienceScore: exp.points,
    penalties,
    penalty,
    total: Math.max(0, Math.min(100, keywordScore + exp.points - penalty)),
  };
}
