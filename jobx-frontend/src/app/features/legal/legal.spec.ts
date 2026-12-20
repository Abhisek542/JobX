import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, provideRouter } from '@angular/router';
import { describe, expect, it } from 'vitest';
import { routes } from '../../app.routes';
import { ThemeService } from '../../core/services/theme.service';
import { CONTACT_EMAIL, LEGAL_DOCS, textRuns } from './legal-content';
import { LegalPage } from './legal.page';

describe('textRuns', () => {
  it('splits **bold** runs without producing HTML', () => {
    expect(textRuns('a **b** c')).toEqual([
      { text: 'a ', bold: false },
      { text: 'b', bold: true },
      { text: ' c', bold: false },
    ]);
    expect(textRuns('<b>x</b>')).toEqual([{ text: '<b>x</b>', bold: false }]);
  });
});

describe('legal routes', () => {
  // Google's OAuth consent screen links to these; a guard would break verification.
  it.each(['privacy', 'terms'])('/%s is public', (path) => {
    const route = routes.find((r) => r.path === path)!;
    expect(route).toBeDefined();
    expect(route.canActivate ?? []).toHaveLength(0);
    expect(route.canMatch ?? []).toHaveLength(0);
    expect(route.data?.['doc']).toBe(path);
  });
});

describe('LegalPage', () => {
  function render(doc: 'privacy' | 'terms') {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]),
        { provide: ActivatedRoute, useValue: { snapshot: { data: { doc } } } },
        // jsdom has no matchMedia, which the real ThemeService reads.
        { provide: ThemeService, useValue: { isDark: () => false, toggle: () => undefined } },
      ],
    });
    const fixture = TestBed.createComponent(LegalPage);
    fixture.detectChanges();
    return fixture.nativeElement as HTMLElement;
  }

  it.each(['privacy', 'terms'] as const)('renders every section of %s', (doc) => {
    const root = render(doc);
    expect(root.querySelector('h1')!.textContent).toBe(LEGAL_DOCS[doc].title);
    const headings = [...root.querySelectorAll('section h2')].map((h) => h.textContent);
    expect(headings).toEqual(LEGAL_DOCS[doc].sections.map((s) => s.heading));
    expect(root.querySelectorAll('.legal-toc li')).toHaveLength(LEGAL_DOCS[doc].sections.length);
    expect(root.querySelector('.legal-foot a[href^="mailto:"]')!.textContent).toBe(CONTACT_EMAIL);
  });

  it('privacy names the Google Limited Use commitment and the stored browser keys', () => {
    const text = render('privacy').textContent!;
    expect(text).toContain('Google API Services User Data Policy');
    expect(text).toContain('Limited Use');
    for (const key of ['jobx-session', 'jobx-theme', 'jobx-nav-collapsed']) {
      expect(text).toContain(key);
    }
  });
});
