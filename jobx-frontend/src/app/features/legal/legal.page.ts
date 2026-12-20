import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { ActivatedRoute, RouterLink, RouterLinkActive } from '@angular/router';
import { ThemeService } from '../../core/services/theme.service';
import { Icon } from '../../shared/ui/icon';
import {
  CONTACT_EMAIL,
  LEGAL_DOCS,
  LEGAL_UPDATED,
  LegalBlock,
  LegalDocId,
  textRuns,
} from './legal-content';

/**
 * /privacy and /terms: public, no sign-in needed, and reachable signed in too.
 * Google's OAuth consent screen links here, so these routes must never sit
 * behind a guard. The text lives in legal-content.ts.
 */
@Component({
  selector: 'app-legal-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [Icon, RouterLink, RouterLinkActive],
  host: { class: 'legal' },
  template: `
    <header class="legal-nav">
      <div class="legal-wrap">
        <a class="legal-logo" routerLink="/" aria-label="JobX home">Job<span>X</span></a>
        <span class="legal-sp"></span>
        <nav aria-label="Legal">
          <a routerLink="/privacy" routerLinkActive="on" ariaCurrentWhenActive="page">Privacy</a>
          <a routerLink="/terms" routerLinkActive="on" ariaCurrentWhenActive="page">Terms</a>
        </nav>
        <button
          class="legal-theme"
          type="button"
          [attr.aria-label]="theme.isDark() ? 'Switch to light theme' : 'Switch to dark theme'"
          (click)="theme.toggle()"
        >
          <app-icon [name]="theme.isDark() ? 'sun' : 'moon'" size="sm" />
        </button>
      </div>
    </header>

    <main class="legal-wrap legal-doc">
      <p class="legal-date">Last updated {{ updated }}</p>
      <h1>{{ doc.title }}</h1>
      <p class="legal-summary">{{ doc.summary }}</p>

      <nav class="legal-toc" aria-label="On this page">
        <p>On this page</p>
        <ol>
          @for (s of doc.sections; track s.heading; let i = $index) {
            <li>
              <a [href]="'#' + sectionId(i)" (click)="jump($event, i)">{{ s.heading }}</a>
            </li>
          }
        </ol>
      </nav>

      @for (s of doc.sections; track s.heading; let i = $index) {
        <section [id]="sectionId(i)">
          <h2 tabindex="-1">{{ s.heading }}</h2>
          @for (b of s.blocks; track $index) {
            @if (isList(b)) {
              <ul>
                @for (item of b.list; track $index) {
                  <li>
                    @for (r of runs(item); track $index) {
                      @if (r.bold) {
                        <strong>{{ r.text }}</strong>
                      } @else {
                        <span>{{ r.text }}</span>
                      }
                    }
                  </li>
                }
              </ul>
            } @else {
              <p>
                @for (r of runs(b); track $index) {
                  @if (r.bold) {
                    <strong>{{ r.text }}</strong>
                  } @else {
                    <span>{{ r.text }}</span>
                  }
                }
              </p>
            }
          }
        </section>
      }
    </main>

    <footer class="legal-foot">
      <div class="legal-wrap">
        <span
          >Questions? <a [href]="'mailto:' + contact">{{ contact }}</a></span
        >
        <span class="legal-sp"></span>
        @if (id === 'privacy') {
          <a routerLink="/terms">Terms of service</a>
        } @else {
          <a routerLink="/privacy">Privacy policy</a>
        }
        <a routerLink="/">Back to JobX</a>
      </div>
    </footer>
  `,
})
export class LegalPage {
  protected readonly theme = inject(ThemeService);
  private readonly route = inject(ActivatedRoute);

  /** Set by the route's `data.doc`; each route gets its own component instance. */
  protected readonly id: LegalDocId =
    this.route.snapshot.data['doc'] === 'terms' ? 'terms' : 'privacy';
  protected readonly doc = LEGAL_DOCS[this.id];
  protected readonly updated = LEGAL_UPDATED;
  protected readonly contact = CONTACT_EMAIL;
  protected readonly runs = textRuns;

  protected isList(block: LegalBlock): block is { list: string[] } {
    return typeof block !== 'string';
  }

  protected sectionId(index: number): string {
    return `${this.id}-${index + 1}`;
  }

  /** A plain #fragment would resolve against <base href="/"> and leave the page. */
  protected jump(event: Event, index: number): void {
    event.preventDefault();
    const target = document.getElementById(this.sectionId(index));
    target?.scrollIntoView({ behavior: 'smooth', block: 'start' });
    target?.querySelector('h2')?.focus({ preventScroll: true });
  }
}
