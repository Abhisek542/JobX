import { Injectable, computed, inject, signal } from '@angular/core';
import { WatchlistApi } from '../api/watchlist.api';
import { CatalogCompany } from '../models/watchlist.model';

/**
 * The featured-company list and the curated (beta) flag, from
 * GET /companies/catalog. The backend flag is the single source of truth:
 * nothing in the frontend decides the mode on its own.
 *
 * `curated` is false until the first load answers. If the load fails it stays
 * false; the backend still enforces the gates, so the worst case is the old modal
 * answering 403. While that first load is in flight the entry points use
 * `showCurated`, which assumes the beta list, so the button doesn't change its
 * label under the user and an early click lands on the chooser's loading state.
 */
@Injectable({ providedIn: 'root' })
export class CatalogStore {
  private readonly api = inject(WatchlistApi);

  private readonly curatedSignal = signal(false);
  private readonly companiesSignal = signal<CatalogCompany[]>([]);
  private readonly loadedSignal = signal(false);
  private readonly loadingSignal = signal(false);
  private epoch = 0;

  readonly curated = this.curatedSignal.asReadonly();
  readonly companies = this.companiesSignal.asReadonly();
  readonly loaded = this.loadedSignal.asReadonly();
  readonly loading = this.loadingSignal.asReadonly();

  /** What the add-company entry points should present right now. */
  readonly showCurated = computed(
    () => this.curatedSignal() || (this.loadingSignal() && !this.loadedSignal()),
  );

  /** "Choose companies" during the beta, "Add company" otherwise. */
  addLabel(): string {
    return this.showCurated() ? 'Choose companies' : 'Add company';
  }

  load(options: { force?: boolean } = {}): void {
    if (this.loadingSignal()) return;
    if (this.loadedSignal() && !options.force) return;

    this.loadingSignal.set(true);
    const epoch = this.epoch;
    this.api.catalog().subscribe({
      next: (response) => {
        if (epoch !== this.epoch) return;
        this.curatedSignal.set(response.curated);
        this.companiesSignal.set(response.companies);
        this.loadedSignal.set(true);
        this.loadingSignal.set(false);
      },
      error: () => {
        if (epoch !== this.epoch) return;
        this.loadingSignal.set(false);
      },
    });
  }

  /** Back to a fresh boot. Called by AuthStore.clear() on sign-out. */
  reset(): void {
    this.epoch++;
    this.curatedSignal.set(false);
    this.companiesSignal.set([]);
    this.loadedSignal.set(false);
    this.loadingSignal.set(false);
  }
}
