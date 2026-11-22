import { describe, expect, it } from 'vitest';
import vectors from '../../../../../shared/scoring-vectors.json';
import { SCORING_VERSION, SampleJob, containsWord, scoreJob } from './landing-scorer';

const job = (over: Partial<SampleJob> = {}): SampleJob => ({
  title: 'Senior Backend Java Engineer',
  description: 'Design Spring services and REST APIs. Remote-first team on Postgres.',
  expMin: 5,
  expMax: null,
  ...over,
});

describe('containsWord (mirrors TextMatch.containsWord)', () => {
  it('matches whole words only', () => {
    expect(containsWord('we use javascript', 'java')).toBe(false);
    expect(containsWord('java and spring', 'java')).toBe(true);
    expect(containsWord('one of the leading teams', 'lead')).toBe(false);
  });

  it('handles keywords with symbol edges', () => {
    expect(containsWord('modern c++ and c#', 'c++')).toBe(true);
    expect(containsWord('modern c++ and c#', 'c#')).toBe(true);
    expect(containsWord('asp.net core', '.net')).toBe(true);
  });

  it('uses a Unicode word class, not ASCII', () => {
    expect(containsWord('nos cafés', 'café')).toBe(false);
    expect(containsWord('le café', 'café')).toBe(true);
  });

  it('is case-insensitive on the keyword and ignores blanks', () => {
    expect(containsWord('kotlin services', 'Kotlin')).toBe(true);
    expect(containsWord('anything', '   ')).toBe(false);
  });
});

describe('scoreJob (mirrors MatchScorer v2)', () => {
  it('drops a role whose title holds an exclude word', () => {
    const r = scoreJob(job(), ['java'], ['senior'], 4, 7);
    expect(r).toEqual({ excluded: true, reason: 'exclude-word', word: 'senior', field: 'title' });
  });

  it('only penalises an exclude word found in the description', () => {
    const r = scoreJob(job(), ['java'], ['remote'], 4, 7);
    if (r.excluded) throw new Error('should match');
    expect(r.penalties).toEqual(['remote']);
    expect(r.total).toBe(60 + 30 - 20);
  });

  it('drops a role that matches none of the keywords', () => {
    const r = scoreJob(job(), ['golang'], [], 4, 7);
    expect(r.excluded && r.reason).toBe('no-keyword');
  });

  it('scores by the strongest hit plus a capped bonus', () => {
    // title hits backend + java (2+2), description spring + postgres (1+1):
    // base 60, extra weight 4 → +20, capped at +10
    const r = scoreJob(job(), ['backend', 'java', 'spring', 'postgres'], [], 4, 7);
    if (r.excluded) throw new Error('should match');
    expect(r.keywordBase).toBe(60);
    expect(r.keywordBonus).toBe(10);
    expect(r.keywordScore).toBe(70);
  });

  it('reports an alias hit under the user keyword', () => {
    const r = scoreJob(job(), ['postgresql'], [], null, null);
    if (r.excluded) throw new Error('should match');
    expect(r.hits[0]).toEqual({
      keyword: 'postgresql',
      where: 'description',
      matchedAs: 'postgres',
    });
  });

  it('gives half credit when the job publishes no experience', () => {
    const r = scoreJob(job({ expMin: null }), ['java'], [], 4, 7);
    if (r.excluded) throw new Error('should match');
    expect(r.experienceState).toBe('unknown');
    expect(r.experienceScore).toBe(15);
  });

  it('takes 10 points per year outside the range, never below zero', () => {
    const under = scoreJob(job({ expMin: 10 }), ['java'], [], 4, 7);
    if (under.excluded) throw new Error('should match');
    expect(under.gapYears).toBe(3);
    expect(under.experienceScore).toBe(0);
  });
});

describe('shared/scoring-vectors.json (also run by SharedScoringVectorsTest)', () => {
  it('is for this scoring version', () => {
    expect(vectors.scoringVersion).toBe(SCORING_VERSION);
  });

  type V = {
    name: string;
    profile: { keywords: string[]; excludeWords?: string[]; expMin?: number; expMax?: number };
    job: {
      title: string;
      description: string;
      employmentType?: string;
      expMin?: number;
      expMax?: number;
    };
    expect: { excluded: boolean; score: number; matchedKeywords: string[] };
  };

  for (const v of vectors.vectors as V[]) {
    it(v.name, () => {
      const r = scoreJob(
        {
          title: v.job.title,
          description: v.job.description,
          employmentType: v.job.employmentType ?? null,
          expMin: v.job.expMin ?? null,
          expMax: v.job.expMax ?? null,
        },
        v.profile.keywords,
        v.profile.excludeWords ?? [],
        v.profile.expMin ?? null,
        v.profile.expMax ?? null,
      );
      expect(r.excluded).toBe(v.expect.excluded);
      expect(r.excluded ? 0 : r.total).toBe(v.expect.score);
      const matched = r.excluded
        ? []
        : r.hits.filter((h) => h.where !== 'none').map((h) => h.keyword);
      expect(matched).toEqual(v.expect.matchedKeywords);
    });
  }
});
