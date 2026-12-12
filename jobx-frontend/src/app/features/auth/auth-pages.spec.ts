import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Type } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LoginPage } from './login.page';
import { RegisterPage } from './register.page';

/** docs/ui-audit.md L2: /login and /register are one card, opened on different tabs. */
describe('sign-in and create-account pages', () => {
  const proto = HTMLDialogElement.prototype;
  const original = { showModal: proto.showModal, close: proto.close };

  beforeEach(() => {
    // jsdom has no modal dialogs.
    proto.showModal = function () {
      this.open = true;
    };
    proto.close = function () {
      this.open = false;
    };
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])],
    });
  });

  afterEach(() => Object.assign(proto, original));

  function open(page: Type<unknown>) {
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigateByUrl').mockResolvedValue(true);
    const fixture = TestBed.createComponent(page);
    fixture.autoDetectChanges();
    const root = fixture.nativeElement as HTMLElement;
    return { fixture, root, navigate, dialog: root.querySelector('dialog')! };
  }

  const tab = (root: HTMLElement) =>
    root.querySelector('[role=tab][aria-selected=true]')!.textContent!.trim();

  it('each opens on its own tab', async () => {
    const login = open(LoginPage);
    await login.fixture.whenStable();
    expect(tab(login.root)).toBe('Sign in');

    const register = open(RegisterPage);
    await register.fixture.whenStable();
    expect(tab(register.root)).toBe('Create account');
    expect(register.root.querySelector('#lpPass')!.getAttribute('maxlength')).toBe('72');
  });

  it('the create-account page registers, not signs in', async () => {
    const { fixture, root } = open(RegisterPage);
    await fixture.whenStable();
    const fill = (id: string, value: string) => {
      const input = root.querySelector<HTMLInputElement>(id)!;
      input.value = value;
      input.dispatchEvent(new Event('input'));
    };
    fill('#lpEmail', 'a@example.com');
    fill('#lpPass', 'longenough');
    root.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }));
    const request = TestBed.inject(HttpTestingController).expectOne((r) =>
      r.url.endsWith('/auth/register'),
    );
    expect(request.request.body).toEqual({ email: 'a@example.com', password: 'longenough' });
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
