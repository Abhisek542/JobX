import { Injectable, computed, signal } from '@angular/core';
import { readStorage, writeStorage } from '../util/storage';

const COLLAPSED_KEY = 'jobx-nav-collapsed';
/** Must match the breakpoint in _layout.scss where the sidebar becomes a slide-in menu. */
const NARROW = '(max-width: 900px)';

/**
 * Chrome-level UI state: which global overlay is open, and the sidebar's
 * collapsed/mobile state. Lives here so the sidebar, the action bar and the
 * rail panels can all raise the same two modals without prop-drilling.
 */
@Injectable({ providedIn: 'root' })
export class UiStore {
  readonly addCompanyOpen = signal(false);
  readonly preferencesOpen = signal(false);
  readonly navCollapsed = signal(readStorage(COLLAPSED_KEY) === '1');
  readonly mobileNavOpen = signal(false);

  private readonly narrow = signal(false);
  /** The slide-in menu always shows its labels; the saved preference is desktop-only. */
  readonly collapsed = computed(() => this.navCollapsed() && !this.narrow());

  constructor() {
    if (typeof matchMedia !== 'function') return;
    const query = matchMedia(NARROW);
    this.narrow.set(query.matches);
    query.addEventListener('change', (event) => {
      this.narrow.set(event.matches);
      if (!event.matches) this.closeMobileNav();
    });
  }

  openAddCompany(): void {
    this.mobileNavOpen.set(false);
    this.addCompanyOpen.set(true);
  }

  closeAddCompany(): void {
    this.addCompanyOpen.set(false);
  }

  openPreferences(): void {
    this.mobileNavOpen.set(false);
    this.preferencesOpen.set(true);
  }

  closePreferences(): void {
    this.preferencesOpen.set(false);
  }

  /**
   * Closes every overlay on sign-out. `navCollapsed` is a device preference,
   * persisted like the theme, so it deliberately survives.
   */
  reset(): void {
    this.addCompanyOpen.set(false);
    this.preferencesOpen.set(false);
    this.mobileNavOpen.set(false);
  }

  toggleNavCollapsed(): void {
    const next = !this.navCollapsed();
    this.navCollapsed.set(next);
    writeStorage(COLLAPSED_KEY, next ? '1' : '0');
  }

  toggleMobileNav(): void {
    this.mobileNavOpen.update((open) => !open);
  }

  closeMobileNav(): void {
    this.mobileNavOpen.set(false);
  }
}
