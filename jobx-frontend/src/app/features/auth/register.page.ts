import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { ActivatedRoute } from '@angular/router';
import { AuthModal } from '../landing/auth-modal';

/** The same card as /login (see LoginPage), opened on its Create account tab. */
@Component({
  selector: 'app-register-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [AuthModal],
  template: `
    <div class="lp">
      <app-lp-auth-modal [pageMode]="true" initialMode="register" [nextUrl]="nextParam()" />
    </div>
  `,
})
export class RegisterPage {
  private readonly route = inject(ActivatedRoute);

  protected nextParam(): string | null {
    return this.route.snapshot.queryParamMap.get('next');
  }
}
