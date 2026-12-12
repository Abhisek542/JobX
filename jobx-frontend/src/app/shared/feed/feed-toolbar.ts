import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';
import { GroupOrder, SortMode, StatusFilter } from '../../features/dashboard/feed-logic';
import { Icon } from '../ui/icon';

interface Pill {
  key: StatusFilter;
  label: string;
}

/** "Saved" is the SEEN status — the backend has no SAVED (frontend_constraints §1). */
const PILLS: Pill[] = [
  { key: 'ALL', label: 'All' },
  { key: 'NEW', label: 'New' },
  { key: 'SEEN', label: 'Saved' },
  { key: 'APPLIED', label: 'Applied' },
  { key: 'DISMISSED', label: 'Dismissed' },
];

/**
 * Status pills, the List / By company toggle and the sort menu. The search box
 * that used to sit here now lives in the top bar (ActionBar with search=true)
 * and drives the same FeedStore query.
 */
@Component({
  selector: 'app-feed-toolbar',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [Icon],
  template: `
    <div class="toolbar">
      <div class="filter-row">
        <div class="pills" role="tablist" aria-label="Filter matches by status">
          @for (pill of pills; track pill.key) {
            <button
              type="button"
              role="tab"
              class="pill"
              [class.active]="status() === pill.key"
              [attr.aria-selected]="status() === pill.key"
              (click)="statusChange.emit(pill.key)"
            >
              {{ pill.label }}
              <span class="n">{{ countsKnown() ? counts()[pill.key] : '–' }}</span>
            </button>
          }
        </div>

        <!--
          Grouping is a view mode, not a status filter, so it sits outside the
          pill tablist and composes with whichever pill is active — including
          Dismissed, where the groups fill with archive rows.
        -->
        <div class="view-toggle" role="group" aria-label="Feed layout">
          <button
            type="button"
            [class.active]="!grouped()"
            [attr.aria-pressed]="!grouped()"
            title="List"
            (click)="groupedChange.emit(false)"
          >
            <app-icon name="list" size="xs" />
            <span class="lbl">List</span>
          </button>
          <button
            type="button"
            [class.active]="grouped()"
            [attr.aria-pressed]="grouped()"
            title="By company"
            (click)="groupedChange.emit(true)"
          >
            <app-icon name="layers" size="xs" />
            <span class="lbl">By company</span>
          </button>
        </div>

        @if (grouped()) {
          <!--
            In grouped mode the dropdown orders the GROUPS. A-Z lives here and
            only here: alphabetical was useless for interleaving cards, but it
            is the natural way to find one company among a screen of headers.
          -->
          <div class="sort-wrap">
            <span class="sort-label" aria-hidden="true">Companies by</span>
            <select
              class="sort"
              aria-label="Order companies"
              [value]="groupOrder()"
              (change)="groupOrderChange.emit($any($event.target).value)"
            >
              <option value="score">Best match</option>
              <option value="newest">Newest</option>
              <option value="name">A–Z</option>
            </select>
            <app-icon name="chevron-down" size="sm" />
          </div>
        } @else {
          <div class="sort-wrap">
            <span class="sort-label" aria-hidden="true">Sort by</span>
            <select
              class="sort"
              aria-label="Sort matches"
              [value]="sort()"
              (change)="sortChange.emit($any($event.target).value)"
            >
              <option value="score">Best match</option>
              <option value="newest">Newest</option>
            </select>
            <app-icon name="chevron-down" size="sm" />
          </div>
        }
      </div>
    </div>
  `,
})
export class FeedToolbar {
  readonly status = input<StatusFilter>('ALL');
  readonly sort = input<SortMode>('score');
  readonly grouped = input(false);
  readonly groupOrder = input<GroupOrder>('score');
  /** Counts describe the whole feed, never the current page (uiux_plan.md §4). */
  readonly counts = input.required<Record<StatusFilter, number>>();
  /** False until the feed has loaded: a 0 then would be a guess, so show a dash. */
  readonly countsKnown = input(true);

  readonly statusChange = output<StatusFilter>();
  readonly sortChange = output<SortMode>();
  readonly groupedChange = output<boolean>();
  readonly groupOrderChange = output<GroupOrder>();

  protected readonly pills = PILLS;
}
