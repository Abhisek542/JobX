import { SampleJob } from './landing-scorer';

/**
 * Everything the landing page shows that is not a product fact is SAMPLE data
 * and is labelled as such on screen (uiux_plan.md §7). Product facts here must
 * track the backend:
 *  - READABLE_BOARDS: platforms whose fetcher is registered AND currently work.
 *    Gusto has a fetcher but Cloudflare challenges it since 2026-10-25, so it
 *    is deliberately not advertised. iCIMS was dropped and is never listed.
 *  - CHECK_INTERVAL_MIN: jobx.fetch.interval-ms (30 min).
 *  - MANUAL_COOLDOWN_MIN: jobx.fetch.manual-cooldown-ms (5 min).
 *  - TTL_DAYS: jobx.retention.job-ttl-days (6).
 */
export const READABLE_BOARDS = [
  'Greenhouse',
  'Lever',
  'Ashby',
  'Workable',
  'SmartRecruiters',
  'Workday',
  'Rippling',
  'BambooHR',
  'Jobvite',
  'JazzHR',
  'Avature',
  'SuccessFactors',
] as const;

export const CHECK_INTERVAL_MIN = 30;
export const MANUAL_COOLDOWN_MIN = 5;
export const TTL_DAYS = 6;

/** Hero radar blips. angle: degrees clockwise from 12 o'clock; r: 0..1 of radius. */
export interface Blip {
  angle: number;
  r: number;
  label: string;
}

export const BLIPS: readonly Blip[] = [
  { angle: 32, r: 0.78, label: 'ASHBY · Company A' },
  { angle: 78, r: 0.55, label: 'GREENHOUSE · Company B' },
  { angle: 128, r: 0.82, label: 'LEVER · Company C' },
  { angle: 176, r: 0.4, label: 'WORKDAY · Company D' },
  { angle: 222, r: 0.74, label: 'SMARTRECRUITERS · Company E' },
  { angle: 268, r: 0.6, label: 'CAREERS PAGE · Company F' },
  { angle: 312, r: 0.86, label: 'RIPPLING · Company G' },
  { angle: 350, r: 0.45, label: 'BAMBOOHR · Company H' },
];

export interface Catch {
  title: string;
  meta: string;
  score: number;
}

export const CATCHES: readonly Catch[] = [
  { title: 'Senior Backend Engineer', meta: 'Sample company · Ashby', score: 92 },
  { title: 'Java Platform Engineer', meta: 'Sample company · Greenhouse', score: 87 },
  { title: 'Software Engineer, APIs', meta: 'Sample company · Lever', score: 74 },
  { title: 'Staff Engineer, Payments', meta: 'Sample company · Workday', score: 81 },
];

export interface PlaygroundJob extends SampleJob {
  id: string;
  short: string;
  source: string;
}

export const PLAYGROUND_JOBS: readonly PlaygroundJob[] = [
  {
    id: 'a',
    short: 'Sr. Backend · Ashby',
    title: 'Senior Backend Java Engineer',
    source: 'Ashby · Remote',
    description:
      'You will design Spring services and REST APIs for our payments platform. We are a remote-first team working with Postgres, Kafka and AWS.',
    expMin: 5,
    expMax: null,
  },
  {
    id: 'b',
    short: 'Principal · Lever',
    title: 'Principal Platform Engineer',
    source: 'Lever · Bengaluru',
    description:
      'Own the backend platform group. Deep Java and Kubernetes experience; mentor senior engineers across teams.',
    expMin: 10,
    expMax: null,
  },
  {
    id: 'c',
    short: 'Frontend · Careers page',
    title: 'Frontend Engineer',
    source: 'Careers page (crawled) · Pune',
    description:
      'Build our Angular and TypeScript product UI with the design team. Some Node on the backend. Hybrid, Pune office.',
    expMin: 2,
    expMax: 4,
  },
];

/** The watchlist demo's rows — one per real state the Watchlist page renders. */
export type DemoStatus = 'watching' | 'checking' | 'paused' | 'issue' | 'cooldown';

export interface DemoCompany {
  initial: string;
  name: string;
  board: string;
  status: DemoStatus;
  crawled?: boolean;
  /** Minutes since the last check; null = not applicable. */
  ago: number | null;
  /** A proposed move after the board started failing (BoardRedetector). */
  movedTo?: string;
  found?: number;
  flash?: boolean;
}

export const DEMO_WATCHLIST: readonly DemoCompany[] = [
  { initial: 'A', name: 'Company A', board: 'Ashby', status: 'watching', ago: 4 },
  { initial: 'B', name: 'Company B', board: 'Workday', status: 'watching', ago: 17 },
  {
    initial: 'C',
    name: 'Company C',
    board: 'Careers page',
    status: 'watching',
    crawled: true,
    ago: 11,
  },
  {
    initial: 'D',
    name: 'Company D',
    board: 'Greenhouse',
    status: 'issue',
    ago: 9,
    movedTo: 'SmartRecruiters',
  },
  { initial: 'E', name: 'Company E', board: 'Lever', status: 'paused', ago: null },
];
