import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Type } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { GoogleIdentityService } from '../../core/services/google-identity.service';
import { LoginPage } from './login.page';
import { RegisterPage } from './register.page';

/**
 * docs/ui-audit.md L2: /login and /register are one card. Since PR 1
 * (new-features-plan.md) that card is Google-only: the two routes differ only in
 * copy, and the Google button's ID token goes to POST /auth/google.
 */
describe('sign-in and create-account pages', () => {
  const proto = HTMLDialogElement.prototype;
  const original = { showModal: proto.showModal, close: proto.close };
  let renderButton: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    // jsdom has no modal dialogs.
    proto.showModal = function () {
      this.open = true;
    };
    proto.close = function () {
      this.open = false;
    };
    renderButton = vi.fn().mockResolvedValue(undefined);
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        // The real service loads Google's script; the card only needs the hook.
        {
          provide: GoogleIdentityService,
          useValue: { configured: true, renderButton, disableAutoSelect: vi.fn() },
        },
      ],
    });
  });

  afterEach(() => {
    Object.assign(proto, original);
    localStorage.clear();
  });

  function open(page: Type<unknown>) {
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigateByUrl').mockResolvedValue(true);
    const fixture = TestBed.createComponent(page);
    fixture.autoDetectChanges();
    const root = fixture.nativeElement as HTMLElement;
    return { fixture, root, navigate, dialog: root.querySelector('dialog')! };
  }

  const heading = (root: HTMLElement) => root.querySelector('#lpModalTitle')!.textContent!.trim();

  it('each opens with its own copy and Google button text, and no password field', async () => {
    const login = open(LoginPage);
    await login.fixture.whenStable();
    expect(heading(login.root)).toBe('Welcome back to JobX');
    expect(renderButton).toHaveBeenLastCalledWith(
      expect.any(HTMLElement),
      'signin_with',
      expect.any(Function),
    );
    expect(login.root.querySelector('input[type=password], form')).toBeNull();
    const legal = [...login.root.querySelectorAll('.lp-legal a')].map((a) =>
      a.getAttribute('href'),
    );
    expect(legal).toEqual(['/terms', '/privacy']);

    const register = open(RegisterPage);
    await register.fixture.whenStable();
    expect(heading(register.root)).toBe('Start your watchlist');
    expect(renderButton).toHaveBeenLastCalledWith(
      expect.any(HTMLElement),
      'signup_with',
      expect.any(Function),
    );
  });

  it("Google's credential is sent to /auth/google, then the app opens", async () => {
    const { fixture, navigate, dialog } = open(RegisterPage);
    await fixture.whenStable();
    const onCredential = renderButton.mock.calls.at(-1)![2] as (idToken: string) => void;
    onCredential('google-id-token');

    const request = TestBed.inject(HttpTestingController).expectOne((r) =>
      r.url.endsWith('/auth/google'),
    );
    expect(request.request.body).toEqual({ idToken: 'google-id-token' });
    request.flush({
      token: 'jwt',
      expiresAt: new Date(Date.now() + 3_600_000).toISOString(),
      userId: 'u1',
      email: 'a@example.com',
    });
    await fixture.whenStable();
    expect(dialog.open).toBe(false);
    expect(navigate).toHaveBeenCalledWith('/dashboard');
  });

  it('Escape goes to the landing page; a click beside the card does nothing', async () => {
    const { fixture, dialog, navigate } = open(RegisterPage);
    await fixture.whenStable();
    dialog.click();
    expect(dialog.open).toBe(true);
    expect(navigate).not.toHaveBeenCalled();

    dialog.dispatchEvent(new Event('cancel', { cancelable: true }));
    expect(navigate).toHaveBeenCalledWith('/');
  });
});
