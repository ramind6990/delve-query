import { ChangeDetectionStrategy, Component, inject, input, signal } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router } from '@angular/router';

import { AuthStore, safeReturnUrl } from '../../auth';
import { apiErrorMessage } from '../../core/http/api-error';
import { Icon } from '../../shared/ui/icon/icon';

/** Username and password; on success back to where the user was going, else the chat. */
@Component({
  selector: 'app-login-page',
  imports: [ReactiveFormsModule, Icon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <form class="card login" [formGroup]="form" (ngSubmit)="submit()">
      <div class="brand">
        <app-icon name="database" [size]="20" />
        <span class="name">delve-query</span>
      </div>
      <p class="muted sub">Log in to continue</p>

      @if (expired() && !error()) {
        <div class="banner tone-warning">Your session expired. Log in again.</div>
      }

      <label for="username">Username</label>
      <input id="username" type="text" formControlName="username" autocomplete="username" autofocus />

      <label for="password">Password</label>
      <input id="password" type="password" formControlName="password" autocomplete="current-password" />

      @if (error()) {
        <p class="error" role="alert"><app-icon name="alert" [size]="14" /> {{ error() }}</p>
      }

      <button type="submit" class="primary" [disabled]="pending()">
        @if (pending()) {
          <app-icon name="loader" [size]="14" />
        } @else {
          <app-icon name="login" [size]="14" />
        }
        Log in
      </button>
    </form>
  `,
  styles: `
    :host { display: flex; justify-content: center; padding-top: 12vh; }
    .login { width: 340px; padding: 24px; display: flex; flex-direction: column; }
    .brand { display: flex; align-items: center; gap: 8px; color: var(--accent); }
    .name { font-weight: 600; font-size: 18px; color: var(--text); }
    .sub { margin: 4px 0 18px; font-size: 13px; }
    .banner { margin-bottom: 12px; }
    label { font-size: 13px; color: var(--text-secondary); margin-bottom: 4px; }
    input { margin-bottom: 12px; }
    .error { display: flex; align-items: center; gap: 6px; margin: -4px 0 12px; font-size: 13px; color: var(--danger); }
    button { display: inline-flex; align-items: center; justify-content: center; gap: 6px; height: 34px; margin-top: 4px; }
  `,
})
export class LoginPage {
  /** Query parameters (component input binding). */
  readonly returnUrl = input<string>();
  readonly expired = input<string>();

  private readonly auth = inject(AuthStore);
  private readonly router = inject(Router);

  protected readonly form = inject(NonNullableFormBuilder).group({
    username: ['', Validators.required],
    password: ['', Validators.required],
  });
  protected readonly pending = signal(false);
  protected readonly error = signal('');

  constructor() {
    this.form.valueChanges.subscribe(() => this.error.set(''));
  }

  protected async submit(): Promise<void> {
    if (this.pending()) return;
    const { username, password } = this.form.getRawValue();
    if (!username.trim() || !password) {
      this.error.set('Enter your username and password.');
      return;
    }
    this.pending.set(true);
    try {
      await this.auth.login(username.trim(), password);
      await this.router.navigateByUrl(safeReturnUrl(this.returnUrl()));
    } catch (error) {
      this.error.set(apiErrorMessage(error));
    } finally {
      this.pending.set(false);
    }
  }
}
