import {
  AtsPlatform,
  MovedTo,
  PLATFORM_LABEL,
  WatchedCompanyResponse,
} from '../models/watchlist.model';
import { relTime } from './time';

export type StatusDot = 'ok' | 'warn' | 'bad' | 'idle';

export interface CompanyStatusLine {
  dot: StatusDot;
  text: string;
  /** Renders the line in the error colour. */
  bad: boolean;
  /** Only ACTIVE companies can be checked — 409 otherwise (uiux_plan.md §8). */
  canCheck: boolean;
}

/**
 * The per-company status line in the watchlist-health panel. Ported from the
 * mockup's renderWatchlist(), with one deliberate wording correction.
 *
 * CORRECTION vs the mockup: it renders a FAILED board as
 * "Refresh issue · last worked {lastFetchedAt}". Against the real backend that
 * is false — FetchScheduler.recordFailure() stamps `lastFetchedAt` on the
 * *failed* attempt too (so the manual-fetch cooldown also applies to failures).
 * So `lastFetchedAt` is the last ATTEMPT, not the last success, and the app says
 * "last tried". `lastFetchError` is deliberately not exposed by the API, so
 * there is nothing more specific we could honestly show.
 */
export function companyStatusLine(
  company: WatchedCompanyResponse,
  now: number = Date.now(),
): CompanyStatusLine {
  if (company.status === 'UNSUPPORTED') {
    return { dot: 'idle', text: "JobX can't read this board", bad: false, canCheck: false };
  }
  if (company.status === 'PAUSED') {
    return { dot: 'idle', text: 'Paused', bad: false, canCheck: false };
  }
  if (company.lastFetchStatus === 'FAILED') {
    return {
      dot: 'bad',
      text: `Refresh issue · last tried ${relTime(company.lastFetchedAt, now)}`,
      bad: true,
      canCheck: true,
    };
  }
  if (company.lastFetchStatus === null) {
    return { dot: 'warn', text: 'Waiting for first check', bad: false, canCheck: true };
  }
  return {
    dot: 'ok',
    text: `Checked ${relTime(company.lastFetchedAt, now)}`,
    bad: false,
    canCheck: true,
  };
}

/**
 * How a board's token reads on a watchlist row. A crawled (CUSTOM) board's
 * token is a whole careers URL; the host (plus path when there is one) is what
 * identifies it at a glance. Every other token is shown as is.
 */
export function boardTokenLabel(platform: AtsPlatform, token: string): string {
  if (platform !== 'CUSTOM') {
    return token;
  }
  try {
    const url = new URL(token);
    const path = url.pathname === '/' ? '' : url.pathname;
    return url.host.replace(/^www\./, '') + path;
  } catch {
    return token;
  }
}

/**
 * The "they moved" banner on a watchlist row (add-company-improvements PR D).
 * The backend only proposes; this copy must read as a question the user
 * answers, never as something Jobx already did.
 */
export function moveBannerCopy(company: WatchedCompanyResponse, moved: MovedTo): string {
  if (moved.atsPlatform === 'CUSTOM') {
    // They left their ATS for an in-house page that the crawler can read.
    return `${company.companyName} seems to have moved to their own careers page. Switch this watch to read it directly? Crawled, so some roles may be missed.`;
  }
  if (moved.reason === 'NATIVE_AVAILABLE') {
    return `${company.companyName}'s careers page now uses ${PLATFORM_LABEL[moved.atsPlatform]}. Switch to the direct feed for more complete data?`;
  }
  return `${company.companyName} seems to have moved to ${PLATFORM_LABEL[moved.atsPlatform]}. Switch this watch to their new board?`;
}
