import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import { AuthModal } from '../landing/auth-modal';

/**
 * Route entry point for the redesigned sign-in card.
 *
 * AuthModal is also used by the public landing page. In this route it is
 * opened immediately and rendered inside the landing surface so it keeps the
 * same visual treatment and form behavior in both entry points.
 */
@Component({
  selector: 'app-login-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [AuthModal],
  template: `
    <div class="lp">
      <app-lp-auth-modal [pageMode]="true" [nextUrl]="nextParam()" />
    </div>
  `,
})
export class LoginPage {
  private readonly route = inject(ActivatedRoute);

  protected nextParam(): string | null {
    return this.route.snapshot.queryParamMap.get('next');
  }
}
