import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';
import { RouterLink } from '@angular/router';

import { StatusBadge } from '../../../../shared/ui/status-badge/status-badge';
import { CountPipe } from '../../../../shared/util/format.pipe';
import { TableRow } from '../../flow.models';

/** Tables of a step in run order, with status and token use. The table being worked on is highlighted. */
@Component({
  selector: 'app-table-list',
  imports: [StatusBadge, CountPipe, RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './table-list.html',
})
export class TableList {
  readonly rows = input.required<TableRow[]>();
  readonly variant = input<'labeling' | 'resolution'>('labeling');
  readonly busyKey = input<string | null>(null);
  readonly selectedKey = input<string | null>(null);
  readonly pick = output<string>();

  protected statusLabel(row: TableRow): string | undefined {
    return row.status === 'waiting' ? `waiting · ${row.open} q` : undefined;
  }
}
