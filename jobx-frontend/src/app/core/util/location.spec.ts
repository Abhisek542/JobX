import { describe, expect, it } from 'vitest';
import { cityLabel, locationSummary, workModeLabel } from './location';

describe('location display helpers', () => {
  it('title-cases a canonical city', () => {
    expect(cityLabel('navi mumbai')).toBe('Navi Mumbai');
  });

  it('summarises a profile, or says nothing when unconstrained', () => {
    expect(
      locationSummary({
        cities: ['bengaluru'],
        workModes: ['REMOTE', 'HYBRID'],
      }),
    ).toBe('Bengaluru · Remote, Hybrid');
    expect(locationSummary({ cities: [], workModes: [] })).toBeNull();
  });

  it('never labels UNKNOWN as a work mode', () => {
    expect(workModeLabel('UNKNOWN')).toBeNull();
    expect(workModeLabel('ONSITE')).toBe('On-site');
  });
});
