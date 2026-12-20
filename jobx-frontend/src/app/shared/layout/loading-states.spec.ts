import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { errorInterceptor } from '../../core/interceptors/error.interceptor';
import { CatalogStore } from '../../core/services/catalog.store';
import { FilterProfileStore } from '../../core/services/filter-profile.store';
import { UiStore } from '../../core/services/ui.store';
import { WatchlistStore } from '../../core/services/watchlist.store';
import { FeedStore } from '../../features/dashboard/feed.store';
import { MatchFeed } from '../feed/match-feed';
import { SearchPreferencesCard } from '../rail/search-preferences-card';
import { WatchlistHealthCard } from '../rail/watchlist-health-card';
import { AppShell } from './app-shell';

const API = 'http://localhost:8080';
const DOWN = { status: 503, statusText: 'Service Unavailable' };
const DOWN_BODY = { status: 503, code: 'unavailable', detail: 'Down' };
const PROFILE = {
  id: 'p1',
  keywords: ['java'],
  excludeWords: [],
  expMin: null,
  expMax: null,
  cities: [],
  workModes: [],
  updatedAt: '2026-12-01T00:00:00Z',
};

/** docs/ui-audit.md H8: not-loaded and failed must never read as real, empty data. */
describe('loading and error states', () => {
  let http: HttpTestingController;
  const text = (f: ComponentFixture<unknown>) => {
    f.detectChanges();
    return (f.nativeElement as HTMLElement).textContent ?? '';
  };

  beforeEach(() => {
    // jsdom has none; the shell's theme button needs it.
    vi.stubGlobal('matchMedia', () => ({ matches: false, addEventListener: () => undefined }));
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([errorInterceptor])),
        provideHttpClientTesting(),
        provideRouter([]),
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    http.verify();
  });

  it('health card claims nothing until the watchlist answers, and recovers on retry', () => {
    const fixture = TestBed.createComponent(WatchlistHealthCard);
    TestBed.inject(WatchlistStore).load();
    expect(text(fixture)).toContain('Loading your watchlist');
    expect(text(fixture)).not.toContain('Healthy');

    http.expectOne(`${API}/watchlist`).flush(DOWN_BODY, DOWN);
    expect(text(fixture)).toContain("Couldn't load your watchlist");
    expect(text(fixture)).not.toContain('Healthy');

    (fixture.nativeElement as HTMLElement).querySelector('button')!.click();
    http.expectOne(`${API}/watchlist`).flush([]);
    expect(text(fixture)).toContain('not watching any boards yet');
  });

  it('preferences card does not report "No keywords set" while loading or after a failure', () => {
    const fixture = TestBed.createComponent(SearchPreferencesCard);
    const store = TestBed.inject(FilterProfileStore);
    store.load();
    expect(text(fixture)).toContain('Loading your preferences');
    expect(text(fixture)).not.toContain('No keywords');
    expect(text(fixture)).not.toContain('Edit');

    http.expectOne(`${API}/profile/filter`).flush(DOWN_BODY, DOWN);
    expect(store.known()).toBe(false);
    expect(text(fixture)).toContain("Couldn't load your preferences");
    expect(text(fixture)).not.toContain('No keywords');
  });

  it('a 404 profile is a known answer: onboarding, not an error', () => {
    const store = TestBed.inject(FilterProfileStore);
    store.load();
    http
      .expectOne(`${API}/profile/filter`)
      .flush({ status: 404, code: 'not_found', detail: 'None' }, { status: 404, statusText: 'x' });
    expect(store.known()).toBe(true);
    expect(store.needsOnboarding()).toBe(true);
  });

  it('never opens the preferences form on an unknown profile (saving would wipe it)', () => {
    const fixture = TestBed.createComponent(AppShell);
    const root = fixture.nativeElement as HTMLElement;
    http.expectOne(`${API}/matches`).flush([]);
    http.expectOne(`${API}/watchlist`).flush([]);
    http.expectOne(`${API}/companies/catalog`).flush({ curated: true, companies: [] });
    http.expectOne(`${API}/profile/filter`).flush(DOWN_BODY, DOWN);

    TestBed.inject(UiStore).openPreferences();
    expect(text(fixture)).toContain("can't be edited right now");
    expect(root.querySelector('#pf-keywords')).toBeNull();

    root.querySelector<HTMLButtonElement>('.modal-foot .btn-primary')!.click();
    http.expectOne(`${API}/profile/filter`).flush(PROFILE);
    fixture.detectChanges();
    expect(root.querySelector<HTMLTextAreaElement>('#pf-keywords')!.value).toBe('java');
  });

  it('an empty feed does not blame the keywords when the profile failed to load', () => {
    const fixture = TestBed.createComponent(MatchFeed);
    TestBed.inject(FeedStore).load();
    TestBed.inject(WatchlistStore).load();
    TestBed.inject(FilterProfileStore).load();
    http.expectOne(`${API}/matches`).flush([]);
    http.expectOne(`${API}/watchlist`).flush([{ id: 'w1', companyId: 'c1', companyName: 'Acme' }]);
    expect(text(fixture)).not.toContain('Widen your keywords');

    http.expectOne(`${API}/profile/filter`).flush(DOWN_BODY, DOWN);
    expect(text(fixture)).toContain("couldn't load your watchlist or preferences");
    expect(text(fixture)).not.toContain('Widen your keywords');
  });

  it('the add-company label does not change when the curated catalog arrives', () => {
    const catalog = TestBed.inject(CatalogStore);
    catalog.load();
    expect(catalog.addLabel()).toBe('Choose companies');
    http.expectOne(`${API}/companies/catalog`).flush({ curated: true, companies: [] });
    expect(catalog.addLabel()).toBe('Choose companies');
  });
});
