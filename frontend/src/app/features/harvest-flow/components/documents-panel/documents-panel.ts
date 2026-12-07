import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';

import { Icon } from '../../../../shared/ui/icon/icon';
import { Metric } from '../../../../shared/ui/metric/metric';
import { StatusBadge } from '../../../../shared/ui/status-badge/status-badge';
import { ClockPipe, CountPipe, DurationPipe } from '../../../../shared/util/format.pipe';
import { FlowStore } from '../../store/flow.store';

/** Step 4: table cards and embeddings for the finished tables. */
@Component({
  selector: 'app-documents-panel',
  imports: [Icon, Metric, StatusBadge, ClockPipe, CountPipe, DurationPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './documents-panel.html',
})
export class DocumentsPanel {
  protected readonly store = inject(FlowStore);
  protected readonly step = computed(() => this.store.overview()?.documents ?? null);
  protected readonly canGenerate = computed(() => {
    const status = this.step()?.status;
    return !this.store.busy() && (status === 'todo' || status === 'failed' || status === 'done');
  });
}
