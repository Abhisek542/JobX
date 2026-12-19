import { Injectable } from '@angular/core';
import { environment } from '../../../environments/environment';

const GIS_SRC = 'https://accounts.google.com/gsi/client';

/** The slice of Google Identity Services (window.google.accounts.id) we use. */
interface GoogleAccountsId {
  initialize(config: {
    client_id: string;
    callback: (response: { credential?: string }) => void;
    ux_mode?: 'popup' | 'redirect';
    auto_select?: boolean;
    cancel_on_tap_outside?: boolean;
  }): void;
  renderButton(parent: HTMLElement, options: Record<string, unknown>): void;
  disableAutoSelect(): void;
}

declare global {
  interface Window {
    google?: { accounts?: { id?: GoogleAccountsId } };
  }
}

export type GoogleButtonText = 'signin_with' | 'signup_with' | 'continue_with';

/** GIS accepts button widths from 200 to 400 px. */
const GIS_MIN_WIDTH = 200;
const GIS_MAX_WIDTH = 400;

/**
 * The button fills its host, so it lines up with the card's text column at any
 * screen size. GIS draws at a fixed pixel width, so callers re-render when the
 * host's width changes (see AuthModal).
 */
export function googleButtonWidth(hostWidth: number): number {
  return Math.round(Math.min(GIS_MAX_WIDTH, Math.max(GIS_MIN_WIDTH, hostWidth || 320)));
}

/**
 * Google Identity Services (new-features-plan.md §1.3). Loads Google's script
 * once, on first use rather than at boot, and renders Google's own button.
 * Clicking it opens Google's popup; the ID token it returns ("credential") is
 * what POST /auth/google takes. No redirect URIs and no client secret.
 *
 * GIS keeps one callback per page, so the latest renderButton caller owns it.
 */
@Injectable({ providedIn: 'root' })
export class GoogleIdentityService {
  private loading: Promise<GoogleAccountsId> | null = null;
  private onCredential: (idToken: string) => void = () => undefined;

  /** False until the OAuth client id is filled in environment*.ts. */
  readonly configured = !!environment.googleClientId;

  /**
   * Renders the "Sign in with Google" button into `host`. Resolves once it is
   * drawn; rejects if Google's script can't load (offline, blocked).
   */
  async renderButton(
    host: HTMLElement,
    text: GoogleButtonText,
    onCredential: (idToken: string) => void,
  ): Promise<void> {
    const gis = await this.load();
    this.onCredential = onCredential;
    host.replaceChildren();
    gis.renderButton(host, {
      type: 'standard',
      theme: 'filled_black',
      size: 'large',
      shape: 'pill',
      text,
      logo_alignment: 'left',
      width: googleButtonWidth(host.clientWidth),
    });
  }

  /** On sign-out: stops One Tap from silently picking the same account next time. */
  disableAutoSelect(): void {
    window.google?.accounts?.id?.disableAutoSelect();
  }

  private load(): Promise<GoogleAccountsId> {
    if (!this.configured) {
      return Promise.reject(new Error('Google sign-in is not configured'));
    }
    this.loading ??= new Promise<GoogleAccountsId>((resolve, reject) => {
      const ready = () => {
        const id = window.google?.accounts?.id;
        if (!id) {
          reject(new Error('Google sign-in failed to load'));
          return;
        }
        id.initialize({
          client_id: environment.googleClientId,
          callback: (response) => {
            if (response.credential) this.onCredential(response.credential);
          },
          ux_mode: 'popup',
          auto_select: false,
          cancel_on_tap_outside: true,
        });
        resolve(id);
      };

      if (window.google?.accounts?.id) {
        ready();
        return;
      }
      const script = document.createElement('script');
      script.src = GIS_SRC;
      script.async = true;
      script.defer = true;
      script.onload = ready;
      script.onerror = () => reject(new Error('Google sign-in failed to load'));
      document.head.appendChild(script);
    }).catch((error: unknown) => {
      this.loading = null; // let a later attempt retry the script
      throw error;
    });
    return this.loading;
  }
}
