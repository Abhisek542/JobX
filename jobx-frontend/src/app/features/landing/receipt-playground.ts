import {
  ChangeDetectionStrategy,
  Component,
  computed,
  effect,
  signal,
  untracked,
} from '@angular/core';
import { Icon } from '../../shared/ui/icon';
import { PLAYGROUND_JOBS } from './landing-data';
import { scoreJob } from './landing-scorer';
import { countUp } from './motion';

interface ReceiptLine {
  label: string;
  value: string;
  tone: '' | 'ok' | 'dim' | 'bad';
}

/**
 * "Every score comes with a receipt": edit keywords, exclude words and an
 * experience range against three sample postings, and the receipt reprints
 * with the same maths MatchScorer runs (landing-scorer.ts). The section's
 * eyebrow, heading and lead are projected in above the controls.
 */
@Component({
  selector: 'app-lp-receipt',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [Icon],
  template: `
    <div class="lp-intro lp-reveal">
      <ng-content />
      <div class="lp-panel">
        <div class="lp-try">Try it <em>same rules as the real scorer · sample postings</em></div>

        <div>
          <span class="lp-field-label" id="lpJobLbl">Sample posting</span>
          <div class="lp-seg" role="group" aria-labelledby="lpJobLbl">
            @for (j of jobs; track j.id) {
              <button
                type="button"
                [attr.aria-pressed]="jobId() === j.id"
                (click)="jobId.set(j.id)"
              >
                {{ j.short }}
              </button>
            }
          </div>
        </div>

        <div>
          <label class="lp-field-label" for="lpKw">
            Your keywords <span class="lp-faint">· press Enter to add</span>
          </label>
          <div class="lp-chips" (click)="kwInput.focus()">
            @for (w of keywords(); track w) {
              <span class="lp-chip">
                {{ w }}
                <button
                  type="button"
                  [attr.aria-label]="'Remove ' + w"
                  (click)="remove(keywords, w)"
                >
                  <app-icon name="x" size="xs" />
                </button>
              </span>
            }
            <input
              #kwInput
              id="lpKw"
              placeholder="e.g. kotlin"
              autocomplete="off"
              (keydown)="onKey($event, keywords)"
            />
          </div>
        </div>

        <div>
          <label class="lp-field-label" for="lpEx">Exclude words</label>
          <div class="lp-chips" (click)="exInput.focus()">
            @for (w of excludes(); track w) {
              <span class="lp-chip ex">
                {{ w }}
                <button
                  type="button"
                  [attr.aria-label]="'Remove ' + w"
                  (click)="remove(excludes, w)"
                >
                  <app-icon name="x" size="xs" />
                </button>
              </span>
            }
            <input
              #exInput
              id="lpEx"
              placeholder="e.g. principal"
              autocomplete="off"
              (keydown)="onKey($event, excludes)"
            />
          </div>
        </div>

        <div>
          <span class="lp-field-label">Your experience (years)</span>
          <div class="lp-exp">
            <label class="sr-only" for="lpExpMin">Minimum years</label>
            <input
              id="lpExpMin"
              type="number"
              min="0"
              max="40"
              [value]="expMin() ?? ''"
              (input)="expMin.set(num($any($event.target).value))"
            />
            <span>to</span>
            <label class="sr-only" for="lpExpMax">Maximum years</label>
            <input
              id="lpExpMax"
              type="number"
              min="0"
              max="40"
              [value]="expMax() ?? ''"
              (input)="expMax.set(num($any($event.target).value))"
            />
          </div>
        </div>
      </div>
    </div>

    <div class="lp-receipt-wrap">
      <div class="lp-receipt" aria-live="polite">
        <div class="lp-receipt-head">
          <b>Job<span>X</span> match receipt</b>
          <small>{{ job().title }} · {{ job().source }}</small>
        </div>
        <div class="lp-dash"></div>
        <div class="lp-rlines">
          @for (l of lines(); track $index) {
            <div class="lp-rline" [class]="l.tone" [style.animation-delay.ms]="$index * 45">
              <span>{{ l.label }}</span
              ><b>{{ l.value }}</b>
            </div>
          }
        </div>
        <div class="lp-dash"></div>
        <div class="lp-total">
          <span>MATCH SCORE</span><b>{{ shown() }}%</b>
        </div>
        <div class="lp-dash"></div>
        <div class="lp-receipt-foot">
          @if (result().excluded) {
            Excluded roles never reach your feed.<br />No model in the loop.
          } @else {
            No model in the loop.<br />Apply on the employer's own page.
          }
        </div>
        <div class="lp-barcode"></div>
        <div class="lp-stamp" [class.show]="result().excluded">EXCLUDED</div>
      </div>
    </div>
  `,
  host: { class: 'lp-play-grid lp-wrap' },
})
export class ReceiptPlayground {
  protected readonly jobs = PLAYGROUND_JOBS;

  readonly jobId = signal('a');
  readonly keywords = signal<string[]>(['backend', 'java', 'spring', 'remote']);
  readonly excludes = signal<string[]>(['principal']);
  readonly expMin = signal<number | null>(4);
  readonly expMax = signal<number | null>(7);

  protected num(v: string): number | null {
    if (v === '') return null;
    const n = parseInt(v, 10);
    return Number.isNaN(n) ? null : Math.max(0, n);
  }

  protected onKey(e: KeyboardEvent, list: typeof this.keywords): void {
    const input = e.target as HTMLInputElement;
    if ((e.key === 'Enter' || e.key === ',') && input.value.trim()) {
      e.preventDefault();
      const v = input.value.trim().replace(/,$/, '').toLowerCase();
      if (v && !list().includes(v)) list.update((xs) => [...xs, v]);
      input.value = '';
    } else if (e.key === 'Backspace' && !input.value && list().length) {
      list.update((xs) => xs.slice(0, -1));
    }
  }

  protected remove(list: typeof this.keywords, w: string): void {
    list.update((xs) => xs.filter((x) => x !== w));
  }

  protected readonly job = computed(() => {
    const id = this.jobId();
    return PLAYGROUND_JOBS.find((j) => j.id === id) ?? PLAYGROUND_JOBS[0];
  });

  protected readonly result = computed(() => {
    return scoreJob(this.job(), this.keywords(), this.excludes(), this.expMin(), this.expMax());
  });

  protected readonly lines = computed<ReceiptLine[]>(() => {
    const r = this.result();
    const job = this.job();
    if (r.excluded && r.reason === 'exclude-word') {
      return [
        { label: '× exclude word', value: 'FOUND', tone: 'bad' },
        { label: `  ${r.field} contains "${r.word}"`, value: '', tone: 'bad' },
      ];
    }
    const hits: ReceiptLine[] = r.hits.map((h) => {
      const as = h.matchedAs ? ` (as "${h.matchedAs}")` : '';
      return h.where === 'title'
        ? { label: `+ ${h.keyword}${as}`, value: 'TITLE', tone: 'ok' }
        : h.where === 'description'
          ? { label: `+ ${h.keyword}${as}`, value: 'DESC', tone: 'ok' }
          : { label: `  ${h.keyword}`, value: '—', tone: 'dim' };
    });
    if (r.excluded) {
      return [...hits, { label: '× matched none of your keywords', value: '', tone: 'bad' }];
    }
    const range =
      job.expMin != null
        ? job.expMax != null
          ? `${job.expMin}–${job.expMax}`
          : `${job.expMin}+`
        : 'not stated';
    const expLine: ReceiptLine =
      r.experienceState === 'no_preference'
        ? { label: '~ experience (no preference set)', value: 'ANY', tone: 'ok' }
        : r.experienceState === 'unknown'
          ? { label: '~ experience not stated by the job', value: 'HALF', tone: '' }
          : {
              label: `~ experience ${range} yrs (you ${this.expMin() ?? 0}–${this.expMax() ?? '∞'})`,
              value: r.gapYears ? `-${r.gapYears * 10}` : 'FITS',
              tone: r.gapYears ? 'bad' : 'ok',
            };
    return [
      ...hits,
      {
        label: `  keyword points (${r.keywordBase === 60 ? 'title' : 'description'} ${r.keywordBase} + ${r.keywordBonus})`,
        value: `${r.keywordScore}/70`,
        tone: '',
      },
      expLine,
      { label: '  experience points', value: `${r.experienceScore}/30`, tone: '' },
      r.penalties.length
        ? { label: `- description mentions ${r.penalties.map((w) => `"${w}"`).join(', ')}`, value: `-${r.penalty}`, tone: 'bad' }
        : { label: '× exclude words found', value: 'NONE', tone: 'ok' },
    ];
  });

  protected readonly shown = signal(0);

  constructor() {
    effect((onCleanup) => {
      const r = this.result();
      const target = r.excluded ? 0 : r.total;
      onCleanup(countUp(untracked(this.shown), target, 600, (v) => this.shown.set(v)));
    });
  }
}
