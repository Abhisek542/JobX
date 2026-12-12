import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  inject,
  input,
  signal,
  viewChild,
} from '@angular/core';
import { Router } from '@angular/router';
import { AppError } from '../../core/models/api-error.model';
import { AuthStore } from '../../core/services/auth.store';
import { safeNext } from '../../core/util/redirect';
import { Icon } from '../../shared/ui/icon';
import { READABLE_BOARDS } from './landing-data';

export type AuthMode = 'login' | 'register';

/** Mirrors RegisterRequest's @Size(min = 8, max = 72); 72 is bcrypt's limit. */
const MIN_PASSWORD = 8;
const MAX_PASSWORD = 72;

/**
 * The one sign-in / create-account card: a dialog over the landing page, and the
 * whole of /login and /register (`pageMode`). A native <dialog> opened with
 * showModal(), so focus trapping, Esc and the inert background come from the
 * browser. Lands on /dashboard, where a new account meets the onboarding state.
 */
@Component({
  selector: 'app-lp-auth-modal',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [Icon],
  template: `
    <dialog
      #dialog
      class="lp-modal"
      [class.page]="pageMode()"
      aria-labelledby="lpModalTitle"
      (click)="onBackdrop($event)"
      (cancel)="onEscape($event)"
      (close)="onClosed()"
    >
      <div class="lp-card">
        <div class="lp-card-top">
          <span class="lp-mark">X</span><span class="lp-word">Job<span>X</span></span>
          <button class="lp-x" type="button" aria-label="Close" (click)="close()">
            <app-icon name="x" />
          </button>
        </div>

        <div class="lp-tabs" role="tablist">
          <button
            type="button"
            role="tab"
            [attr.aria-selected]="mode() === 'login'"
            (click)="setMode('login')"
          >
            Sign in
          </button>
          <button
            type="button"
            role="tab"
            [attr.aria-selected]="mode() === 'register'"
            (click)="setMode('register')"
          >
            Create account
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
                : 'Create an account, add the companies you care about, set your keywords.'
            }}
          </p>
        </div>

        @if (error(); as message) {
          <div class="lp-banner err" role="alert">
            <app-icon name="alert" size="sm" />
            <span>{{ message }}</span>
          </div>
        }

        <form class="lp-form" novalidate (submit)="submit($event)">
          <div class="lp-fld">
            <label for="lpEmail">Email</label>
            <div class="lp-box" [class.invalid]="fieldError('email')">
              <app-icon name="mail" size="sm" />
              <input
                #email
                id="lpEmail"
                type="email"
                autocomplete="email"
                placeholder="you@example.com"
                [attr.aria-invalid]="!!fieldError('email')"
                [value]="emailValue()"
                (input)="emailValue.set($any($event.target).value); clearField('email')"
              />
            </div>
            @if (fieldError('email'); as m) {
              <span class="lp-ferr">{{ m }}</span>
            }
          </div>

          <div class="lp-fld">
            <label for="lpPass">Password</label>
            <div class="lp-box" [class.invalid]="fieldError('password')">
              <app-icon name="lock" size="sm" />
              <input
                id="lpPass"
                [type]="showPassword() ? 'text' : 'password'"
                [attr.autocomplete]="mode() === 'login' ? 'current-password' : 'new-password'"
                [placeholder]="mode() === 'login' ? 'Your password' : '8+ characters'"
                [attr.maxlength]="mode() === 'register' ? maxPassword : null"
                [attr.aria-invalid]="!!fieldError('password')"
                [value]="password()"
                (input)="password.set($any($event.target).value); clearField('password')"
              />
              <button
                class="lp-eye"
                type="button"
                [attr.aria-label]="showPassword() ? 'Hide password' : 'Show password'"
                (click)="showPassword.update((v) => !v)"
              >
                <svg
                  class="icon-sm"
                  viewBox="0 0 24 24"
                  fill="none"
                  stroke="currentColor"
                  stroke-width="2"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                  aria-hidden="true"
                >
                  @if (showPassword()) {
                    <path d="M3 3l18 18" />
                    <path
                      d="M10.6 5.1A10 10 0 0 1 12 5c6.5 0 10 7 10 7a17 17 0 0 1-3.2 4.2M6.6 6.6C3.8 8.4 2 12 2 12s3.5 7 10 7a9.7 9.7 0 0 0 4.4-1"
                    />
                    <path d="M9.9 9.9a3 3 0 0 0 4.2 4.2" />
                  } @else {
                    <path d="M2 12s3.5-7 10-7 10 7 10 7-3.5 7-10 7S2 12 2 12z" />
                    <circle cx="12" cy="12" r="3" />
                  }
                </svg>
              </button>
            </div>
            @if (fieldError('password'); as m) {
              <span class="lp-ferr">{{ m }}</span>
            }
          </div>

          <button class="lp-submit" type="submit" [disabled]="busy()">
            {{
              busy()
                ? mode() === 'login'
                  ? 'Signing in…'
                  : 'Creating account…'
                : mode() === 'login'
                  ? 'Sign in'
                  : 'Create account'
            }}
            @if (!busy()) {
              <app-icon name="arrow-right" size="sm" />
            }
          </button>
        </form>

        <div class="lp-alt">
          <span>{{ mode() === 'login' ? 'New to JobX?' : 'Already have an account?' }}</span>
          <button type="button" (click)="setMode(mode() === 'login' ? 'register' : 'login')">
            {{ mode() === 'login' ? 'Create an account →' : 'Sign in →' }}
          </button>
        </div>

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
  private readonly router = inject(Router);

  /** Route mode opens this dialog as a standalone page instead of a modal trigger. */
  readonly pageMode = input(false);
  /** Which tab a standalone page opens on. */
  readonly initialMode = input<AuthMode>('login');
  readonly nextUrl = input<string | null>(null);

  private readonly dialog = viewChild.required<ElementRef<HTMLDialogElement>>('dialog');
  private readonly emailInput = viewChild.required<ElementRef<HTMLInputElement>>('email');

  protected readonly boards = READABLE_BOARDS;
  protected readonly maxPassword = MAX_PASSWORD;
  protected readonly mode = signal<AuthMode>('login');
  protected readonly emailValue = signal('');
  protected readonly password = signal('');
  protected readonly showPassword = signal(false);
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  private readonly fieldErrors = signal<Record<string, string>>({});

  ngAfterViewInit(): void {
    if (this.pageMode()) this.open(this.initialMode());
  }

  open(mode: AuthMode): void {
    this.setMode(mode);
    const d = this.dialog().nativeElement;
    if (!d.open) d.showModal();
    setTimeout(() => this.emailInput().nativeElement.focus(), 30);
  }

  close(redirect = true): void {
    this.dialog().nativeElement.close();
    if (redirect && this.pageMode()) void this.router.navigateByUrl('/');
  }

  protected setMode(mode: AuthMode): void {
    this.mode.set(mode);
    this.error.set(null);
    this.fieldErrors.set({});
  }

  protected fieldError(field: string): string | undefined {
    return this.fieldErrors()[field];
  }

  protected clearField(field: string): void {
    if (!this.fieldErrors()[field]) return;
    const { [field]: _removed, ...rest } = this.fieldErrors();
    this.fieldErrors.set(rest);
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

  protected onClosed(): void {
    this.showPassword.set(false);
  }

  protected submit(event: Event): void {
    event.preventDefault();
    if (this.busy()) return;
    this.error.set(null);

    const email = this.emailValue().trim();
    const password = this.password();
    const errors: Record<string, string> = {};
    if (!email) errors['email'] = 'Email is required';
    else if (!/^\S+@\S+\.\S+$/.test(email)) errors['email'] = 'Enter a valid email address';
    if (!password) errors['password'] = 'Password is required';
    else if (this.mode() === 'register' && password.length < MIN_PASSWORD) {
      errors['password'] = `Password must be at least ${MIN_PASSWORD} characters`;
    }
    this.fieldErrors.set(errors);
    if (Object.keys(errors).length) return;

    this.busy.set(true);
    const mode = this.mode();
    const request = { email, password };
    const call = mode === 'login' ? this.auth.login(request) : this.auth.register(request);
    call.subscribe({
      next: () => {
        this.busy.set(false);
        this.close(false);
        void this.router.navigateByUrl(safeNext(this.nextUrl()));
      },
      error: (error: AppError) => {
        this.busy.set(false);
        this.fieldErrors.set(error.fieldErrors);
        this.error.set(
          mode === 'register' && error.status === 409
            ? 'That email is already registered — sign in instead.'
            : error.status === 429
              ? `Too many attempts · ${error.detail}`
              : error.detail,
        );
      },
    });
  }
}
