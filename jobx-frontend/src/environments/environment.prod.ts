/**
 * Production environment (Vercel → Render). If the Render URL changes, update
 * the API_URL repository variable (read by deploy.yml and keepalive.yml) and the
 * cron-job.org job with it; if the Vercel URL changes, update the backend's
 * JOBX_CORS_ORIGINS (production-deployment.md §5, cron-plan.md §4).
 */
export const environment = {
  apiBase: 'https://jobx-api-m0rn.onrender.com',
};
