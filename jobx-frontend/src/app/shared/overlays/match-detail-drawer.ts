import { ChangeDetectionStrategy, Component, computed, input, output } from '@angular/core';
import {
  CRAWLED_TOOLTIP,
  isCrawled,
  MatchResponse,
  MatchStatus,
} from '../../core/models/match.model';
import { absoluteTime, relTime } from '../../core/util/time';
import { band, explainMatch, jobLabels } from '../../features/dashboard/feed-logic';
import { workModeLabel } from '../../core/util/location';
import { CompanyLogo } from '../ui/company-logo';
import { Icon } from '../ui/icon';
import { OverlayShell } from './overlay-shell';

const STATUS_LABEL: Record<MatchStatus, string> = {
  NEW: 'New',
  SEEN: 'Saved',
  APPLIED: 'Applied',
  DISMISSED: 'Dismissed',
};

/**
 * "View details" (uiux_plan.md §7).
 *
 * Built ONLY from MatchResponse fields plus the real applyUrl, and it says so:
 * there is no GET /matches/{id}, and the list DTO carries no description or
 * employer posting date. Location and the score explanation come from the
 * backend since scoring v2 (V16). Opening this drawer does NOT mutate status
 * — SEEN means "the user chose to keep this" (uiux_plan.md §3).
 */
@Component({
  selector: 'app-match-detail-drawer',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [CompanyLogo, Icon, OverlayShell],
  template: `
    <app-overlay variant="drawer" [label]="match().jobTitle" (closed)="closed.emit()">
      <div class="drawer-head">
        <app-company-logo [companyName]="match().companyName" [size]="46" />
        <div style="flex:1;min-width:0">
          <h3>{{ match().jobTitle }}</h3>
          <div class="company">{{ match().companyName }}</div>
          @if (labels(); as l) {
            <div class="company">{{ l }}</div>
          }
          @if (crawled()) {
            <span
              class="tag tag-crawled"
              style="display:inline-block;margin-top:6px"
              [title]="crawledTooltip"
            >
              Crawled
            </span>
          }
        </div>
        <button class="x-btn" type="button" aria-label="Close" (click)="closed.emit()">
          <app-icon name="x" />
        </button>
      </div>

      <div class="drawer-body">
        <div class="dsec">
          <h4>Match score</h4>
          <div class="score-line">
            <span class="n">{{ match().score }}%</span>
            <span class="b" [style.color]="scoreBand().color">{{ scoreBand().label }}</span>
          </div>
          <div class="score-bar">
            <i [style.width.%]="match().score" [style.background]="scoreBand().color"></i>
          </div>
          @if (match().stale) {
            <div class="fine" style="color:var(--warn)">
              This score is a snapshot — it was computed before your preferences or the posting
              last changed, so it may not match what you'd get today.
            </div>
          }
        </div>

        <div class="dsec">
          <h4>Why this score</h4>
          @if (why(); as lines) {
            @for (line of lines; track $index) {
              <div class="kv">
                <span>{{ line.label }}</span>
                <b
                  [style.color]="
                    line.tone === 'ok' ? 'var(--good)' : line.tone === 'bad' ? 'var(--bad)' : null
                  "
                  [style.opacity]="line.tone === 'dim' ? 0.7 : null"
                  >{{ line.value }}</b
                >
              </div>
            }
          } @else {
            <div class="fine">
              Scored before explanations were recorded. Up to 70 points from keywords, up to 30
              from experience.
            </div>
          }
        </div>

        <div class="dsec">
          <h4>Matched keywords</h4>
          @if (match().matchedKeywords.length) {
            <div class="skills">
              @for (keyword of match().matchedKeywords; track keyword) {
                <span class="skill">{{ keyword }}</span>
              }
            </div>
          } @else {
            <div class="fine">No keywords recorded on this match.</div>
          }
        </div>

        <div class="dsec">
          <h4>Details</h4>
          <div class="kv"><span>Status</span><b>{{ statusLabel() }}</b></div>
          <div class="kv">
            <span>Location</span><b>{{ locationText() }}</b>
          </div>
          <div class="kv">
            <span>Found by Jobx</span><b [title]="absolute()">{{ found() }}</b>
          </div>
          <div class="kv"><span>Match ID</span><b class="mono">{{ match().id }}</b></div>
        </div>

        <div class="note">
          <app-icon name="info" size="sm" />
          <div>
            The full description and the employer's own posting date aren't shown here —
            <code>GET /matches</code> doesn't return them and there is no detail endpoint yet. The
            apply link opens the real posting.
          </div>
        </div>
      </div>

      <div class="drawer-foot">
        <button
          class="btn btn-ghost"
          type="button"
          style="flex:1"
          [disabled]="isApplied()"
          (click)="statusChange.emit('APPLIED')"
        >
          {{ isApplied() ? 'Applied ✓' : 'Mark applied' }}
        </button>
        <a
          class="btn btn-primary"
          style="flex:1;text-decoration:none"
          [href]="match().applyUrl"
          target="_blank"
          rel="noopener"
          (click)="openPosting.emit()"
        >
          Open posting
          <app-icon name="external-link" size="xs" />
        </a>
      </div>
    </app-overlay>
  `,
})
export class MatchDetailDrawer {
  readonly match = input.required<MatchResponse>();

  readonly closed = output<void>();
  readonly statusChange = output<MatchStatus>();
  readonly openPosting = output<void>();

  protected readonly scoreBand = computed(() => band(this.match().score));
  protected readonly labels = computed(() => jobLabels(this.match()));
  /** Read off the company's careers page by the crawler (backend PR E). */
  protected readonly crawled = computed(() => isCrawled(this.match()));
  protected readonly crawledTooltip = CRAWLED_TOOLTIP;
  protected readonly statusLabel = computed(() => STATUS_LABEL[this.match().status]);
  protected readonly found = computed(() => relTime(this.match().createdAt));
  protected readonly absolute = computed(() => absoluteTime(this.match().createdAt));
  protected readonly isApplied = computed(() => this.match().status === 'APPLIED');
  protected readonly why = computed(() => explainMatch(this.match()));
  protected readonly locationText = computed(() => {
    const m = this.match();
    const mode = workModeLabel(m.workplaceType);
    const parts = [m.location, mode && !(m.location ?? '').toLowerCase().includes(mode.toLowerCase()) ? mode : null];
    return parts.filter(Boolean).join(' · ') || 'Not stated by the board';
  });
}
