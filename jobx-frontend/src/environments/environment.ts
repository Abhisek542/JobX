/**
 * Dev/test environment. `ng build --configuration production` swaps this file
 * for environment.prod.ts (angular.json `fileReplacements`).
 *
 * googleClientId: the OAuth 2.0 Web client id from Google Cloud Console
 * (….apps.googleusercontent.com). Public, not a secret, and the same value as
 * the backend's JOBX_GOOGLE_CLIENT_ID. Its authorized JavaScript origins must
 * include http://localhost:4200. Empty = the sign-in card says Google sign-in
 * isn't configured.
 */
export const environment = {
  apiBase: 'http://localhost:8080',
  googleClientId: '636625194620-1okvmffgrp68geah49o071283a9n2lh5.apps.googleusercontent.com',
};
