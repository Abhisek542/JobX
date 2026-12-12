import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

/**
 * Placeholder lines for a panel whose data hasn't arrived. Shown instead of the
 * panel's empty state: "nothing here" is a claim, and before the response lands
 * the app doesn't know it (uiux_plan.md §7).
 */
@Component({
  selector: 'app-skeleton-lines',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="skel-lines" role="status">
      <span class="sr-only">{{ label() }}</span>
      @for (row of lines(); track row) {
        <span class="skel-line" aria-hidden="true"></span>
      }
    </div>
  `,
})
export class SkeletonLines {
  readonly label = input.required<string>();
  readonly rows = input(3);

  protected readonly lines = computed(() => Array.from({ length: this.rows() }, (_, i) => i));
}
