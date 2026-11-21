/**
 * Production environment (Vercel → Render). If the Render URL changes, update
 * the deploy workflow's smoke URLs with it; if the Vercel URL changes, update the
 * backend's JOBX_CORS_ORIGINS (production-deployment.md §5).
 */
export const environment = {
  apiBase: 'https://jobx-api.onrender.com',
};
