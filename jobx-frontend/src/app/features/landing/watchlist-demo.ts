import { ChangeDetectionStrategy, Component, DestroyRef, inject, signal } from '@angular/core';
import { Icon } from '../../shared/ui/icon';
import { DEMO_WATCHLIST, DemoCompany } from './landing-data';

/**
 * Sample watchlist, one row per state the real Watchlist page renders:
 * healthy, crawled careers page, a failing board with a "moved" proposal,
 * paused. "Check now" mirrors the real per-company button — including the
 * cooldown that follows it — and "Switch" mirrors accepting a move proposal.
 * Nothing here talks to the backend.
 */
@Component({
  selector: 'app-lp-watchlist',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [Icon],
  template: `
    <div class="lp-wl-rows">
      @for (w of rows(); track w.name; let i = $index) {
        <div class="lp-wrow" [class.flash]="w.flash">
          <span class="lp-ini">{{ w.initial }}</span>
          <span class="lp-who">
            <b>{{ w.name }}</b>
            <small>
              @if (w.crawled) {
                <span
                  class="lp-crawled"
                  title="Read from the company's careers page. Details may be incomplete."
                  >Crawled</span
                >
              }
              {{ sub(w) }}
            </small>
          </span>
          @if (w.status === 'issue' && w.movedTo) {
            <button class="lp-switch" type="button" (click)="switchBoard(i)">Switch</button>
          } @else {
            <span class="lp-pill" [class]="w.found ? 'new' : w.status">{{ pill(w) }}</span>
          }
          @if (w.status !== 'paused' && w.status !== 'issue') {
            <button
              class="lp-rowbtn"
              type="button"
              [disabled]="w.status !== 'watching'"
              [attr.aria-label]="'Check ' + w.name + ' now'"
              (click)="checkNow(i)"
            >
              <app-icon name="refresh" size="sm" [class.lp-spin]="w.status === 'checking'" />
            </button>
          }
        </div>
      }
    </div>
  `,
})
export class WatchlistDemo {
  protected readonly rows = signal<DemoCompany[]>(DEMO_WATCHLIST.map((w) => ({ ...w })));
  private readonly timers = new Set<ReturnType<typeof setTimeout>>();

  constructor() {
    // Age the "checked N min ago" lines in real time.
    const ageing = setInterval(
      () =>
        this.rows.update((rs) =>
          rs.map((w) => (w.ago != null && w.status !== 'paused' ? { ...w, ago: w.ago + 1 } : w)),
        ),
      60_000,
    );
    inject(DestroyRef).onDestroy(() => {
      clearInterval(ageing);
      this.timers.forEach(clearTimeout);
    });
  }

  protected sub(w: DemoCompany): string {
    switch (w.status) {
      case 'paused':
        return `${w.board} · paused`;
      case 'checking':
        return `${w.board} · checking…`;
      case 'issue':
        return `Refresh issue · moved to ${w.movedTo}?`;
      default: {
        const when = w.ago === 0 ? 'just now' : `${w.ago} min ago`;
        return `${w.board} · ${when}`;
      }
    }
  }

  protected pill(w: DemoCompany): string {
    if (w.found) return `+${w.found} NEW`;
    return {
      watching: 'WATCHING',
      checking: 'CHECKING',
      paused: 'PAUSED',
      issue: 'ISSUE',
      cooldown: 'CHECKED',
    }[w.status];
  }

  protected checkNow(i: number): void {
    this.patch(i, { status: 'checking', found: 0 });
    this.later(
      () => {
        const found = Math.random() < 0.45 ? 1 + Math.floor(Math.random() * 2) : 0;
        this.patch(i, { status: 'cooldown', ago: 0, found, flash: true });
        this.later(() => this.patch(i, { flash: false }), 900);
        // The real button rests for MANUAL_COOLDOWN_MIN; the demo shortens it to a few seconds.
        this.later(() => this.patch(i, { status: 'watching' }), 4000);
      },
      900 + Math.random() * 900,
    );
  }

  protected switchBoard(i: number): void {
    const w = this.rows()[i];
    this.patch(i, { board: w.movedTo ?? w.board, movedTo: undefined, status: 'checking' });
    this.later(() => this.patch(i, { status: 'watching', ago: 0, found: 2, flash: true }), 1100);
    this.later(() => this.patch(i, { flash: false }), 2000);
  }

  private patch(i: number, change: Partial<DemoCompany>): void {
    this.rows.update((rs) => rs.map((w, j) => (j === i ? { ...w, ...change } : w)));
  }

  /** A timeout that forgets itself once fired, so the pending set never grows. */
  private later(fn: () => void, ms: number): void {
    const id = setTimeout(() => {
      this.timers.delete(id);
      fn();
    }, ms);
    this.timers.add(id);
  }
}
