import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';

import { HARVEST_STAGES } from '../../../../services/api';
import { Icon, IconName } from '../../../../shared/ui/icon/icon';
import { StatusBadge } from '../../../../shared/ui/status-badge/status-badge';
import { ClockPipe, DurationPipe, HumanizePipe } from '../../../../shared/util/format.pipe';
import { FlowStore } from '../../store/flow.store';

interface StageView {
  key: string;
  state: 'done' | 'running' | 'failed' | 'pending';
  icon: IconName;
}

/** Step 1: the five harvest stages of the latest metadata run. */
@Component({
  selector: 'app-metadata-panel',
  imports: [Icon, StatusBadge, ClockPipe, DurationPipe, HumanizePipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './metadata-panel.html',
  styleUrl: './metadata-panel.scss',
})
export class MetadataPanel {
  protected readonly store = inject(FlowStore);
  protected readonly run = computed(() => this.store.overview()?.metadata.run ?? null);

  protected readonly stages = computed<StageView[]>(() => {
    const run = this.run();
    const reached = run ? HARVEST_STAGES.indexOf(run.stage as (typeof HARVEST_STAGES)[number]) : -1;
    return HARVEST_STAGES.map((key, i) => {
      let state: StageView['state'] = 'pending';
      if (run?.status === 'done' || i < reached) state = 'done';
      else if (i === reached) state = run?.status === 'failed' ? 'failed' : 'running';
      const icon: IconName = state === 'done' ? 'check' : state === 'running' ? 'loader'
        : state === 'failed' ? 'alert' : 'circle';
      return { key, state, icon };
    });
  });
}
