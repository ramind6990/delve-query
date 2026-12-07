import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { RouterLink } from '@angular/router';

import { Icon } from '../../../../shared/ui/icon/icon';
import { FlowStore } from '../../store/flow.store';
import { RunDetail } from '../run-detail/run-detail';
import { TableList } from '../table-list/table-list';

/** Step 3: tables with escalated questions. Answers come from the Questions tab; ready tables get a resolve run. */
@Component({
  selector: 'app-resolution-panel',
  imports: [TableList, RunDetail, Icon, RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './resolution-panel.html',
})
export class ResolutionPanel {
  protected readonly store = inject(FlowStore);
}
