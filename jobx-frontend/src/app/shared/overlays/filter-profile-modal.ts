import { ChangeDetectionStrategy, Component, inject, output, signal } from '@angular/core';
import { AppError } from '../../core/models/api-error.model';
import { WorkMode } from '../../core/models/filter-profile.model';
import { countryLabel } from '../../core/util/location';
import { FilterProfileStore } from '../../core/services/filter-profile.store';
import { ToastService } from '../../core/services/toast.service';
import { parseList } from '../../core/util/text-lists';
import { Icon } from '../ui/icon';
import { OverlayShell } from './overlay-shell';

/**
 * "Search preferences" — the entire matching engine, stated plainly
 * (uiux_plan.md §10 phase 6).
 *
 * The two server-side rules are enforced here first so the user sees them as
 * form errors instead of a 400: at least one keyword must survive
 * normalization, and expMin <= expMax. Lists are trimmed and deduped
 * case-insensitively client-side too, mirroring the backend's TextLists, so
 * what the form shows is what the server will store.
 */
@Component({
  selector: 'app-filter-profile-modal',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [Icon, OverlayShell],
  template: `
    <app-overlay label="Search preferences" (closed)="close()">
      <div class="modal-head">
        <div>
          <h3>Search preferences</h3>
          <p>These rules are the entire matching engine. Nothing hidden.</p>
        </div>
        <button class="x-btn" type="button" aria-label="Close" (click)="close()">
          <app-icon name="x" />
        </button>
      </div>

      <div class="modal-body">
        @if (formError(); as message) {
          <div class="auth-error">
            <app-icon name="alert" size="sm" />
            <span>{{ message }}</span>
          </div>
        }

        <div class="field" [class.invalid]="keywordError()">
          <label for="pf-keywords">Keywords</label>
          <textarea
            id="pf-keywords"
            rows="2"
            [value]="keywords()"
            (input)="keywords.set($any($event.target).value)"
          ></textarea>
          <p class="hint">
            Comma-separated. A role needs <b>at least one</b> — not all. A title hit is worth 60
            points, a description hit 40, and each extra hit adds a little more (up to 70).
            Adding a keyword never lowers a role's score. Common spellings count:
            <code>k8s</code> for <code>kubernetes</code>, <code>Bangalore</code> for
            <code>Bengaluru</code>.
          </p>
          @if (keywordError(); as message) {
            <p class="err">{{ message }}</p>
          }
        </div>

        <div class="field">
          <label for="pf-exclude">Exclude words</label>
          <textarea
            id="pf-exclude"
            rows="2"
            [value]="excludeWords()"
            (input)="excludeWords.set($any($event.target).value)"
          ></textarea>
          <p class="hint">
            A hit in the <b>title or employment type</b> drops the role. A hit only in the
            description costs 20 points instead, so "work with senior engineers" doesn't hide a
            junior role. Whole words only — <code>lead</code> won't strike out
            <code>leading</code>.
          </p>
        </div>

        <div class="field field-row" [class.invalid]="rangeError()">
          <div>
            <label for="pf-min">Experience min</label>
            <input
              id="pf-min"
              type="number"
              min="0"
              max="40"
              [value]="expMin()"
              (input)="expMin.set($any($event.target).value)"
            />
          </div>
          <div>
            <label for="pf-max">Experience max</label>
            <input
              id="pf-max"
              type="number"
              min="0"
              max="40"
              [value]="expMax()"
              (input)="expMax.set($any($event.target).value)"
            />
          </div>
        </div>
        @if (rangeError(); as message) {
          <p class="err" style="margin:-9px 0 15px">{{ message }}</p>
        }

        <div class="note" style="margin-bottom:6px">
          <app-icon name="info" size="sm" />
          <div>
            Experience is a <b>soft</b> signal worth up to 30 of the 100 points. A role outside your
            range still shows up — it just scores lower. A role that doesn't state its experience
            gets half (15), so it never outranks a confirmed fit.
          </div>
        </div>

        <div class="field" style="margin-top:15px">
          <label for="pf-countries">Countries</label>
          <input
            id="pf-countries"
            type="text"
            placeholder="Any country"
            [value]="countries()"
            (input)="countries.set($any($event.target).value)"
          />
          <p class="hint">
            Comma-separated names or codes. A role elsewhere is left out. Leave empty for any
            country. A role whose board doesn't say where it is still shows up, marked
            "location unknown".
          </p>
        </div>

        <div class="field">
          <label for="pf-cities">Cities</label>
          <input
            id="pf-cities"
            type="text"
            placeholder="Any city"
            [value]="cities()"
            (input)="cities.set($any($event.target).value)"
          />
          <p class="hint">Optional. Remote roles skip this check.</p>
        </div>

        <fieldset class="field" style="border:0;padding:0;margin:0 0 6px">
          <legend class="label" style="font-weight:600;margin-bottom:6px">Work mode</legend>
          @for (mode of modeOptions; track mode.value) {
            <label style="display:inline-flex;align-items:center;gap:6px;margin-right:16px">
              <input
                type="checkbox"
                [checked]="workModes().includes(mode.value)"
                (change)="toggleMode(mode.value, $any($event.target).checked)"
              />
              {{ mode.label }}
            </label>
          }
          <p class="hint">None ticked means any.</p>
        </fieldset>
      </div>

      <div class="modal-foot">
        <button class="btn btn-ghost" type="button" (click)="close()">Cancel</button>
        <button class="btn btn-primary" type="button" [disabled]="saving()" (click)="submit()">
          {{ saving() ? 'Saving…' : 'Save preferences' }}
        </button>
      </div>
    </app-overlay>
  `,
})
export class FilterProfileModal {
  private readonly store = inject(FilterProfileStore);
  private readonly toasts = inject(ToastService);

  readonly closed = output<void>();

  protected readonly keywords = signal('');
  protected readonly excludeWords = signal('');
  protected readonly expMin = signal('');
  protected readonly expMax = signal('');
  protected readonly countries = signal('');
  protected readonly cities = signal('');
  protected readonly workModes = signal<WorkMode[]>([]);
  protected readonly modeOptions: { value: WorkMode; label: string }[] = [
    { value: 'REMOTE', label: 'Remote' },
    { value: 'HYBRID', label: 'Hybrid' },
    { value: 'ONSITE', label: 'On-site' },
  ];
  protected readonly saving = signal(false);
  protected readonly formError = signal<string | null>(null);
  protected readonly keywordError = signal<string | null>(null);
  protected readonly rangeError = signal<string | null>(null);

  constructor() {
    const profile = this.store.profile();
    if (profile) {
      this.keywords.set(profile.keywords.join(', '));
      this.excludeWords.set(profile.excludeWords.join(', '));
      this.expMin.set(profile.expMin == null ? '' : String(profile.expMin));
      this.expMax.set(profile.expMax == null ? '' : String(profile.expMax));
      this.countries.set((profile.countries ?? []).map(countryLabel).join(', '));
      this.cities.set((profile.cities ?? []).join(', '));
      this.workModes.set(profile.workModes ?? []);
    } else {
      // Opt-in location (decided 2026-11-21): a NEW profile starts with India
      // filled in, which the user can clear. Existing profiles are never
      // given a country they didn't choose.
      this.countries.set('India');
    }
  }

  protected toggleMode(mode: WorkMode, on: boolean): void {
    this.workModes.update((modes) =>
      on ? [...new Set([...modes, mode])] : modes.filter((m) => m !== mode),
    );
  }

  protected close(): void {
    this.closed.emit();
  }

  protected async submit(): Promise<void> {
    this.formError.set(null);
    this.keywordError.set(null);
    this.rangeError.set(null);

    const keywords = parseList(this.keywords());
    if (!keywords.length) {
      this.keywordError.set('At least one keyword is required — matching is OR over this list.');
      return;
    }

    const expMin = toNumber(this.expMin());
    const expMax = toNumber(this.expMax());
    if (expMin != null && expMin < 0) {
      this.rangeError.set('Experience cannot be negative.');
      return;
    }
    if (expMax != null && expMax < 0) {
      this.rangeError.set('Experience cannot be negative.');
      return;
    }
    if (expMin != null && expMax != null && expMin > expMax) {
      this.rangeError.set('Minimum experience cannot exceed the maximum.');
      return;
    }

    this.saving.set(true);
    try {
      const saved = await this.store.save({
        keywords,
        excludeWords: parseList(this.excludeWords()),
        expMin,
        expMax,
        countries: parseList(this.countries()),
        cities: parseList(this.cities()),
        workModes: this.workModes(),
      });
      this.closed.emit();
      this.toasts.ok(
        saved.rescore?.state === 'QUEUED'
          ? 'Preferences saved · rescoring your feed in the background'
          : 'Preferences saved · feed rescored',
      );
    } catch (error) {
      const appError = error as AppError;
      this.saving.set(false);
      this.formError.set(appError.detail);
    }
  }
}

function toNumber(value: string): number | null {
  const trimmed = value.trim();
  if (!trimmed) return null;
  const parsed = Number(trimmed);
  return Number.isFinite(parsed) ? Math.trunc(parsed) : null;
}
