import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import { API_BASE_URL } from './api-base';
import {
  CatalogResponse,
  CompanySearchResponse,
  CompanyStatus,
  ManualFetchResponse,
  MoveWatchRequest,
  ResolveRequest,
  ResolveResponse,
  ResolvedBoardResponse,
  UnsupportedBoardReportRequest,
  WatchedCompanyRequest,
  WatchedCompanyResponse,
} from '../models/watchlist.model';

@Injectable({ providedIn: 'root' })
export class WatchlistApi {
  private readonly http = inject(HttpClient);
  private readonly base = inject(API_BASE_URL);

  list(): Observable<WatchedCompanyResponse[]> {
    return this.http.get<WatchedCompanyResponse[]>(`${this.base}/watchlist`);
  }

  /**
   * Boards Jobx already knows, for the typeahead. No network call happens on the
   * backend either — it searches the companies table, which since V4 is a
   * registry of boards somebody has already proven real.
   */
  searchCompanies(query: string): Observable<CompanySearchResponse[]> {
    return this.http.get<CompanySearchResponse[]>(`${this.base}/companies/search`, {
      params: { q: query },
    });
  }

  /**
   * The featured companies the beta picker offers, and whether the backend is
   * in curated mode. Database only on the backend; no ATS call.
   */
  catalog(): Observable<CatalogResponse> {
    return this.http.get<CatalogResponse>(`${this.base}/companies/catalog`);
  }

  /**
   * Works out the ATS board behind a company name (`NAME` mode) or a careers
   * page link (`URL` mode).
   *
   * Read-only: this proposes boards with live job titles attached, and `add()`
   * below is what actually starts watching one. An empty candidate list is a
   * normal 200 — plenty of companies are on a portal with no public API. A 400
   * means the input itself was refused (`invalid_url`: not a link in URL mode,
   * or a link Jobx won't fetch), which is the one failure the user can act on.
   */
  resolve(request: ResolveRequest): Observable<ResolveResponse> {
    return this.http.post<ResolveResponse>(`${this.base}/watchlist/resolve`, request);
  }

  /**
   * The confirm-step evidence for one board picked from the typeahead: real job
   * count, sample titles and board link. A 404 means the board is unknown or has
   * nothing live — worth a full `resolve()` by name, since the company may have
   * moved to another ATS.
   */
  resolveCatalog(companyId: string): Observable<ResolvedBoardResponse> {
    return this.http.get<ResolvedBoardResponse>(
      `${this.base}/watchlist/resolve/catalog/${companyId}`,
    );
  }

  /**
   * Records a company Jobx could not resolve, so the answer to "which ATS do we
   * support next" comes from demand rather than guesswork. Fire-and-forget.
   */
  reportUnsupported(request: UnsupportedBoardReportRequest): Observable<void> {
    return this.http.post<void>(`${this.base}/watchlist/unsupported`, request);
  }

  /** 201 on success · 409 when this ATS + token is already watched. */
  add(request: WatchedCompanyRequest): Observable<WatchedCompanyResponse> {
    return this.http.post<WatchedCompanyResponse>(`${this.base}/watchlist`, request);
  }

  updateStatus(id: string, status: CompanyStatus): Observable<WatchedCompanyResponse> {
    return this.http.patch<WatchedCompanyResponse>(`${this.base}/watchlist/${id}`, { status });
  }

  remove(id: string): Observable<void> {
    return this.http.delete<void>(`${this.base}/watchlist/${id}`);
  }

  /**
   * Switch this watch to the board Jobx proposed in `movedTo`. Same watch id
   * comes back, pointing at the new board. 409 when that proposal is gone or the
   * new board has no open roles right now.
   */
  move(id: string, request: MoveWatchRequest): Observable<WatchedCompanyResponse> {
    return this.http.post<WatchedCompanyResponse>(`${this.base}/watchlist/${id}/move`, request);
  }

  /**
   * Manual "Check now". Four distinct failures the UI must keep distinct:
   * 404 not owned · 409 not ACTIVE · 429 cooldown · 502 board unreachable.
   * The 502 must never collapse into "no new roles" (uiux_plan.md §8).
   */
  fetchNow(id: string): Observable<ManualFetchResponse> {
    return this.http.post<ManualFetchResponse>(`${this.base}/watchlist/${id}/fetch`, {});
  }
}
