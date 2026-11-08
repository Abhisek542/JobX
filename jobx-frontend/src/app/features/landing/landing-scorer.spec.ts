import { describe, expect, it } from 'vitest';
import { SampleJob, containsWord, scoreJob } from './landing-scorer';

const job = (over: Partial<SampleJob> = {}): SampleJob => ({
  title: 'Senior Backend Java Engineer',
  description: 'Design Spring services and REST APIs. Remote-first team on Postgres.',
  expMin: 5,
  expMax: null,
  ...over,
});

describe('containsWord (mirrors MatchScorer.containsWord)', () => {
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

  it('is case-insensitive on the keyword and ignores blanks', () => {
    expect(containsWord('kotlin services', 'Kotlin')).toBe(true);
    expect(containsWord('anything', '   ')).toBe(false);
  });
});

describe('scoreJob (mirrors MatchScorer.score)', () => {
  it('hard-excludes on any exclude word', () => {
    const r = scoreJob(job(), ['java'], ['remote'], 4, 7);
    expect(r).toEqual({ excluded: true, reason: 'exclude-word', word: 'remote' });
  });

  it('drops a role that matches none of the keywords', () => {
    const r = scoreJob(job(), ['golang'], [], 4, 7);
    expect(r.excluded).toBe(true);
    expect(r.excluded && r.reason).toBe('no-keyword');
  });

  it('weighs a title hit double and caps keyword points at 70', () => {
    // backend + java in title (2+2), spring + remote in description (1+1) → 6/8
    const r = scoreJob(job(), ['backend', 'java', 'spring', 'remote'], [], 4, 7);
    if (r.excluded) throw new Error('should match');
    expect(r.weight).toBe(6);
    expect(r.maxWeight).toBe(8);
    expect(r.keywordScore).toBe(Math.round(70 * 0.75));
  });

  it('treats a null job bound as open — 5+ years fits a 4–7 profile', () => {
    const r = scoreJob(job(), ['java'], [], 4, 7);
    if (r.excluded) throw new Error('should match');
    expect(r.gapYears).toBe(0);
    expect(r.experienceScore).toBe(30);
    expect(r.total).toBe(70 + 30);
  });

  it('takes 10 points per year outside the range, never below zero', () => {
    const under = scoreJob(job({ expMin: 10 }), ['java'], [], 4, 7);
    if (under.excluded) throw new Error('should match');
    expect(under.gapYears).toBe(3);
    expect(under.experienceScore).toBe(0);

    const over = scoreJob(job({ expMin: 2, expMax: 4 }), ['java'], [], 6, 9);
    if (over.excluded) throw new Error('should match');
    expect(over.gapYears).toBe(2);
    expect(over.experienceScore).toBe(10);
  });

  it('scores the full 30 when the user leaves their range open', () => {
    const r = scoreJob(job({ expMin: 12 }), ['java'], [], null, null);
    if (r.excluded) throw new Error('should match');
    expect(r.experienceScore).toBe(30);
  });
});
