import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  output,
  signal,
} from '@angular/core';
import { WatchlistApi } from '../../core/api/watchlist.api';
import { AppError } from '../../core/models/api-error.model';
import {
  CatalogCompany,
  PLATFORM_LABEL,
  WatchedCompanyResponse,
} from '../../core/models/watchlist.model';
import { CatalogStore } from '../../core/services/catalog.store';
import { ToastService } from '../../core/services/toast.service';
import { WatchlistStore } from '../../core/services/watchlist.store';
import { CompanyLogo } from '../ui/company-logo';
import { Icon } from '../ui/icon';
import { OverlayShell } from './overlay-shell';

/**
 * Beta "Choose companies" (beta-company-list.md step 9). Replaces the
 * add-company modal while jobx.catalog.curated is on: users pick from the
 * hand-checked featured list instead of adding their own boards.
 *
 * Picking is an ordinary POST /watchlist per company, through
 * WatchlistStore.add(), one after another, so each add keeps its feed reload
 * and a failure on one never stops the rest. Unwatching stays on the
 * Watchlist page, which warns that the user's matches go with it.
 */
@Component({
  selector: 'app-choose-companies-modal',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [CompanyLogo, Icon, OverlayShell],
  template: `
    <app-overlay label="Choose companies" [wide]="true" (closed)="close()">
      <div class="modal-head">
        <div>
          <h3>Choose companies</h3>
          <p>Every company here has been checked by hand. More are added every week.</p>
        </div>
        <button class="x-btn" type="button" aria-label="Close" (click)="close()">
          <app-icon name="x" />
        </button>
      </div>

      <div class="modal-body">
        <div class="field">
          <label for="cc-filter">Filter</label>
          <input
            id="cc-filter"
            type="search"
            placeholder="Search the list"
            autocomplete="off"
            [value]="query()"
            (input)="query.set($any($event.target).value)"
          />
        </div>

        @if (!catalog.loaded() && catalog.loading()) {
          <p class="cc-empty">Loading companies…</p>
        } @else if (visible().length === 0) {
          <p class="cc-empty">
            @if (query().trim()) {
              No company on the list matches “{{ query().trim() }}”.
            } @else {
              The list is empty right now.
            }
          </p>
        } @else {
          <ul class="cc-grid" role="list">
            @for (company of visible(); track company.companyId) {
              @let watching = isWatching(company);
              @let picked = selected().has(company.companyId);
              <li>
                <button
                  type="button"
                  class="cc-card"
                  [class.picked]="picked"
                  [class.watching]="watching"
                  [disabled]="watching || saving()"
                  [attr.aria-pressed]="watching ? null : picked"
                  (click)="toggle(company)"
                >
                  <app-company-logo [companyName]="company.companyName" [size]="34" />
                  <span class="cc-text">
                    <span class="cc-name">{{ company.companyName }}</span>
                    <span class="cc-sub">
                      <span class="cc-meta">{{ platformLabel(company) }}</span>
                      @if (watching) {
                        <span class="cc-tag">Watching</span>
                      }
                    </span>
                  </span>
                  @if (picked && !watching) {
                    <span class="cc-check"><app-icon name="check" size="xs" /></span>
                  }
                </button>
              </li>
            }
          </ul>
        }

        <div class="cc-request">
          <label for="cc-request">Can't find your company? Request it</label>
          <div class="cc-request-row">
            <input
              id="cc-request"
              type="text"
              maxlength="200"
              placeholder="Company name"
              [value]="request()"
              (input)="request.set($any($event.target).value)"
              (keydown.enter)="sendRequest()"
            />
            <button
              class="btn btn-outline btn-sm"
              type="button"
              [disabled]="!request().trim() || requesting()"
              (click)="sendRequest()"
            >
              Request
            </button>
          </div>
        </div>
      </div>

      <div class="modal-foot">
        <button class="btn btn-ghost" type="button" (click)="close()">Cancel</button>
        <button
          class="btn btn-primary"
          type="button"
          [disabled]="selected().size === 0 || saving()"
          (click)="watchSelected()"
        >
          {{ saving() ? 'Adding…' : watchLabel() }}
        </button>
      </div>
    </app-overlay>
  `,
})
export class ChooseCompaniesModal {
  protected readonly catalog = inject(CatalogStore);
  private readonly watchlist = inject(WatchlistStore);
  private readonly api = inject(WatchlistApi);
  private readonly toasts = inject(ToastService);

  readonly closed = output<void>();

  protected readonly query = signal('');
  protected readonly selected = signal<ReadonlySet<string>>(new Set());
  protected readonly saving = signal(false);
  protected readonly request = signal('');
  protected readonly requesting = signal(false);

  protected readonly visible = computed(() =>
    filterCatalog(this.catalog.companies(), this.query()),
  );

  protected readonly watchLabel = computed(() => {
    const n = this.selected().size;
    return n === 0 ? 'Watch companies' : `Watch ${n} compan${n === 1 ? 'y' : 'ies'}`;
  });

  constructor() {
    // Fresh alreadyWatched flags and any company featured since the last load.
    this.catalog.load({ force: true });
  }

  /**
   * The watchlist store is the live answer (it changes as the user adds and
   * removes); the catalog's flag covers the moment before it has loaded.
   */
  protected isWatching(company: CatalogCompany): boolean {
    if (this.watchlist.byCompanyId().has(company.companyId)) return true;
    return !this.watchlist.loaded() && company.alreadyWatched;
  }

  protected platformLabel(company: CatalogCompany): string {
    return PLATFORM_LABEL[company.atsPlatform] ?? company.atsPlatform;
  }

  protected toggle(company: CatalogCompany): void {
    if (this.isWatching(company)) return;
    this.selected.update((set) => {
      const next = new Set(set);
      if (next.has(company.companyId)) next.delete(company.companyId);
      else next.add(company.companyId);
      return next;
    });
  }

  protected close(): void {
    this.closed.emit();
  }

  protected async watchSelected(): Promise<void> {
    const picks = this.catalog
      .companies()
      .filter((c) => this.selected().has(c.companyId) && !this.isWatching(c));
    if (!picks.length || this.saving()) return;

    this.saving.set(true);
    const added: WatchedCompanyResponse[] = [];
    const failed: string[] = [];
    for (const company of picks) {
      try {
        added.push(
          await this.watchlist.add({
            companyName: company.companyName,
            atsPlatform: company.atsPlatform,
            boardToken: company.boardToken,
          }),
        );
      } catch (error) {
        // 409 means it is already on the watchlist (another tab): that's fine.
        if ((error as AppError).status !== 409) failed.push(company.companyName);
      }
    }
    this.saving.set(false);

    // A featured board nobody watched yet has never been fetched; its first
    // scheduled cycle can be 30 minutes away. Boards others watch were just
    // backfilled by the add, so they need nothing.
    for (const company of added) {
      if (company.lastFetchStatus === null) {
        this.watchlist.checkNow(company, { quietWhenNothingNew: true });
      }
    }

    if (added.length) {
      this.toasts.ok(
        `Watching ${added.length} new compan${added.length === 1 ? 'y' : 'ies'} · matches will appear in your feed`,
      );
    }
    if (failed.length) {
      this.toasts.error(`Couldn't add ${failed.join(', ')} — try again in a moment`);
      // Keep only the failures selected, so a retry is one click.
      const failedIds = new Set(
        picks.filter((c) => failed.includes(c.companyName)).map((c) => c.companyId),
      );
      this.selected.set(failedIds);
      return;
    }
    this.closed.emit();
  }

  protected sendRequest(): void {
    const query = this.request().trim();
    if (!query || this.requesting()) return;
    this.requesting.set(true);
    this.api.reportUnsupported({ query, platformHint: null, mode: 'NAME' }).subscribe({
      next: () => {
        this.requesting.set(false);
        this.request.set('');
        this.toasts.ok(`Thanks — we'll look at adding ${query}`);
      },
      error: (error: AppError) => {
        this.requesting.set(false);
        this.toasts.error(error.detail);
      },
    });
  }
}

/** Case-insensitive match on the name or platform label; blank shows all. */
export function filterCatalog(companies: CatalogCompany[], query: string): CatalogCompany[] {
  const q = query.trim().toLowerCase();
  if (!q) return companies;
  return companies.filter(
    (c) =>
      c.companyName.toLowerCase().includes(q) ||
      (PLATFORM_LABEL[c.atsPlatform] ?? '').toLowerCase().includes(q),
  );
}
