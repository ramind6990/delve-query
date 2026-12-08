import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { RouterOutlet } from '@angular/router';

import { AuthStore } from './auth';
import { TopBar } from './core/layout/top-bar/top-bar';
import { Toasts } from './core/notices/toasts';

@Component({
  selector: 'app-root',
  imports: [RouterOutlet, TopBar, Toasts],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (auth.authenticated()) {
      <app-top-bar />
    }
    <main><router-outlet /></main>
    <app-toasts />
  `,
  styles: `main { padding: 16px 20px 40px; max-width: 1500px; margin: 0 auto; }`,
})
export class App {
  protected readonly auth = inject(AuthStore);
}
