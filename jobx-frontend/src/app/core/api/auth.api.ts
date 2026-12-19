import { HttpClient, HttpHeaders } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { API_BASE_URL } from './api-base';
import { AuthResponse, GoogleSignInRequest } from '../models/auth.model';

@Injectable({ providedIn: 'root' })
export class AuthApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);

  /**
   * Google-only sign-in (and sign-up on first use). 200 · 401 token refused or
   * Google email unverified · 409 email belongs to another account · 429 (per IP)
   * · 503 Google sign-in not configured / Google unreachable.
   */
  google(request: GoogleSignInRequest): Observable<AuthResponse> {
    return this.http.post<AuthResponse>(`${this.base}/auth/google`, request);
  }

  /**
   * 204 · revokes every token this user holds, server-side. The token is passed
   * in rather than read by authInterceptor, which skips /auth/ URLs and runs
   * after the session has already been cleared.
   */
  logout(token: string): Observable<void> {
    return this.http.post<void>(`${this.base}/auth/logout`, null, {
      headers: new HttpHeaders({ Authorization: `Bearer ${token}` }),
    });
  }
}
