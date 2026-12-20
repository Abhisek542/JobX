import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FilterProfileStore } from '../../core/services/filter-profile.store';
import { UiStore } from '../../core/services/ui.store';
import { FilterProfileModal } from '../overlays/filter-profile-modal';
import { AppShell } from './app-shell';

const API = 'http://localhost:8080';
const PROFILE = {
  id: 'p1',
  keywords: ['java'],
  excludeWords: [],
  expMin: null,
  expMax: null,
  cities: [],
  workModes: ['REMOTE', 'HYBRID'],
  updatedAt: '2026-12-01T00:00:00Z',
};

const root = (f: ComponentFixture<unknown>) => f.nativeElement as HTMLElement;
const press = (key: string) =>
  document.dispatchEvent(new KeyboardEvent('keydown', { key, cancelable: true }));

beforeEach(() => {
  localStorage.clear();
  TestBed.configureTestingModule({
    providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])],
  });
});

afterEach(() => {
  vi.unstubAllGlobals();
  localStorage.clear();
});

/** docs/ui-audit.md M7, M8, M11. */
describe('navigation', () => {
  function stubWidth(narrow: boolean) {
    let listener: (e: { matches: boolean }) => void = () => undefined;
    vi.stubGlobal('matchMedia', (query: string) => ({
      matches: query.includes('max-width') && narrow,
      addEventListener: (_: string, fn: typeof listener) => (listener = fn),
    }));
    return (matches: boolean) => listener({ matches });
  }

  it('the menu button announces its state, and Escape closes the menu', () => {
    stubWidth(true);
    const fixture = TestBed.createComponent(AppShell);
    fixture.detectChanges();
    const button = root(fixture).querySelector<HTMLButtonElement>('.nav-toggle')!;
    expect(button.getAttribute('aria-expanded')).toBe('false');

    button.click();
    fixture.detectChanges();
    expect(button.getAttribute('aria-expanded')).toBe('true');

    press('Escape');
    fixture.detectChanges();
    expect(button.getAttribute('aria-expanded')).toBe('false');
  });

  it('ignores the collapsed preference on narrow screens without losing it', () => {
    const resize = stubWidth(true);
    localStorage.setItem('jobx-nav-collapsed', '1');
    const ui = TestBed.inject(UiStore);
    expect(ui.collapsed()).toBe(false);

    ui.toggleMobileNav();
    resize(false);
    expect(ui.collapsed()).toBe(true);
    expect(ui.mobileNavOpen()).toBe(false);
  });

  it('names every sidebar link when collapsed to icons', () => {
    stubWidth(false);
    localStorage.setItem('jobx-nav-collapsed', '1');
    const fixture = TestBed.createComponent(AppShell);
    fixture.detectChanges();
    const links = [...root(fixture).querySelectorAll('.nav-item')];
    expect(links.map((a) => a.getAttribute('aria-label'))).toEqual([
      'Dashboard',
      'Matches',
      'Watchlist',
      'Profile',
    ]);
    expect(links.every((a) => a.getAttribute('title'))).toBe(true);
  });
});

/** docs/ui-audit.md M13. */
describe('search preferences: unsaved edits', () => {
  function open() {
    TestBed.inject(FilterProfileStore).load();
    TestBed.inject(HttpTestingController).expectOne(`${API}/profile/filter`).flush(PROFILE);
    const fixture = TestBed.createComponent(FilterProfileModal);
    const closed = vi.fn();
    fixture.componentInstance.closed.subscribe(closed);
    fixture.detectChanges();
    const type = (value: string) => {
      const field = root(fixture).querySelector<HTMLTextAreaElement>('#pf-keywords')!;
      field.value = value;
      field.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    const backdrop = () => {
      root(fixture)
        .querySelector('.scrim')!
        .dispatchEvent(new MouseEvent('mousedown', { bubbles: true }));
      fixture.detectChanges();
    };
    return { fixture, closed, type, backdrop };
  }

  it('closes straight away when nothing changed, or the edit was undone', () => {
    const { closed, type, backdrop } = open();
    type('java, go');
    type('java');
    backdrop();
    expect(closed).toHaveBeenCalledTimes(1);
  });

  it('asks before an outside click or Escape drops edits', () => {
    const { fixture, closed, type, backdrop } = open();
    type('java, go');
    backdrop();
    expect(closed).not.toHaveBeenCalled();
    expect(root(fixture).textContent).toContain('Discard your changes?');

    root(fixture).querySelector<HTMLButtonElement>('.keep-editing')!.click();
    fixture.detectChanges();
    expect(root(fixture).querySelector<HTMLTextAreaElement>('#pf-keywords')!.value).toBe(
      'java, go',
    );

    press('Escape');
    fixture.detectChanges();
    expect(closed).not.toHaveBeenCalled();
    root(fixture).querySelector<HTMLButtonElement>('.modal-foot .btn-danger')!.click();
    expect(closed).toHaveBeenCalledTimes(1);
  });
});
