import { InjectionToken } from '@angular/core';
import { environment } from '../../../environments/environment';

/**
 * Backend origin, from the build's environment file (localhost:8080 in dev,
 * the Render URL in production). The backend's CORS allow-list must contain the
 * frontend's origin — a CORS failure means the origin changed, not that CORS is
 * missing (uiux_plan.md §11).
 */
export const API_BASE_URL = new InjectionToken<string>('API_BASE_URL', {
  providedIn: 'root',
  factory: () => environment.apiBase,
});
