import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { errorInterceptor } from '../../core/interceptors/error.interceptor';
import { CatalogCompany, WatchedCompanyResponse } from '../../core/models/watchlist.model';
import { CatalogStore } from '../../core/services/catalog.store';
import { ToastService } from '../../core/services/toast.service';
import { WatchlistStore } from '../../core/services/watchlist.store';
import { ChooseCompaniesModal, filterCatalog } from './choose-companies-modal';

const API = 'http://localhost:8080';

const catalog: CatalogCompany[] = [
  {
    companyId: 'c-atlan',
    companyName: 'Atlan',
    atsPlatform: 'ASHBY',
    boardToken: 'atlan',
    alreadyWatched: false,
  },
  {
    companyId: 'c-groww',
    companyName: 'Groww',
    atsPlatform: 'GREENHOUSE',
    boardToken: 'groww',
    alreadyWatched: true,
  },
  {
    companyId: 'c-notion',
    companyName: 'Notion',
    atsPlatform: 'ASHBY',
    boardToken: 'notion',
    alreadyWatched: false,
  },
  {
    companyId: 'c-apna',
    companyName: 'Apna',
    atsPlatform: 'WORKABLE',
    boardToken: 'apna',
    alreadyWatched: false,
  },
];

function watch(company: CatalogCompany, lastFetchStatus: 'SUCCESS' | null): WatchedCompanyResponse {
  return {
    id: `w-${company.companyId}`,
    companyId: company.companyId,
    companyName: company.companyName,
    atsPlatform: company.atsPlatform,
    boardToken: company.boardToken,
    status: 'ACTIVE',
    lastFetchedAt: null,
    lastFetchStatus,
    createdAt: new Date().toISOString(),
    movedTo: null,
  };
}

describe('filterCatalog', () => {
  it('shows everything for a blank query', () => {
    expect(filterCatalog(catalog, '  ')).toHaveLength(4);
  });

  it('matches the name case-insensitively', () => {
    expect(filterCatalog(catalog, 'NOT').map((c) => c.companyName)).toEqual(['Notion']);
  });

  it('matches the platform label', () => {
    expect(filterCatalog(catalog, 'ashby').map((c) => c.companyName)).toEqual(['Atlan', 'Notion']);
  });
});

describe('ChooseCompaniesModal', () => {
  let http: HttpTestingController;
  let modal: ChooseCompaniesModal;
  // Protected members, reached through a loose view for the test.
  let view: any;
  let closed: number;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([errorInterceptor])),
        provideHttpClientTesting(),
        provideRouter([{ path: 'login', children: [] }]),
      ],
    });
    http = TestBed.inject(HttpTestingController);
    modal = TestBed.runInInjectionContext(() => new ChooseCompaniesModal());
    view = modal;
    closed = 0;
    modal.closed.subscribe(() => closed++);
    http.expectOne(`${API}/companies/catalog`).flush({ curated: true, companies: catalog });
  });

  afterEach(() => http.verify());

  function pick(name: string) {
    view.toggle(catalog.find((c) => c.companyName === name)!);
  }

  it('loads the curated list', () => {
    expect(TestBed.inject(CatalogStore).curated()).toBe(true);
    expect(view.visible()).toHaveLength(4);
  });

  it('filters the grid', () => {
    view.query.set('gro');
    expect(view.visible().map((c: CatalogCompany) => c.companyName)).toEqual(['Groww']);
  });

  it('marks watched companies and refuses to select them', () => {
    const groww = catalog[1];
    expect(view.isWatching(groww)).toBe(true);
    view.toggle(groww);
    expect(view.selected().size).toBe(0);

    pick('Atlan');
    expect(view.selected().has('c-atlan')).toBe(true);
    expect(view.watchLabel()).toBe('Watch 1 company');
    pick('Atlan');
    expect(view.selected().size).toBe(0);
  });

  it('uses the live watchlist once it has loaded', () => {
    const watchlist = TestBed.inject(WatchlistStore);
    watchlist.load();
    http.expectOne(`${API}/watchlist`).flush([watch(catalog[3], 'SUCCESS')]);

    expect(view.isWatching(catalog[3])).toBe(true); // Apna: on the watchlist
    expect(view.isWatching(catalog[1])).toBe(false); // Groww: unwatched since
  });

  it('adds one after another, keeps going past a failure, and keeps the failure selected', async () => {
    const toasts = TestBed.inject(ToastService);
    pick('Atlan');
    pick('Notion');
    pick('Apna');

    const done = view.watchSelected();

    // Sequential: exactly one add is in flight at a time, in list order.
    const first = http.expectOne(`${API}/watchlist`);
    expect(first.request.body).toEqual({
      companyName: 'Atlan',
      atsPlatform: 'ASHBY',
      boardToken: 'atlan',
    });
    first.flush(watch(catalog[0], null));
    await Promise.resolve();
    http.expectOne(`${API}/matches`).flush([]); // the add's feed reload

    await settle();
    const second = http.expectOne(`${API}/watchlist`);
    expect(second.request.body.boardToken).toBe('notion');
    second.flush(
      { status: 502, code: 'bad_gateway', detail: 'boom' },
      { status: 502, statusText: 'Bad Gateway' },
    );

    await settle();
    const third = http.expectOne(`${API}/watchlist`);
    expect(third.request.body.boardToken).toBe('apna');
    third.flush(watch(catalog[3], 'SUCCESS'));
    await settle();
    http.expectOne(`${API}/matches`).flush([]);

    await done;

    // Atlan was never fetched, so it gets a first check; Apna doesn't.
    http.expectOne(`${API}/watchlist/w-c-atlan/fetch`).flush({
      companyId: 'w-c-atlan',
      companyName: 'Atlan',
      checkedAt: new Date().toISOString(),
      newJobs: 0,
      newMatches: 0,
    });

    const messages = toasts.toasts().map((t) => t.message);
    expect(messages).toContain('Watching 2 new companies · matches will appear in your feed');
    expect(messages.some((m) => m.includes("Couldn't add Notion"))).toBe(true);
    expect([...view.selected()]).toEqual(['c-notion']);
    expect(closed).toBe(0);
  });

  it('closes when every add succeeds', async () => {
    pick('Apna');
    const done = view.watchSelected();
    http.expectOne(`${API}/watchlist`).flush(watch(catalog[3], 'SUCCESS'));
    await settle();
    http.expectOne(`${API}/matches`).flush([]);
    await done;
    expect(closed).toBe(1);
  });

  it('sends a company request as a NAME-mode unsupported report', () => {
    view.request.set('  Zoho  ');
    view.sendRequest();
    const req = http.expectOne(`${API}/watchlist/unsupported`);
    expect(req.request.body).toEqual({ query: 'Zoho', platformHint: null, mode: 'NAME' });
    req.flush(null, { status: 204, statusText: 'No Content' });
    expect(view.request()).toBe('');
    expect(
      TestBed.inject(ToastService)
        .toasts()
        .map((t) => t.message),
    ).toContain("Thanks — we'll look at adding Zoho");
  });
});

/** Let the awaited add resolve and the loop send its next request. */
async function settle() {
  for (let i = 0; i < 5; i++) await Promise.resolve();
}
