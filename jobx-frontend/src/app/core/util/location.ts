/**
 * Display helpers for the location fields added in backend V16. The backend
 * stores canonical lower-case city names ("bengaluru"); these turn them back
 * into words without a hand-kept table.
 */

/** "navi mumbai" → "Navi Mumbai". */
export function cityLabel(city: string): string {
  return city.replace(/\b\p{L}/gu, (c) => c.toUpperCase());
}

const WORK_MODE_LABEL: Record<string, string> = {
  REMOTE: 'Remote',
  HYBRID: 'Hybrid',
  ONSITE: 'On-site',
};

/**
 * One-line summary of a profile's narrowing within India: "Bengaluru · Remote,
 * Hybrid", or null when it sets none. Jobx is India-only (backend V17), so
 * there is no country part.
 */
export function locationSummary(p: {
  cities?: string[] | null;
  workModes?: string[] | null;
}): string | null {
  const parts = [
    (p.cities ?? []).map(cityLabel).join(', '),
    (p.workModes ?? []).map((m) => WORK_MODE_LABEL[m] ?? m).join(', '),
  ].filter(Boolean);
  return parts.length ? parts.join(' · ') : null;
}

export function workModeLabel(mode: string | null | undefined): string | null {
  return mode && mode !== 'UNKNOWN' ? (WORK_MODE_LABEL[mode] ?? null) : null;
}
