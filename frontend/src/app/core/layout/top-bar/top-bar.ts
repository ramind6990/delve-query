import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';
import { RouterLink, RouterLinkActive } from '@angular/router';

import { FlowStore } from '../../../features/harvest-flow/store/flow.store';
import { Icon } from '../../../shared/ui/icon/icon';

/** Brand, datasource picker, page tabs, and what the backend is busy with. */
@Component({
  selector: 'app-top-bar',
  imports: [RouterLink, RouterLinkActive, Icon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './top-bar.html',
  styleUrl: './top-bar.scss',
})
export class TopBar {
  protected readonly flow = inject(FlowStore);
  /** Only the active datasource for now; switching comes with more of them. */
  protected readonly datasources = computed(() => {
    const name = this.flow.overview()?.datasource;
    return name ? [name] : [];
  });
  protected readonly openQuestions = computed(() => this.flow.overview()?.resolution.openQuestions ?? 0);
  protected readonly busyText = computed(() => {
    const busy = this.flow.busy();
    if (!busy) return '';
    if (busy.kind === 'harvest') return 'Harvesting metadata';
    if (busy.kind === 'documents') return 'Generating documents';
    return `${busy.mode === 'resolve' ? 'Resolving' : 'Labeling'} ${busy.schema}.${busy.relation}`;
  });
}
