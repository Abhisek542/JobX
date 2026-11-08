import { inject } from '@angular/core';
import { CanActivateFn, CanMatchFn, Router } from '@angular/router';
import { AuthStore } from '../services/auth.store';

/** Everything behind the shell requires a live, unexpired token. */
export const authGuard: CanActivateFn = (_route, state) => {
  const auth = inject(AuthStore);
  const router = inject(Router);

  if (auth.isAuthenticated()) return true;

  return router.createUrlTree(['/login'], { queryParams: { next: state.url } });
};

/**
 * `/` is the public landing page for a signed-out visitor only. A canMatch
 * (not canActivate) guard, so a signed-in user's `/` simply falls through to
 * the next route — the shell, which redirects to /dashboard.
 */
export const guestMatch: CanMatchFn = () => !inject(AuthStore).isAuthenticated();

/** Keeps a signed-in user off /login and /register. */
export const guestGuard: CanActivateFn = () => {
  const auth = inject(AuthStore);
  const router = inject(Router);

  return auth.isAuthenticated() ? router.createUrlTree(['/dashboard']) : true;
};
