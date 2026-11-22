/**
 * Display helpers for the location fields added in backend V16. The backend
 * stores ISO-3166 alpha-2 codes ("IN") and canonical lower-case city names
 * ("bengaluru"); these turn them back into words without a hand-kept table.
 */

const regionNames = (() => {
  try {
    return new Intl.DisplayNames(['en'], { type: 'region' });
  } catch {
    return null;
  }
})();

/** "IN" → "India". Falls back to the code itself. */
export function countryLabel(code: string): string {
  if (!/^[A-Za-z]{2}$/.test(code)) return code;
  try {
    return regionNames?.of(code.toUpperCase()) ?? code;
  } catch {
    return code;
  }
}

/** "navi mumbai" → "Navi Mumbai". */
export function cityLabel(city: string): string {
  return city.replace(/\b\p{L}/gu, (c) => c.toUpperCase());
}

const WORK_MODE_LABEL: Record<string, string> = {
  REMOTE: 'Remote',
  HYBRID: 'Hybrid',
  ONSITE: 'On-site',
};

/** One-line summary for the rail: "India · Bengaluru · Remote, Hybrid", or null when unconstrained. */
export function locationSummary(p: {
  countries?: string[] | null;
  cities?: string[] | null;
  workModes?: string[] | null;
}): string | null {
  const parts = [
    (p.countries ?? []).map(countryLabel).join(', '),
    (p.cities ?? []).map(cityLabel).join(', '),
    (p.workModes ?? []).map((m) => WORK_MODE_LABEL[m] ?? m).join(', '),
  ].filter(Boolean);
  return parts.length ? parts.join(' · ') : null;
}

export function workModeLabel(mode: string | null | undefined): string | null {
  return mode && mode !== 'UNKNOWN' ? (WORK_MODE_LABEL[mode] ?? null) : null;
}
