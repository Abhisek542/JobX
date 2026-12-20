import { ChangeDetectionStrategy, Component, computed, inject, output } from '@angular/core';
import { FilterProfileStore } from '../../core/services/filter-profile.store';
import { Icon } from '../ui/icon';
import { SkeletonLines } from '../ui/skeleton-lines';

/**
 * Rail panel 1 of 2 (change #1, uiux_plan.md §0).
 *
 * Shows the three rules that ARE the matching engine, with the same wording the
 * mockup used: keywords are OR, an exclude word drops the role on a title hit,
 * experience only nudges the score. There is no "Roles" row — the API has no
 * such field (frontend_constraints.md §9).
 */
@Component({
  selector: 'app-search-preferences-card',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [Icon, SkeletonLines],
  template: `
    <section class="panel">
      <div class="panel-head">
        <h3>Search preferences</h3>
        @if (store.known()) {
          <button class="link" type="button" (click)="edit.emit()">Edit</button>
        }
      </div>

      <div class="panel-body">
        @if (!store.known()) {
          @if (store.error() && !store.loading()) {
            <p class="panel-empty">Couldn't load your preferences.</p>
            <button
              class="btn btn-outline btn-sm"
              type="button"
              (click)="store.load({ force: true })"
            >
              Try again
            </button>
          } @else {
            <app-skeleton-lines label="Loading your preferences" [rows]="4" />
          }
        } @else if (store.needsOnboarding()) {
          <p class="panel-empty">
            No keywords yet — JobX can't score anything until you set at least one.
          </p>
          <button class="btn btn-outline btn-sm" type="button" (click)="edit.emit()">
            <app-icon name="plus" size="xs" />
            Set your keywords
          </button>
        } @else {
          <button class="pref" type="button" (click)="edit.emit()">
            <app-icon name="tag" size="sm" />
            <span class="pref-text">
              <span class="lb">Keywords · any one can match</span>
              <span class="vl">{{ keywords() }}</span>
            </span>
            <app-icon name="chevron-right" size="xs" />
          </button>

          <button class="pref" type="button" (click)="edit.emit()">
            <app-icon name="x-circle" size="sm" />
            <span class="pref-text">
              <span class="lb">Exclude words · drops on a title hit, −20 in the description</span>
              <span class="vl" [class.exclude]="store.excludeWords().length">{{ excludeWords() }}</span>
            </span>
            <app-icon name="chevron-right" size="xs" />
          </button>

          <button class="pref" type="button" (click)="edit.emit()">
            <app-icon name="clock" size="sm" />
            <span class="pref-text">
              <span class="lb">Experience · nudges the score, never filters</span>
              <span class="vl">{{ store.experienceLabel() }}</span>
            </span>
            <app-icon name="chevron-right" size="xs" />
          </button>

          <button class="pref" type="button" (click)="edit.emit()">
            <app-icon name="sliders" size="sm" />
            <span class="pref-text">
              <span class="lb">Location · JobX tracks roles in India only</span>
              <span class="vl">{{ store.locationLabel() }}</span>
            </span>
            <app-icon name="chevron-right" size="xs" />
          </button>
          @if (store.rescoring()) {
            <p class="fine" style="margin:8px 4px 0">Rescoring your feed in the background…</p>
          }
        }
      </div>
    </section>
  `,
})
export class SearchPreferencesCard {
  protected readonly store = inject(FilterProfileStore);
  readonly edit = output<void>();

  protected readonly keywords = computed(() =>
    this.store.keywords().length ? this.store.keywords().join(', ') : 'No keywords set',
  );
  protected readonly excludeWords = computed(() =>
    this.store.excludeWords().length ? this.store.excludeWords().join(', ') : 'None',
  );
}
