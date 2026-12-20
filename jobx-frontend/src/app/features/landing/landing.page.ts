import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  afterNextRender,
  computed,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { RouterLink } from '@angular/router';
import { ThemeService } from '../../core/services/theme.service';
import { Icon } from '../../shared/ui/icon';
import { AuthModal, AuthMode } from './auth-modal';
import { HeroRadar } from './hero-radar';
import { CHECK_INTERVAL_MIN, MANUAL_COOLDOWN_MIN, READABLE_BOARDS, TTL_DAYS } from './landing-data';
import { prefersReducedMotion } from './motion';
import { ReceiptPlayground } from './receipt-playground';
import { WatchlistDemo } from './watchlist-demo';

const CYCLE_S = CHECK_INTERVAL_MIN * 60;
const DAY_SHADES = 6;

/**
 * The public landing page at `/` for signed-out visitors (signed-in users fall
 * through to the dashboard). Ported from jobx-backend/docs/mockup-landing-v2.html,
 * with its copy brought up to date with what the product does today.
 *
 * HONESTY (uiux_plan.md §7): product facts come from landing-data.ts and track
 * backend config; every animated or interactive demo runs on sample data and
 * says so. All styles live in styles/_landing.scss, namespaced `lp-`.
 */
@Component({
  selector: 'app-landing-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [Icon, HeroRadar, ReceiptPlayground, WatchlistDemo, AuthModal, RouterLink],
  host: {
    class: 'lp',
    '(window:scroll)': 'onScroll()',
  },
  template: `
    <!-- ================================================================ NAV -->
    <header class="lp-nav" [class.scrolled]="scrolled()">
      <div class="lp-wrap">
        <a class="lp-logo" href="#top" (click)="go($event, 'top')">Job<span>X</span></a>
        <span class="lp-sp"></span>
        <nav class="lp-links" aria-label="Sections">
          @for (l of navLinks; track l.id) {
            <a class="lp-nav-link" [href]="'#' + l.id" (click)="go($event, l.id)">{{ l.label }}</a>
          }
        </nav>
        <button
          class="lp-theme-btn"
          type="button"
          [attr.aria-label]="theme.isDark() ? 'Switch to light theme' : 'Switch to dark theme'"
          (click)="theme.toggle()"
        >
          <app-icon [name]="theme.isDark() ? 'sun' : 'moon'" size="sm" />
        </button>
        <button class="lp-nav-link lp-login" type="button" (click)="openAuth('login')">
          Log in
        </button>
        <button class="lp-cta" type="button" (click)="openAuth('register')">Get started</button>
      </div>
    </header>

    <main id="top">
      <!-- ============================================================== HERO -->
      <section class="lp-hero" aria-labelledby="lpHeroTitle">
        <div class="lp-wrap">
          <div>
            <div class="lp-live">
              <span class="lp-pulse"></span>
              <span>BOARDS RE-READ EVERY {{ interval }} MIN</span>
            </div>
            <h1 id="lpHeroTitle">See the role <span class="lp-serif">before</span> the rush.</h1>
            <p class="lp-lead">
              JobX keeps a quiet watch on the careers boards of companies you pick. The moment a
              role in India appears, it's scored against your keywords and on your screen — while
              the queue is still short.
            </p>
            <div class="lp-actions">
              <button class="lp-btn lp-btn-primary" type="button" (click)="openAuth('register')">
                Start your watchlist <app-icon name="arrow-right" size="sm" />
              </button>
              <a class="lp-underline-link" href="#life" (click)="go($event, 'life')">
                Follow one job posting ↓
              </a>
            </div>
          </div>
          <app-lp-radar />
        </div>
        <div class="lp-ticker" [attr.aria-label]="'Reads boards on ' + boardList">
          <div class="lp-ticker-label">READS BOARDS ON →</div>
          <div class="lp-ticker-track" aria-hidden="true">
            @for (b of tickerItems; track $index) {
              <span>{{ b }}</span
              ><span>·</span>
            }
          </div>
        </div>
      </section>

      <!-- ============================================================== LIFE -->
      <section class="lp-life" id="life" aria-labelledby="lpLifeTitle">
        <div class="lp-wrap">
          <div class="lp-life-head lp-reveal">
            <h2 id="lpLifeTitle">
              The life of a job posting, <span class="lp-serif">and where you come in.</span>
            </h2>
            <p class="lp-muted">
              Most people meet a role after it has travelled to the big job sites. JobX meets it
              where it's born — on the company's own board.
            </p>
          </div>
          <div class="lp-steps" #steps>
            <div class="lp-rail"><i [style.width.%]="railPct()"></i></div>
            @for (s of lifeSteps; track s.n; let i = $index) {
              <div
                class="lp-step"
                [class.you]="s.you"
                [class.on]="railPct() / 100 >= i / lifeSteps.length + 0.02"
              >
                <div class="lp-node">{{ s.n }}</div>
                <div class="lp-when">{{ s.when }}</div>
                <h3>{{ s.title }}</h3>
                <p>{{ s.body }}</p>
              </div>
            }
          </div>
        </div>
      </section>

      <!-- =========================================================== RECEIPT -->
      <section class="lp-play" id="receipt" aria-labelledby="lpRcTitle">
        <app-lp-receipt>
          <span class="lp-eyebrow">NOTHING HIDDEN</span>
          <h2 id="lpRcTitle">Every score comes with a <span class="lp-serif">receipt.</span></h2>
          <p class="lp-muted">
            Up to 70 points for keywords — 60 for a hit in the title, 40 for one in the description,
            plus a small bonus for more — and up to 30 for experience, minus 10 for every year
            outside your range. An exclude word in the title knocks a role out; one in the
            description costs 20. No model in the loop: change the inputs and watch the maths.
          </p>
        </app-lp-receipt>
      </section>

      <!-- ============================================================= BENTO -->
      <section class="lp-bento-sec" id="watchlist" aria-labelledby="lpWlTitle">
        <div class="lp-wrap">
          <h2 id="lpWlTitle" class="lp-reveal">
            A watchlist that <span class="lp-serif">never blinks.</span>
          </h2>
          <div class="lp-bento">
            <div class="lp-tile watch lp-reveal">
              <div class="lp-tile-top">
                <h3>Your companies, at a glance</h3>
                <span class="lp-sample">SAMPLE</span>
              </div>
              <p>
                Every board shows its real state — healthy, crawled, failing or paused. Nothing is
                silently skipped. Try Check now, or accept a move.
              </p>
              <app-lp-watchlist />
            </div>

            <div class="lp-tile clock lp-reveal">
              <div class="lp-dial" [style.background]="dialFill()">
                <div class="lp-face">
                  <b>{{ clock() }}</b
                  ><small>sample countdown</small>
                </div>
              </div>
              <div class="lp-stack">
                <h3>Every {{ interval }} min</h3>
                <p>
                  Each board you watch is re-read around the clock. Can't wait? Hit Check now on any
                  company — once every {{ cooldown }} minutes.
                </p>
              </div>
            </div>

            <div class="lp-tile add lp-reveal">
              <div class="lp-stack">
                <h3>Pick your companies</h3>
                <p>
                  Pick from companies JobX already watches, each one checked by hand. More added
                  every week, and you can request the one you want.
                </p>
              </div>
              <div class="lp-stack">
                <div class="lp-add-mode" role="group" aria-label="Add mode (sample)">
                  <button
                    type="button"
                    [attr.aria-pressed]="addMode() === 'name'"
                    (click)="addMode.set('name')"
                  >
                    Company name
                  </button>
                  <button
                    type="button"
                    [attr.aria-pressed]="addMode() === 'link'"
                    (click)="addMode.set('link')"
                  >
                    Careers page link
                  </button>
                </div>
                <div class="lp-add-input">
                  <app-icon name="search" size="sm" />
                  <span>{{ addMode() === 'name' ? 'Company A' : 'companya.com/careers' }}</span>
                </div>
                <div class="lp-add-result">
                  <app-icon name="check-circle" size="sm" />
                  {{
                    addMode() === 'name'
                      ? 'Greenhouse · 24 open roles'
                      : 'Found on their careers page · 24 open roles'
                  }}
                </div>
              </div>
            </div>

            <div class="lp-tile fresh lp-reveal">
              <div class="lp-fresh-top">
                <h3>{{ ttlWord }} days fresh</h3>
                <p>
                  counted from the employer's own posting date — then a role clears itself out, so
                  your feed never goes stale. Roles you saved or applied to stay in your history.
                </p>
              </div>
              <div class="lp-days">
                @for (d of days(); track d.n) {
                  <div
                    class="lp-day"
                    [class.lit]="d.lit"
                    [class.today]="d.today"
                    [class.dark-ink]="d.n > 3"
                    [style.background]="d.lit ? 'var(--lp-day-' + d.n + ')' : null"
                  >
                    DAY {{ d.n }}
                  </div>
                }
              </div>
              <div class="lp-fresh-ctl">
                <label for="lpAge">Posted</label>
                <input
                  id="lpAge"
                  type="range"
                  min="0"
                  [max]="ttl + 1"
                  step="1"
                  [value]="age()"
                  (input)="age.set(+$any($event.target).value)"
                />
                <output for="lpAge">{{ ageText() }}</output>
              </div>
            </div>
          </div>
        </div>
      </section>

      <!-- ========================================================== PROMISES -->
      <section class="lp-promises" id="promises" aria-labelledby="lpPrTitle">
        <div class="lp-wrap">
          <div class="lp-stack lp-reveal">
            <span class="lp-eyebrow">{{ promiseCount }} THINGS JOBX WILL NEVER DO</span>
            <h2 id="lpPrTitle">Built on what we <span class="lp-serif">won't</span> do.</h2>
            <p>
              A job search is personal. JobX does the watching and the maths — every decision stays
              yours.
            </p>
          </div>
          <ul class="lp-plist">
            @for (p of promises; track p; let i = $index) {
              <li class="lp-prom" [style.--i]="i">
                <span class="lp-prom-n">{{ i + 1 < 10 ? '0' : '' }}{{ i + 1 }}</span>
                <span class="lp-prom-t">{{ p }}</span>
                <span class="lp-prom-x"><app-icon name="x" size="xs" /></span>
              </li>
            }
          </ul>
        </div>
      </section>

      <!-- =========================================================== ANSWERS -->
      <section class="lp-answers" aria-labelledby="lpQaTitle">
        <div class="lp-wrap">
          <h2 id="lpQaTitle">Quick <span class="lp-serif">answers.</span></h2>
          @for (qa of answers; track qa.q) {
            <div class="lp-qa lp-reveal">
              <b>{{ qa.q }}</b>
              <p>{{ qa.a }}</p>
            </div>
          }
        </div>
      </section>

      <!-- =========================================================== CLOSING -->
      <section class="lp-closing" aria-labelledby="lpEndTitle">
        <div class="lp-orb" style="right: -160px; top: -160px; width: 620px; height: 620px"></div>
        <div
          class="lp-orb"
          style="right: -60px; top: -60px; width: 420px; height: 420px; animation-delay: -2s"
        ></div>
        <div
          class="lp-orb"
          style="right: 40px; top: 40px; width: 220px; height: 220px; animation-delay: -4s"
        ></div>
        <div class="lp-wrap">
          <h2 id="lpEndTitle">Your next job is <span class="lp-serif">already</span> posted.</h2>
          <div class="lp-closing-row">
            <button class="lp-btn lp-btn-light" type="button" (click)="openAuth('register')">
              Let JobX find it <app-icon name="arrow-right" size="sm" />
            </button>
            <span>
              Already watching?
              <button class="lp-link" type="button" (click)="openAuth('login')">Log in</button>
            </span>
          </div>
        </div>
      </section>
    </main>

    <footer class="lp-footer">
      <div class="lp-wrap">
        <a class="lp-logo" href="#top" (click)="go($event, 'top')">Job<span>X</span></a>
        <span>Your career companion.</span>
        <span class="lp-sp"></span>
        @for (l of navLinks; track l.id) {
          <a [href]="'#' + l.id" (click)="go($event, l.id)">{{ l.label }}</a>
        }
        <a routerLink="/privacy">Privacy</a>
        <a routerLink="/terms">Terms</a>
      </div>
    </footer>

    <app-lp-auth-modal />
  `,
})
export class LandingPage {
  protected readonly theme = inject(ThemeService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly stepsEl = viewChild<ElementRef<HTMLElement>>('steps');
  private readonly modal = viewChild.required(AuthModal);

  protected readonly interval = CHECK_INTERVAL_MIN;
  protected readonly cooldown = MANUAL_COOLDOWN_MIN;
  protected readonly ttl = TTL_DAYS;
  protected readonly ttlWord =
    ['Zero', 'One', 'Two', 'Three', 'Four', 'Five', 'Six', 'Seven'][TTL_DAYS] ?? TTL_DAYS;

  // Beta (beta-company-list.md): users pick from a hand-checked list, so the
  // crawled-careers-page claim is left out until open adding comes back.
  protected readonly boardList = READABLE_BOARDS.join(', ');
  protected readonly tickerItems = Array.from({ length: 3 }, () =>
    READABLE_BOARDS.map((b) => b.toUpperCase()),
  ).flat();

  protected readonly navLinks = [
    { id: 'life', label: 'How it works' },
    { id: 'receipt', label: 'Scoring' },
    { id: 'watchlist', label: 'Watchlist' },
    { id: 'promises', label: 'Our promises' },
  ];

  protected readonly lifeSteps = [
    {
      n: '01',
      when: 'HOUR 0',
      title: 'The company posts it',
      body: `The role goes live on the employer's own careers board — Greenhouse, Lever, Workday and ${READABLE_BOARDS.length - 3} more, or their own careers page.`,
      you: false,
    },
    {
      n: '02',
      when: `WITHIN ${CHECK_INTERVAL_MIN} MIN`,
      title: 'JobX reads the board',
      body: `Your watchlist is re-read every ${CHECK_INTERVAL_MIN} minutes. The new role is scored against your keywords the moment it's found.`,
      you: false,
    },
    {
      n: '03',
      when: 'YOU',
      title: 'You apply at the source',
      body: "One click takes you to the employer's own posting — while the applicant pile is still small.",
      you: true,
    },
    {
      n: '04',
      when: 'LATER',
      title: 'Everyone else hears about it',
      body: "The listing spreads to the big job sites and the rush begins. You're already in the queue.",
      you: false,
    },
  ];

  protected readonly promises = [
    'Apply on your behalf',
    "Invent a skill you don't have",
    'Hide how a score was made',
    'Sneak past a bot wall or robots.txt',
    'Switch your boards without asking',
  ];
  protected readonly promiseCount = ['ZERO', 'ONE', 'TWO', 'THREE', 'FOUR', 'FIVE', 'SIX'][
    this.promises.length
  ];

  protected readonly answers = [
    {
      q: 'Which boards can it read?',
      a: `${READABLE_BOARDS.slice(0, -1).join(', ')} and ${READABLE_BOARDS.at(-1)} — straight from their public job pages.`,
    },
    {
      q: "What if my company isn't on the list?",
      a: 'Request it from the company picker. During the beta every company is checked by hand before it joins the list, and new ones are added every week.',
    },
    {
      q: 'How fresh is fresh?',
      a: `Boards are re-read every ${CHECK_INTERVAL_MIN} minutes, and you can hit Check now on any company whenever you don't want to wait.`,
    },
    {
      q: 'What if a company changes boards?',
      a: 'When a board starts failing, JobX looks for where it went, and we move the company to its new board for you.',
    },
    {
      q: 'Does it apply for me?',
      a: "Never. JobX links you to the employer's own posting and you apply there yourself.",
    },
    {
      q: 'How long do roles stay?',
      a: `${TTL_DAYS} days from the employer's posting date, then they clear out. Anything you saved or applied to stays in your history.`,
    },
  ];

  // ---------------------------------------------------------------- state
  protected readonly scrolled = signal(false);
  protected readonly railPct = signal(0);
  protected readonly addMode = signal<'name' | 'link'>('name');
  protected readonly age = signal(1);
  private readonly remaining = signal(12 * 60 + 48);

  protected readonly clock = computed(() => {
    const s = this.remaining();
    return `${String(Math.floor(s / 60)).padStart(2, '0')}:${String(s % 60).padStart(2, '0')}`;
  });
  protected readonly dialFill = computed(() => {
    const pct = (1 - this.remaining() / CYCLE_S) * 100;
    return `conic-gradient(var(--lp-dial-on) 0 ${pct}%, var(--lp-dial-off) ${pct}% 100%)`;
  });

  protected readonly days = computed(() => {
    const age = this.age();
    return Array.from({ length: DAY_SHADES }, (_, i) => ({
      n: i + 1,
      lit: age < TTL_DAYS && i >= age,
      today: i === age,
    }));
  });
  protected readonly ageText = computed(() => {
    const age = this.age();
    if (age === 0) return `today — ${TTL_DAYS} days in your feed ahead`;
    if (age < TTL_DAYS) {
      const left = TTL_DAYS - age;
      return `${age} day${age > 1 ? 's' : ''} ago — ${left} day${left > 1 ? 's' : ''} left in your feed`;
    }
    return `${age} days ago — cleared from your feed`;
  });

  constructor() {
    const tick = setInterval(() => this.remaining.update((s) => (s <= 1 ? CYCLE_S : s - 1)), 1000);
    let io: IntersectionObserver | undefined;

    afterNextRender(() => {
      this.onScroll();
      const targets = this.host.nativeElement.querySelectorAll('.lp-reveal, .lp-prom');
      if (prefersReducedMotion() || typeof IntersectionObserver === 'undefined') {
        targets.forEach((el) => el.classList.add('in'));
        return;
      }
      io = new IntersectionObserver(
        (entries) =>
          entries.forEach((e) => {
            if (e.isIntersecting) {
              e.target.classList.add('in');
              io?.unobserve(e.target);
            }
          }),
        { threshold: 0.2 },
      );
      targets.forEach((el) => io!.observe(el));
    });

    inject(DestroyRef).onDestroy(() => {
      clearInterval(tick);
      io?.disconnect();
    });
  }

  protected onScroll(): void {
    this.scrolled.set(window.scrollY > 30);
    const steps = this.stepsEl()?.nativeElement;
    if (!steps) return;
    const r = steps.getBoundingClientRect();
    const p = (innerHeight * 0.75 - r.top) / (r.height + innerHeight * 0.2);
    this.railPct.set(Math.min(1, Math.max(0, p)) * 100);
  }

  /** In-page anchors scroll by hand so the router never sees a fragment change. */
  protected go(event: Event, id: string): void {
    event.preventDefault();
    const target = id === 'top' ? null : document.getElementById(id);
    if (target) target.scrollIntoView({ behavior: prefersReducedMotion() ? 'auto' : 'smooth' });
    else window.scrollTo({ top: 0, behavior: prefersReducedMotion() ? 'auto' : 'smooth' });
  }

  protected openAuth(mode: AuthMode): void {
    this.modal().open(mode);
  }
}
