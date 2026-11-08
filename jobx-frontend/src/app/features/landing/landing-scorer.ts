/**
 * The landing page's "match receipt" playground runs the same rules as
 * com.jobx.scorer.MatchScorer, so the maths a visitor plays with is the maths
 * their feed will use. Keep the two in step: if MatchScorer changes, this file
 * and landing-scorer.spec.ts change with it.
 *
 *  1. Any exclude word in title or description → excluded.
 *  2. Keywords are OR: ≥1 must match. A title hit weighs 2, description-only 1.
 *     keywordScore = round(70 * min(1, weight / (keywords * 2))).
 *  3. Experience is soft: a null bound is open (min → 0, max → ∞), and a gap
 *     costs 10 points a year. experienceScore = max(0, 30 - gap * 10).
 *  4. Total = keywordScore + experienceScore, 0–100.
 *
 * Matching is whole-word, but a boundary is asserted only on a side that ends
 * in a word character — so "java" never hits "javascript", while "c++" and
 * ".net" still match.
 */

export interface SampleJob {
  title: string;
  description: string;
  expMin: number | null;
  expMax: number | null;
}

export interface KeywordHit {
  keyword: string;
  where: 'title' | 'description' | 'none';
}

export type ScoreResult =
  | { excluded: true; reason: 'exclude-word'; word: string }
  | { excluded: true; reason: 'no-keyword'; hits: KeywordHit[] }
  | {
      excluded: false;
      hits: KeywordHit[];
      weight: number;
      maxWeight: number;
      keywordScore: number;
      gapYears: number;
      experienceScore: number;
      total: number;
    };

const isWordChar = (c: string): boolean => /[A-Za-z0-9_]/.test(c);
const escapeRegExp = (s: string): string => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/** Whole-word, case-insensitive, with the same one-sided boundary rule as the backend. */
export function containsWord(textLc: string, word: string): boolean {
  const w = word.trim().toLowerCase();
  if (!w) return false;
  const pattern =
    (isWordChar(w[0]) ? '(?<![A-Za-z0-9_])' : '') +
    escapeRegExp(w) +
    (isWordChar(w[w.length - 1]) ? '(?![A-Za-z0-9_])' : '');
  return new RegExp(pattern).test(textLc);
}

export function scoreJob(
  job: SampleJob,
  keywords: readonly string[],
  excludeWords: readonly string[],
  userMin: number | null,
  userMax: number | null,
): ScoreResult {
  const title = job.title.toLowerCase();
  const desc = job.description.toLowerCase();

  for (const word of excludeWords) {
    if (containsWord(title, word) || containsWord(desc, word)) {
      return { excluded: true, reason: 'exclude-word', word };
    }
  }

  let titleHits = 0;
  let descHits = 0;
  const hits: KeywordHit[] = keywords.map((keyword) => {
    if (containsWord(title, keyword)) {
      titleHits++;
      return { keyword, where: 'title' };
    }
    if (containsWord(desc, keyword)) {
      descHits++;
      return { keyword, where: 'description' };
    }
    return { keyword, where: 'none' };
  });

  if (titleHits + descHits === 0) return { excluded: true, reason: 'no-keyword', hits };

  const weight = titleHits * 2 + descHits;
  const maxWeight = keywords.length * 2;
  const keywordScore = Math.round(70 * Math.min(1, weight / maxWeight));

  let gapYears = 0;
  if (job.expMax != null && userMin != null && job.expMax < userMin) {
    gapYears = userMin - job.expMax;
  } else if (job.expMin != null && userMax != null && job.expMin > userMax) {
    gapYears = job.expMin - userMax;
  }
  const experienceScore = Math.max(0, 30 - gapYears * 10);

  return {
    excluded: false,
    hits,
    weight,
    maxWeight,
    keywordScore,
    gapYears,
    experienceScore,
    total: keywordScore + experienceScore,
  };
}
