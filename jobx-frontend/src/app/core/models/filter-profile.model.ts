/** Mirrors com.jobx.dto.FilterProfileResponse / FilterProfileRequest.
 *  There is no `roles` field — keywords are the whole thing
 *  (frontend_constraints.md §9). */
export interface FilterProfileResponse {
  id: string;
  keywords: string[];
  excludeWords: string[];
  expMin: number | null;
  expMax: number | null;
  /** ISO-3166 alpha-2 codes ("IN"). Empty = no country constraint (backend V16). */
  countries: string[];
  /** Canonical lower-case city names ("bengaluru"). Empty = any city. */
  cities: string[];
  workModes: WorkMode[];
  updatedAt: string;
  /** Present only on a PUT response: what the rescore did. */
  rescore?: RescoreSummary;
}

export type WorkMode = 'REMOTE' | 'HYBRID' | 'ONSITE';

/**
 * DONE: the feed was rescored before the response, with counts.
 * QUEUED: the feed is large and is being rescored in the background; poll
 * GET /profile/filter/rescore until it reports IDLE.
 */
export interface RescoreSummary {
  state: 'DONE' | 'QUEUED';
  created: number | null;
  updated: number | null;
  removed: number | null;
}

export interface RescoreStatus {
  state: 'IDLE' | 'QUEUED' | 'RUNNING';
  created: number | null;
  updated: number | null;
  removed: number | null;
  lastCompletedAt: string | null;
}

export interface FilterProfileRequest {
  keywords: string[];
  excludeWords: string[];
  expMin: number | null;
  expMax: number | null;
  /** Country names or codes; the backend normalizes ("India" → "IN") and 400s an unknown one. */
  countries?: string[];
  cities?: string[];
  workModes?: WorkMode[];
}
