import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  Injector,
  afterNextRender,
  inject,
} from '@angular/core';
import { Router, RouterOutlet } from '@angular/router';
import { AuthStore } from '../../core/services/auth.store';
import { CatalogStore } from '../../core/services/catalog.store';
import { FilterProfileStore } from '../../core/services/filter-profile.store';
import { ThemeService } from '../../core/services/theme.service';
import { UiStore } from '../../core/services/ui.store';
import { WatchlistStore } from '../../core/services/watchlist.store';
import { FeedStore } from '../../features/dashboard/feed.store';
import { AddCompanyModal } from '../overlays/add-company-modal';
import { ChooseCompaniesModal } from '../overlays/choose-companies-modal';
import { FilterProfileModal } from '../overlays/filter-profile-modal';
import { OverlayShell } from '../overlays/overlay-shell';
import { Icon } from '../ui/icon';
import { SkeletonLines } from '../ui/skeleton-lines';
import { ActionBar } from './action-bar';
import { Sidebar } from './sidebar';

/**
 * The authenticated shell: sidebar · routed content · (optional) rail.
 *
 * The routed page's host is transparent (styles/_layout.scss), so its <main> and
 * <aside class="rail"> become direct children of this grid — that is what keeps the three-column
 * layout working across routes. The rail column is `auto`-sized, so a route
 * that renders no rail simply has no third column.
 *
 * The two global overlays live here rather than in a page, because the sidebar,
 * the action bar and the rail panels all raise them.
 */
@Component({
  selector: 'app-shell',
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: { '(document:keydown)': 'onKeydown($event)' },
  imports: [
    AddCompanyModal,
    ChooseCompaniesModal,
    FilterProfileModal,
    Icon,
    OverlayShell,
    RouterOutlet,
    Sidebar,
    SkeletonLines,
  ],
  template: `
    <div class="app" [class.nav-collapsed]="ui.collapsed()">
      <app-sidebar
        [collapsed]="ui.collapsed()"
        [mobileOpen]="ui.mobileNavOpen()"
        (toggleCollapse)="ui.toggleNavCollapsed()"
        (addCompany)="addCompanyFromNav()"
        (signOut)="signOut()"
        (navigated)="closeNav()"
      />

      <div class="nav-scrim" [class.open]="ui.mobileNavOpen()" (click)="closeNav()"></div>

      <header class="mobile-bar">
        <button
          class="btn btn-ghost btn-icon nav-toggle"
          type="button"
          aria-label="Open navigation"
          aria-controls="app-nav"
          [attr.aria-expanded]="ui.mobileNavOpen()"
          (click)="openNav()"
        >
          <app-icon name="menu" />
        </button>
        <div class="brand"><span>Job<span class="x">X</span></span></div>
        <!-- These two replace the page's own copies in <app-action-bar>, which
             _layout.scss hides at this width, so the feed starts a row higher. -->
        <button
          class="btn btn-ghost btn-icon"
          type="button"
          [attr.aria-label]="theme.isDark() ? 'Switch to light theme' : 'Switch to dark theme'"
          (click)="theme.toggle()"
        >
          <app-icon [name]="theme.isDark() ? 'sun' : 'moon'" />
        </button>
        <button
          class="btn btn-primary btn-icon"
          type="button"
          [attr.aria-label]="catalog.addLabel()"
          (click)="ui.openAddCompany()"
        >
          <app-icon name="plus" size="sm" />
        </button>
      </header>

      <router-outlet />
    </div>

    @if (ui.addCompanyOpen()) {
      <!-- Beta: the curated list. The open add-company flow stays, behind the flag. -->
      @if (catalog.showCurated()) {
        <app-choose-companies-modal (closed)="ui.closeAddCompany()" />
      } @else {
        <app-add-company-modal (closed)="ui.closeAddCompany()" />
      }
    }
    @if (ui.preferencesOpen()) {
      @if (profile.known()) {
        <app-filter-profile-modal (closed)="ui.closePreferences()" />
      } @else {
        <!-- Never open the form on an unknown profile: saving it would replace
             the user's real keywords with blanks. -->
        <app-overlay label="Search preferences" (closed)="ui.closePreferences()">
          <div class="modal-head">
            <h3>Search preferences</h3>
            <button
              class="x-btn"
              type="button"
              aria-label="Close"
              (click)="ui.closePreferences()"
            >
              <app-icon name="x" />
            </button>
          </div>
          <div class="modal-body">
            @if (profile.loading()) {
              <app-skeleton-lines label="Loading your preferences" [rows]="4" />
            } @else {
              <p class="panel-empty" role="alert">
                Couldn't load your preferences, so they can't be edited right now.
              </p>
            }
          </div>
          <div class="modal-foot">
            <button class="btn btn-ghost" type="button" (click)="ui.closePreferences()">
              Close
            </button>
            <button
              class="btn btn-primary"
              type="button"
              [disabled]="profile.loading()"
              (click)="profile.load({ force: true })"
            >
              Try again
            </button>
          </div>
        </app-overlay>
      }
    }
  `,
})
export class AppShell {
  protected readonly ui = inject(UiStore);
  protected readonly theme = inject(ThemeService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly injector = inject(Injector);
  private readonly auth = inject(AuthStore);
  private readonly router = inject(Router);
  private readonly feed = inject(FeedStore);
  private readonly watchlist = inject(WatchlistStore);
  protected readonly profile = inject(FilterProfileStore);
  protected readonly catalog = inject(CatalogStore);

  constructor() {
    // One load per session; individual actions force-refresh when they change data.
    this.feed.load();
    this.watchlist.load();
    this.profile.load();
    this.catalog.load();
  }

  /* The slide-in menu is modal while open: focus moves in, Tab stays in, Escape
     closes, and focus goes back to the button. (Scroll lock: _layout.scss.) */

  protected openNav(): void {
    this.ui.toggleMobileNav();
    afterNextRender(() => this.navControls()[0]?.focus({ preventScroll: true }), {
      injector: this.injector,
    });
  }

  protected closeNav(): void {
    if (!this.ui.mobileNavOpen()) return;
    this.ui.closeMobileNav();
    this.host.nativeElement.querySelector<HTMLElement>('.nav-toggle')?.focus();
  }

  protected addCompanyFromNav(): void {
    // Close first: the overlay remembers what had focus and returns to it, and a
    // control inside the closed menu can't take focus back.
    this.closeNav();
    this.ui.openAddCompany();
  }

  protected onKeydown(event: KeyboardEvent): void {
    if (!this.ui.mobileNavOpen()) return;
    if (event.key === 'Escape') {
      event.preventDefault();
      this.closeNav();
      return;
    }
    if (event.key !== 'Tab') return;

    const items = this.navControls();
    const index = items.indexOf(document.activeElement as HTMLElement);
    const leaving = event.shiftKey ? index <= 0 : index === -1 || index === items.length - 1;
    if (!leaving) return;
    event.preventDefault();
    items[event.shiftKey ? items.length - 1 : 0]?.focus();
  }

  private navControls(): HTMLElement[] {
    return Array.from(
      this.host.nativeElement.querySelectorAll<HTMLElement>('.sidebar a[href], .sidebar button'),
    ).filter((el) => el.getClientRects().length > 0);
  }

  protected signOut(): void {
    this.auth.signOut();
    void this.router.navigate(['/']);
  }
}
