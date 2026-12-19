/**
 * Production environment (Vercel → Render). If the Render URL changes, update
 * the API_URL repository variable (read by deploy.yml and keepalive.yml) and the
 * cron-job.org job with it; if the Vercel URL changes, update the backend's
 * JOBX_CORS_ORIGINS (production-deployment.md §5, cron-plan.md §4) and the
 * Google OAuth client's authorized JavaScript origins.
 *
 * googleClientId must equal the backend's JOBX_GOOGLE_CLIENT_ID (public, not a
 * secret). Fill it in before deploying: empty means nobody can sign in.
 */
export const environment = {
  apiBase: 'https://jobx-api-m0rn.onrender.com',
  googleClientId: '636625194620-1okvmffgrp68geah49o071283a9n2lh5.apps.googleusercontent.com',
};
