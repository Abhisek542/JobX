import { describe, expect, it } from 'vitest';
import { cityLabel, countryLabel, locationSummary, workModeLabel } from './location';

describe('location display helpers', () => {
  it('names a country code and leaves anything else alone', () => {
    expect(countryLabel('IN')).toBe('India');
    expect(countryLabel('India')).toBe('India');
  });

  it('title-cases a canonical city', () => {
    expect(cityLabel('navi mumbai')).toBe('Navi Mumbai');
  });

  it('summarises a profile, or says nothing when unconstrained', () => {
    expect(
      locationSummary({
        countries: ['IN'],
        cities: ['bengaluru'],
        workModes: ['REMOTE', 'HYBRID'],
      }),
    ).toBe('India · Bengaluru · Remote, Hybrid');
    expect(locationSummary({ countries: [], cities: [], workModes: [] })).toBeNull();
  });

  it('never labels UNKNOWN as a work mode', () => {
    expect(workModeLabel('UNKNOWN')).toBeNull();
    expect(workModeLabel('ONSITE')).toBe('On-site');
  });
});
