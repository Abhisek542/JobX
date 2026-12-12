/** Mirrors com.jobx.dto.WatchedCompanyResponse / WatchedCompanyRequest. */
export type AtsPlatform =
  | 'GREENHOUSE'
  | 'LEVER'
  | 'ASHBY'
  | 'WORKABLE'
  | 'SMARTRECRUITERS'
  // Recognised so the add-company dead end can name them. Each becomes
  // watchable (SUPPORTED_PLATFORMS) only in the PR that ships its fetcher.
  | 'WORKDAY'
  | 'RIPPLING'
  | 'BAMBOOHR'
  | 'JOBVITE'
  | 'JAZZHR'
  | 'ICIMS'
  | 'GUSTO'
  // Avature career portals, usually on the customer's own domain. The token is
  // host/portal, e.g. usijobs.deloitte.com/careersusi.
  | 'AVATURE'
  // A single company's own job search, not an ATS: the token is the country
  // the search is narrowed to (Amazon: IND, Capgemini: in-en).
  | 'AMAZON'
  | 'CAPGEMINI'
  // SAP SuccessFactors career sites on the customer's own domain. The token is
  // the hostname, e.g. careers-inc.nttdata.com.
  | 'SUCCESSFACTORS'
  // Cognizant's own careers site, not an ATS: the token is the country (IN).
  | 'COGNIZANT'
  // A company's own careers page, read by the crawler (PR E). The board token
  // is the canonical careers URL. Never offered in the manual form.
  | 'CUSTOM'
  | 'UNSUPPORTED';
export type CompanyStatus = 'ACTIVE' | 'PAUSED' | 'UNSUPPORTED';
export type FetchStatus = 'SUCCESS' | 'FAILED';

export interface WatchedCompanyResponse {
  /** The watch row — what PATCH/DELETE /watchlist/{id} addresses. */
  id: string;
  /**
   * The shared board behind the watch row. This is NOT `id`, and it is the
   * only thing that joins a watch to a MatchResponse — matching them by
   * display name would be a guess.
   */
  companyId: string;
  companyName: string;
  atsPlatform: AtsPlatform;
  boardToken: string;
  status: CompanyStatus;
  lastFetchedAt: string | null;
  /** null = never checked. Added to the backend 2026-08-15. */
  lastFetchStatus: FetchStatus | null;
  createdAt: string;
  /**
   * A board Jobx thinks this company moved to, or null. A proposal only: the
   * watchlist shows a Switch banner and POST /watchlist/{id}/move acts on it.
   */
  movedTo: MovedTo | null;
}

/**
 * Why a move was proposed. FAILING: the board broke and another one turned up.
 * NATIVE_AVAILABLE: a healthy crawled board's careers page now links a real
 * ATS (produced once the custom-page crawler ships).
 */
export type MoveReason = 'FAILING' | 'NATIVE_AVAILABLE';

export interface MovedTo {
  atsPlatform: AtsPlatform;
  boardToken: string;
  boardUrl: string | null;
  reason: MoveReason;
}

/** POST /watchlist/{id}/move: the proposal the user saw and is confirming. */
export interface MoveWatchRequest {
  atsPlatform: AtsPlatform;
  boardToken: string;
}

export interface WatchedCompanyRequest {
  companyName: string;
  atsPlatform: AtsPlatform;
  boardToken: string;
  /**
   * The careers page the board was found on. Sent only for a URL-mode add whose
   * candidate came from that link (source URL or SNIFF), so the backend can
   * look there again if the board later stops working.
   */
  careersUrl?: string;
}

export interface UpdateWatchedCompanyStatusRequest {
  status: CompanyStatus;
}

export interface ManualFetchResponse {
  companyId: string;
  companyName: string;
  checkedAt: string;
  newJobs: number;
  newMatches: number;
}

/** The platforms with a real public API. UNSUPPORTED is never offered. */
export const SUPPORTED_PLATFORMS: readonly AtsPlatform[] = [
  'GREENHOUSE',
  'LEVER',
  'ASHBY',
  'WORKABLE',
  'SMARTRECRUITERS',
  'JAZZHR',
  'GUSTO',
  'RIPPLING',
  'BAMBOOHR',
  'JOBVITE',
  'WORKDAY',
  'AVATURE',
  'AMAZON',
  'CAPGEMINI',
  'SUCCESSFACTORS',
  'COGNIZANT',
];

export const PLATFORM_LABEL: Record<AtsPlatform, string> = {
  GREENHOUSE: 'Greenhouse',
  LEVER: 'Lever',
  ASHBY: 'Ashby',
  WORKABLE: 'Workable',
  SMARTRECRUITERS: 'SmartRecruiters',
  WORKDAY: 'Workday',
  RIPPLING: 'Rippling',
  BAMBOOHR: 'BambooHR',
  JOBVITE: 'Jobvite',
  JAZZHR: 'JazzHR',
  ICIMS: 'iCIMS',
  GUSTO: 'Gusto',
  AVATURE: 'Avature',
  AMAZON: 'Amazon Jobs',
  CAPGEMINI: 'Capgemini Careers',
  SUCCESSFACTORS: 'SuccessFactors',
  COGNIZANT: 'Cognizant Careers',
  CUSTOM: 'Careers page',
  UNSUPPORTED: 'Unsupported board',
};

/**
 * Board-token hints, straight from the mockup's TOKEN_HINTS. Rendered as
 * `url` + bold `token` + `suffix`; `suffix` exists for platforms whose token is
 * a subdomain (JazzHR, BambooHR) rather than a path segment, and `note` for a
 * token that is more than one URL segment (Workday).
 */
export const TOKEN_HINTS: Record<
  string,
  { placeholder: string; url: string; token: string; suffix?: string; note?: string }
> = {
  GREENHOUSE: { placeholder: 'razorpay', url: 'boards.greenhouse.io/', token: 'razorpay' },
  LEVER: { placeholder: 'fampay', url: 'jobs.lever.co/', token: 'fampay' },
  ASHBY: { placeholder: 'sprinto', url: 'jobs.ashbyhq.com/', token: 'sprinto' },
  WORKABLE: { placeholder: 'apna', url: 'apply.workable.com/', token: 'apna' },
  // SmartRecruiters company IDs are usually upper-case and unspaced (PHONEPELIMITED).
  SMARTRECRUITERS: {
    placeholder: 'PHONEPELIMITED',
    url: 'jobs.smartrecruiters.com/',
    token: 'PHONEPELIMITED',
  },
  JAZZHR: {
    placeholder: 'brennancenter',
    url: 'https://',
    token: 'brennancenter',
    suffix: '.applytojob.com',
  },
  // A Gusto board slug is the company name plus a UUID — copy all of it.
  GUSTO: {
    placeholder: 'sage-veterinary-imaging-07e81227-…',
    url: 'jobs.gusto.com/boards/',
    token: 'sage-veterinary-imaging-07e81227-…',
  },
  // Rippling slugs are case-sensitive: 'rippling' is a board, 'Rippling' is not.
  RIPPLING: { placeholder: 'rippling', url: 'ats.rippling.com/', token: 'rippling' },
  // The BambooHR token is the subdomain in front of .bamboohr.com.
  BAMBOOHR: {
    placeholder: 'offdutymanagement',
    url: '',
    token: 'offdutymanagement',
    suffix: '.bamboohr.com/careers',
  },
  JOBVITE: { placeholder: 'egnyte', url: 'jobs.jobvite.com/', token: 'egnyte' },
  // A Workday board needs three parts of its URL, not one: tenant, shard, site.
  WORKDAY: {
    placeholder: 'salesforce/wd12/External_Career_Site',
    url: 'salesforce.wd12.myworkdayjobs.com/',
    token: 'External_Career_Site',
    note: 'Enter it as tenant/wdN/site, e.g. salesforce/wd12/External_Career_Site.',
  },
  // An Avature portal lives on the company's own domain: the token is that host
  // plus the portal name, without the /en_US/ locale segment.
  AVATURE: {
    placeholder: 'usijobs.deloitte.com/careersusi',
    url: 'https://',
    token: 'usijobs.deloitte.com/careersusi',
    suffix: '/SearchJobs',
    note: 'Enter it as host/portal, e.g. usijobs.deloitte.com/careersusi.',
  },
  // Not an ATS: the token is the three-letter country code Amazon searches by.
  AMAZON: {
    placeholder: 'IND',
    url: 'amazon.jobs/en/search?country=',
    token: 'IND',
    note: 'A three-letter country code: IND for India.',
  },
  // Not an ATS: the token is the country site code in Capgemini's careers URL.
  CAPGEMINI: {
    placeholder: 'in-en',
    url: 'capgemini.com/',
    token: 'in-en',
    suffix: '/careers',
  },
  // A SuccessFactors career site lives on the company's own domain: the token
  // is just that hostname.
  SUCCESSFACTORS: {
    placeholder: 'careers-inc.nttdata.com',
    url: 'https://',
    token: 'careers-inc.nttdata.com',
    suffix: '/search/',
    note: 'Just the hostname, e.g. careers-inc.nttdata.com.',
  },
  // Not an ATS: the token is the two-letter country Cognizant's site is narrowed to.
  COGNIZANT: {
    placeholder: 'IN',
    url: '',
    token: 'IN',
    note: 'A two-letter country code: IN for India.',
  },
};

// --------------------------------------------------------------------------
// Add-company resolution
//
// A user knows their employer's name and, with effort, its careers URL. Nobody
// knows an "ATS platform" or a "board token" — and the token is often not the
// company name at all (Razorpay's is razorpaysoftwareprivatelimited). These
// types back the flow that works the board out for them.
// --------------------------------------------------------------------------

/** How a candidate board was found. Mirrors com.jobx.resolve.CompanyResolver.Source. */
export type ResolveSource = 'CATALOG' | 'URL' | 'SNIFF' | 'PROBE' | 'CRAWL';

/**
 * One board Jobx believes matches what the user typed, with its evidence.
 *
 * `jobCount` and `sampleTitles` are not decoration. Everything except a CATALOG
 * hit is derived — read off a careers page, or guessed from a slug and then
 * checked — so the card shows real roles and the user confirms. `jobCount: 0`
 * appears only for a URL or SNIFF board on a platform that 404s unknown tokens
 * (Greenhouse, Lever, Ashby), where the board provably exists and the card says
 * "No open roles right now". Anywhere else two platforms answer a token that was
 * never theirs with a cheerful empty 200, and Workable even echoes back the
 * right company name, so a live posting is the only trustworthy signal.
 */
export interface ResolvedBoardResponse {
  source: ResolveSource;
  atsPlatform: AtsPlatform;
  boardToken: string;
  companyName: string;
  boardUrl: string;
  jobCount: number;
  sampleTitles: string[];
  alreadyWatched: boolean;
}

export interface ResolveResponse {
  candidates: ResolvedBoardResponse[];
  /**
   * Set when the careers page named an ATS but never named the board — a
   * client-rendered board, or a host that only appears in a CSP header. Lets the
   * dead end say something more useful than "not found".
   */
  platformHint: AtsPlatform | null;
  /**
   * Set when the last-resort crawl of the careers page was refused rather than
   * merely empty: BOT_PROTECTED (a challenge wall, never bypassed) or
   * ROBOTS_DISALLOWED. Null otherwise.
   */
  crawlBlocked?: CrawlBlocked | null;
}

export type CrawlBlocked = 'BOT_PROTECTED' | 'ROBOTS_DISALLOWED';

/**
 * How the user asked to look a company up. Mirrors com.jobx.enums.ResolveMode.
 * NAME: catalog, then slug probing; never fetches a page.
 * URL: read the link, sniff the careers page, then probe on the domain label.
 */
export type ResolveMode = 'NAME' | 'URL';

export interface ResolveRequest {
  mode: ResolveMode;
  query: string;
}

/** A board Jobx already knows — offered as the user types, with no network call. */
export interface CompanySearchResponse {
  companyId: string;
  companyName: string;
  atsPlatform: AtsPlatform;
  boardToken: string;
  alreadyWatched: boolean;
}

/** One featured company in GET /companies/catalog (com.jobx.dto.CatalogCompanyResponse). */
export type CatalogCompany = CompanySearchResponse;

/**
 * GET /companies/catalog. `curated` is the backend's jobx.catalog.curated flag:
 * true during the beta, when users choose from this list instead of adding
 * their own boards.
 */
export interface CatalogResponse {
  curated: boolean;
  companies: CatalogCompany[];
}

export interface UnsupportedBoardReportRequest {
  query: string;
  platformHint: AtsPlatform | null;
  /** The mode the dead end happened in, so demand splits by kind. */
  mode: ResolveMode | null;
}

/** Explains where a candidate came from, in the user's terms rather than ours. */
export const SOURCE_LABEL: Record<ResolveSource, string> = {
  CATALOG: 'Already tracked by JobX',
  URL: 'From the link you pasted',
  SNIFF: 'Found on their careers page',
  PROBE: 'Matched to their job board',
  CRAWL: 'Read from their careers page',
};
