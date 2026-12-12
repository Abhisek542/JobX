import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { MovedTo, WatchedCompanyResponse, PLATFORM_LABEL } from '../../core/models/watchlist.model';
import { CatalogStore } from '../../core/services/catalog.store';
import { UiStore } from '../../core/services/ui.store';
import { WatchlistStore } from '../../core/services/watchlist.store';
import {
  boardTokenLabel,
  companyStatusLine,
  moveBannerCopy,
} from '../../core/util/watchlist-status';
import { ActionBar } from '../../shared/layout/action-bar';
import { CompanyLogo } from '../../shared/ui/company-logo';
import { EmptyState } from '../../shared/ui/empty-state';
import { Icon } from '../../shared/ui/icon';
import { SkeletonLines } from '../../shared/ui/skeleton-lines';

/**
 * Watchlist management — the full version of the rail's health panel.
 *
 * Every state from uiux_plan.md §8 is reachable here: never checked, refresh
 * issue, paused, unsupported board. "Check now" is only offered where the
 * backend would accept it (ACTIVE only — anything else is a 409).
 */
@Component({
  selector: 'app-watchlist-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [ActionBar, CompanyLogo, EmptyState, Icon, SkeletonLines],
  template: `
    <main class="main">
      <app-action-bar
        title="Watchlist"
        subtitle="Jobx reads each company's own ATS board directly — no scraping, no aggregators."
      />

      @if (store.error(); as error) {
        <app-empty-state icon="alert" tone="bad" heading="Couldn't load your watchlist" [body]="error.detail">
          <button class="btn btn-primary" type="button" (click)="store.load({ force: true })">
            Try again
          </button>
        </app-empty-state>
      } @else if (!store.loaded()) {
        <section class="page-section">
          <h2>Watched boards</h2>
          <app-skeleton-lines label="Loading your watchlist" [rows]="6" />
        </section>
      } @else if (store.isEmpty()) {
        <app-empty-state
          icon="star"
          heading="Add your first company"
          body="Nothing is watched yet. Add a company and Jobx polls its careers board every 30 minutes, scoring each new posting against your keywords."
        >
          <button class="btn btn-primary" type="button" (click)="ui.openAddCompany()">
            {{ catalog.addLabel() }}
          </button>
        </app-empty-state>
      } @else {
        <div class="stat-strip">
          <div class="stat good">
            <span class="ico"><app-icon name="check-circle" /></span>
            <div class="v">{{ health().healthy }}</div>
            <div class="l">checking fine</div>
          </div>
          <div class="stat" [class.bad]="health().failing > 0">
            <span class="ico"><app-icon name="alert" /></span>
            <div class="v">{{ health().failing }}</div>
            <div class="l">refresh issue</div>
          </div>
          <div class="stat" [class.warn]="health().pending > 0">
            <span class="ico"><app-icon name="clock" /></span>
            <div class="v">{{ health().pending }}</div>
            <div class="l">awaiting first check</div>
          </div>
          <div class="stat">
            <span class="ico"><app-icon name="pause" /></span>
            <div class="v">{{ health().paused + health().unsupported }}</div>
            <div class="l">paused or unsupported</div>
          </div>
        </div>

        <section class="page-section">
          <h2>Watched boards</h2>
          <p class="lede">
            Counts above are computed here from each board's real last-check status — the API
            returns no health value of its own.
          </p>

          <div class="wl-list">
            @for (company of companies(); track company.id) {
              <div class="wl-row">
                <app-company-logo [companyName]="company.companyName" [size]="40" />
                <div class="wl-id">
                  <div class="nm">
                    <span class="status-dot" [class]="'status-dot ' + line(company).dot"></span>
                    {{ company.companyName }}
                    @if (company.status === 'PAUSED') {
                      <span class="tag tag-seen">Paused</span>
                    }
                    @if (company.status === 'UNSUPPORTED') {
                      <span class="tag tag-dismissed">Unsupported</span>
                    }
                  </div>
                  <div class="sub">
                    <span>{{ platform(company) }}</span>
                    <code [title]="company.boardToken">{{ boardLabel(company) }}</code>
                    <span class="dot"></span>
                    <span [class.bad]="line(company).bad">{{ line(company).text }}</span>
                  </div>
                </div>

                @if (confirmingId() === company.id) {
                  <div class="wl-confirm">
                    <span>Remove {{ company.companyName }} and its matches?</span>
                    <button class="btn btn-ghost btn-sm" type="button" (click)="confirmingId.set(null)">
                      Cancel
                    </button>
                    <button class="btn btn-danger btn-sm" type="button" (click)="remove(company)">
                      Remove
                    </button>
                  </div>
                } @else {
                  <div class="wl-actions">
                    @if (line(company).canCheck) {
                      <button
                        class="btn btn-ghost btn-sm"
                        type="button"
                        [disabled]="store.isChecking(company.id)"
                        (click)="store.checkNow(company)"
                      >
                        <app-icon name="refresh" size="xs" />
                        {{ store.isChecking(company.id) ? 'Checking…' : 'Check now' }}
                      </button>
                    }
                    @if (company.status === 'ACTIVE') {
                      <button
                        class="btn btn-ghost btn-sm"
                        type="button"
                        (click)="store.updateStatus(company.id, 'PAUSED')"
                      >
                        <app-icon name="pause" size="xs" />
                        Pause
                      </button>
                    }
                    @if (company.status === 'PAUSED') {
                      <button
                        class="btn btn-ghost btn-sm"
                        type="button"
                        (click)="store.updateStatus(company.id, 'ACTIVE')"
                      >
                        <app-icon name="play" size="xs" />
                        Resume
                      </button>
                    }
                    <button
                      class="btn btn-ghost btn-sm"
                      type="button"
                      aria-label="Remove company"
                      (click)="confirmingId.set(company.id)"
                    >
                      <app-icon name="trash" size="xs" />
                    </button>
                  </div>
                }

                <!-- Curated beta: a moved featured board is fixed by a migration, not a click. -->
                @if (!catalog.curated() && store.visibleMove(company); as moved) {
                  <div class="wl-move" role="status">
                    <app-icon name="info" size="sm" />
                    <span class="txt">
                      {{ moveCopy(company, moved) }}
                      @if (moved.boardUrl) {
                        <a [href]="moved.boardUrl" target="_blank" rel="noopener noreferrer">
                          See the board
                        </a>
                      }
                    </span>
                    <button
                      class="btn btn-ghost btn-sm"
                      type="button"
                      [disabled]="store.moving().has(company.id)"
                      (click)="store.dismissMove(company)"
                    >
                      Dismiss
                    </button>
                    <button
                      class="btn btn-primary btn-sm"
                      type="button"
                      [disabled]="store.moving().has(company.id)"
                      (click)="store.move(company)"
                    >
                      {{ store.moving().has(company.id) ? 'Switching…' : 'Switch' }}
                    </button>
                  </div>
                }
              </div>
            }
          </div>
        </section>

        <div class="note">
          <app-icon name="info" size="sm" />
          <div>
            A board marked <b>Refresh issue</b> means the last attempt failed — Jobx keeps retrying
            on the normal cycle. Boards on platforms Jobx can't read yet (Rippling or BambooHR, for
            now) are marked <b>unsupported</b> instead of pretending to watch them.
          </div>
        </div>
      }
    </main>
  `,
})
export class WatchlistPage {
  protected readonly store = inject(WatchlistStore);
  protected readonly ui = inject(UiStore);
  protected readonly catalog = inject(CatalogStore);

  protected readonly confirmingId = signal<string | null>(null);
  protected readonly health = this.store.health;
  protected readonly companies = computed(() => this.store.ordered());

  protected line(company: WatchedCompanyResponse) {
    return companyStatusLine(company);
  }

  protected moveCopy(company: WatchedCompanyResponse, moved: MovedTo): string {
    return moveBannerCopy(company, moved);
  }

  protected platform(company: WatchedCompanyResponse): string {
    return PLATFORM_LABEL[company.atsPlatform];
  }

  protected boardLabel(company: WatchedCompanyResponse): string {
    return boardTokenLabel(company.atsPlatform, company.boardToken);
  }

  protected remove(company: WatchedCompanyResponse): void {
    this.confirmingId.set(null);
    this.store.remove(company);
  }
}
