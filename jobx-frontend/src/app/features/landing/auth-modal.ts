import {
  ChangeDetectionStrategy,
  DestroyRef,
  Component,
  ElementRef,
  NgZone,
  inject,
  input,
  signal,
  viewChild,
} from '@angular/core';
import { Router, RouterLink } from '@angular/router';
import { AppError } from '../../core/models/api-error.model';
import { AuthStore } from '../../core/services/auth.store';
import {
  GoogleIdentityService,
  googleButtonWidth,
} from '../../core/services/google-identity.service';
import { safeNext } from '../../core/util/redirect';
import { Icon } from '../../shared/ui/icon';
import { READABLE_BOARDS } from './landing-data';

/** Which call-to-action opened the card. Only the copy differs: both are Google sign-in. */
export type AuthMode = 'login' | 'register';

/**
 * The sign-in card (new-features-plan.md §1.3): Google-only. A native <dialog>
 * opened with showModal(), so focus trapping, Esc and the inert background come
 * from the browser. Used by the landing page (as a modal) and by /login and
 * /register (as a page, `pageMode`).
 *
 * Google's own button is rendered into the card; its ID token goes to
 * POST /auth/google, which signs the person in, creating the account on first
 * use. There is no password anywhere.
 */
@Component({
  selector: 'app-lp-auth-modal',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [Icon, RouterLink],
  template: `
    <dialog
      #dialog
      class="lp-modal"
      [class.page]="pageMode()"
      aria-labelledby="lpModalTitle"
      (click)="onBackdrop($event)"
      (cancel)="onEscape($event)"
    >
      <div class="lp-card">
        <div class="lp-card-top">
          <span class="lp-mark">X</span><span class="lp-word">Job<span>X</span></span>
          <button class="lp-x" type="button" aria-label="Close" (click)="close()">
            <app-icon name="x" />
          </button>
        </div>

        <div>
          <h2 id="lpModalTitle">
            {{ mode() === 'login' ? 'Welcome back to JobX' : 'Start your watchlist' }}
          </h2>
          <p class="lp-sub">
            {{
              mode() === 'login'
                ? 'Watch careers boards. Get new roles scored against your keywords.'
                : 'Add the companies you care about, set your keywords, and see new roles first.'
            }}
          </p>
        </div>

        @if (error(); as message) {
          <div class="lp-banner err" role="alert">
            <app-icon name="alert" size="sm" />
            <span>{{ message }}</span>
          </div>
        }

        <div #googleButton class="lp-google" [attr.aria-busy]="busy()"></div>
        @if (busy()) {
          <p class="lp-wait" role="status">Signing you in…</p>
        }

        <p class="lp-note">
          New to JobX? Signing in with Google creates your account. No password to remember.
        </p>
        <p class="lp-legal">
          By continuing, you agree to the <a routerLink="/terms">Terms of service</a> and
          <a routerLink="/privacy">Privacy policy</a>.
        </p>

        <div class="lp-boards">
          @for (b of boards; track b) {
            <span>{{ b }}</span>
          }
          <span>+ careers pages</span>
        </div>
      </div>
    </dialog>
  `,
})
export class AuthModal {
  private readonly auth = inject(AuthStore);
  private readonly google = inject(GoogleIdentityService);
  private readonly router = inject(Router);
  private readonly zone = inject(NgZone);
  private readonly destroyRef = inject(DestroyRef);

  /** Route mode opens this dialog as a standalone page instead of a modal trigger. */
  readonly pageMode = input(false);
  /** Which copy a standalone page opens with (/login or /register). */
  readonly initialMode = input<AuthMode>('login');
  readonly nextUrl = input<string | null>(null);

  private readonly dialog = viewChild.required<ElementRef<HTMLDialogElement>>('dialog');
  private readonly googleButton = viewChild.required<ElementRef<HTMLElement>>('googleButton');

  protected readonly boards = READABLE_BOARDS;
  protected readonly mode = signal<AuthMode>('login');
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);

  /** Width the Google button was last drawn at; null until it has been drawn. */
  private renderedWidth: number | null = null;
  private resizeTimer: ReturnType<typeof setTimeout> | undefined;

  ngAfterViewInit(): void {
    this.redrawOnResize();
    if (this.pageMode()) this.open(this.initialMode());
  }

  open(mode: AuthMode): void {
    this.mode.set(mode);
    this.error.set(null);
    const d = this.dialog().nativeElement;
    if (!d.open) d.showModal();
    void this.renderGoogleButton();
  }

  close(redirect = true): void {
    this.dialog().nativeElement.close();
    if (redirect && this.pageMode()) void this.router.navigateByUrl('/');
  }

  /** As a page there is nothing behind the card: leave properly, not to a blank screen. */
  protected onEscape(event: Event): void {
    if (!this.pageMode()) return;
    event.preventDefault();
    this.close();
  }

  /** A click on the <dialog> element itself (not the card) is a click on the backdrop. */
  protected onBackdrop(event: MouseEvent): void {
    if (!this.pageMode() && event.target === this.dialog().nativeElement) this.close();
  }

  private async renderGoogleButton(): Promise<void> {
    if (!this.google.configured) {
      this.error.set('Google sign-in is not set up on this JobX build yet.');
      return;
    }
    const host = this.googleButton().nativeElement;
    try {
      this.renderedWidth = googleButtonWidth(host.clientWidth);
      await this.google.renderButton(
        host,
        this.mode() === 'login' ? 'signin_with' : 'signup_with',
        // GIS calls back from outside Angular; re-enter so signals and
        // navigation run as usual.
        (idToken) => this.zone.run(() => this.signIn(idToken)),
      );
    } catch {
      this.renderedWidth = null;
      this.error.set(
        "Couldn't load Google sign-in. Check your connection or ad blocker, then reload.",
      );
    }
  }

  /**
   * GIS draws its button at a fixed pixel width. When the card's column changes
   * width (a phone rotates, a window is resized), draw it again so it still
   * fills the column and never overflows the card.
   */
  private redrawOnResize(): void {
    if (typeof ResizeObserver === 'undefined') return;
    const host = this.googleButton().nativeElement;
    const observer = new ResizeObserver(() => {
      if (this.renderedWidth === null || this.busy() || !this.dialog().nativeElement.open) return;
      if (googleButtonWidth(host.clientWidth) === this.renderedWidth) return;
      clearTimeout(this.resizeTimer);
      this.resizeTimer = setTimeout(() => void this.renderGoogleButton(), 150);
    });
    observer.observe(host);
    this.destroyRef.onDestroy(() => {
      observer.disconnect();
      clearTimeout(this.resizeTimer);
    });
  }

  private signIn(idToken: string): void {
    if (this.busy()) return;
    this.busy.set(true);
    this.error.set(null);
    this.auth.signInWithGoogle(idToken).subscribe({
      next: () => {
        this.busy.set(false);
        this.close(false);
        void this.router.navigateByUrl(safeNext(this.nextUrl()));
      },
      error: (error: AppError) => {
        this.busy.set(false);
        this.error.set(error.status === 429 ? `Too many attempts · ${error.detail}` : error.detail);
      },
    });
  }
}
