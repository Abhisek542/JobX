import { describe, expect, it } from 'vitest';
import { googleButtonWidth } from './google-identity.service';

describe('googleButtonWidth', () => {
  it('fills the host, so the button lines up with the card text', () => {
    expect(googleButtonWidth(258)).toBe(258); // 320px phone
    expect(googleButtonWidth(378)).toBe(378); // desktop card
    expect(googleButtonWidth(313.6)).toBe(314);
  });

  it("stays inside Google's 200–400px range", () => {
    expect(googleButtonWidth(150)).toBe(200);
    expect(googleButtonWidth(900)).toBe(400);
  });

  it('falls back to a sensible width when the host is not laid out yet', () => {
    expect(googleButtonWidth(0)).toBe(320);
  });
});
