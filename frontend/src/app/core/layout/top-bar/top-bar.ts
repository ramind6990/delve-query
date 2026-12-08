import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router, RouterLink, RouterLinkActive } from '@angular/router';
import { filter, map } from 'rxjs';

import { AuthStore } from '../../../auth';
import { FlowStore } from '../../../features/harvest-flow/store/flow.store';
import { Icon } from '../../../shared/ui/icon/icon';

/**
 * Brand, page tabs, the logged-in user and logout. For ADMIN also the datasource picker, the admin tabs and what the
 * backend is busy with. The FlowStore polls admin-only endpoints from the moment it exists, so it is only created for
 * an ADMIN (the bar exists only while logged in, and logging out reloads the page).
 */
@Component({
  selector: 'app-top-bar',
  imports: [RouterLink, RouterLinkActive, Icon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './top-bar.html',
  styleUrl: './top-bar.scss',
})
export class TopBar {
  protected readonly auth = inject(AuthStore);
  protected readonly flow = this.auth.isAdmin() ? inject(FlowStore) : null;

  private readonly router = inject(Router);
  private readonly url = toSignal(
    this.router.events.pipe(
      filter((e): e is NavigationEnd => e instanceof NavigationEnd),
      map((e) => e.urlAfterRedirects),
    ),
    { initialValue: this.router.url },
  );
  /** The Chat tab shows only away from the chat. */
  protected readonly onChat = computed(() => this.url().split(/[?#]/)[0] === '/chat');

  /** Only the active datasource for now; switching comes with more of them. */
  protected readonly datasources = computed(() => {
    const name = this.flow?.overview()?.datasource;
    return name ? [name] : [];
  });
  /** The Data map needs the finished metadata harvest of the active datasource. */
  protected readonly mapReady = computed(() => this.flow?.overview()?.metadata.status === 'done');
  protected readonly openQuestions = computed(() => this.flow?.overview()?.resolution.openQuestions ?? 0);
  protected readonly busyText = computed(() => {
    const busy = this.flow?.busy();
    if (!busy) return '';
    if (busy.kind === 'harvest') return 'Harvesting metadata';
    if (busy.kind === 'documents') return 'Generating documents';
    return `${busy.mode === 'resolve' ? 'Resolving' : 'Labeling'} ${busy.schema}.${busy.relation}`;
  });
}
