import { Routes } from '@angular/router';
import { authGuard, guestGuard, guestMatch } from './core/guards/auth.guard';

/**
 * /dashboard is the focused feed and the default redirect (uiux_plan.md §6).
 * Everything except the landing page, the two auth pages and the two legal
 * pages (/privacy, /terms) sits behind authGuard and inside the shell.
 */
export const routes: Routes = [
  {
    // Signed-out visitors get the landing page at `/`; guestMatch lets a
    // signed-in user fall through to the shell's redirect to /dashboard.
    path: '',
    pathMatch: 'full',
    canMatch: [guestMatch],
    title: 'JobX · See the role before the rush',
    loadComponent: () => import('./features/landing/landing.page').then((m) => m.LandingPage),
  },
  {
    path: 'login',
    canActivate: [guestGuard],
    title: 'Sign in · JobX',
    loadComponent: () => import('./features/auth/login.page').then((m) => m.LoginPage),
  },
  {
    path: 'register',
    canActivate: [guestGuard],
    title: 'Create account · JobX',
    loadComponent: () => import('./features/auth/register.page').then((m) => m.RegisterPage),
  },
  {
    // Public on purpose: Google's OAuth consent screen links to both.
    path: 'privacy',
    title: 'Privacy policy · JobX',
    data: { doc: 'privacy' },
    loadComponent: () => import('./features/legal/legal.page').then((m) => m.LegalPage),
  },
  {
    path: 'terms',
    title: 'Terms of service · JobX',
    data: { doc: 'terms' },
    loadComponent: () => import('./features/legal/legal.page').then((m) => m.LegalPage),
  },
  {
    path: '',
    canActivate: [authGuard],
    loadComponent: () => import('./shared/layout/app-shell').then((m) => m.AppShell),
    children: [
      {
        path: 'dashboard',
        title: 'Dashboard · JobX',
        loadComponent: () =>
          import('./features/dashboard/dashboard.page').then((m) => m.DashboardPage),
      },
      {
        path: 'matches',
        title: 'Matches · JobX',
        loadComponent: () => import('./features/matches/matches.page').then((m) => m.MatchesPage),
      },
      {
        path: 'watchlist',
        title: 'Watchlist · JobX',
        loadComponent: () =>
          import('./features/watchlist/watchlist.page').then((m) => m.WatchlistPage),
      },
      {
        path: 'profile',
        title: 'Profile · JobX',
        loadComponent: () => import('./features/profile/profile.page').then((m) => m.ProfilePage),
      },
      { path: '', pathMatch: 'full', redirectTo: 'dashboard' },
    ],
  },
  { path: '**', redirectTo: '' },
];
