import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';

import { statusLook } from '../../../../shared/ui/status-badge/status-tone';
import { CountPipe } from '../../../../shared/util/format.pipe';
import { FlowStore } from '../../store/flow.store';
import { RunDetail } from '../run-detail/run-detail';
import { TableList } from '../table-list/table-list';

/** Step 2: every table, parents first, labeled one at a time by the agent. */
@Component({
  selector: 'app-labeling-panel',
  imports: [TableList, RunDetail, CountPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './labeling-panel.html',
})
export class LabelingPanel {
  protected readonly store = inject(FlowStore);

  protected readonly counts = computed(() =>
    Object.entries(this.store.overview()?.labeling.counts ?? {})
      .filter(([, n]) => n > 0)
      .map(([status, n]) => ({ status, n, look: statusLook(status) })),
  );
}
