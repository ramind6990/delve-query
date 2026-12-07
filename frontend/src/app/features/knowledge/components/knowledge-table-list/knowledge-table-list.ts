import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';

import { KnowledgeTable } from '../../../../services/api';
import { Icon } from '../../../../shared/ui/icon/icon';
import { tableKey } from '../../../../shared/util/table-key';

/** The sidebar: tables the harvest knows something about, with their fact counts and a name filter. */
@Component({
  selector: 'app-knowledge-table-list',
  imports: [Icon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="title">Tables</div>
    <input type="text" class="filter" placeholder="Filter" aria-label="Filter tables"
           [value]="filter()" (input)="filterChange.emit($any($event.target).value)" />
    @for (t of tables(); track key(t)) {
      <button type="button" class="row" [class.selected]="key(t) === selectedKey()"
              [attr.aria-current]="key(t) === selectedKey()" (click)="pick.emit(key(t))">
        <app-icon name="table" />
        <span class="name" [title]="key(t)">{{ t.relationName }}
          @if (t.schemaName !== 'public') {
            <span class="muted">{{ t.schemaName }}</span>
          }
        </span>
        @if (t.reviewCount || t.pendingCount) {
          <span class="dot" [title]="t.reviewCount + ' to review, ' + t.pendingCount + ' pending'"></span>
        }
        <span class="count" [title]="t.factCount + ' facts, ' + t.evidenceCount + ' evidence'">{{ t.factCount }}</span>
      </button>
    } @empty {
      <div class="none">No table matches.</div>
    }
    <div class="foot">{{ total() }} tables · {{ facts() }} facts · {{ evidence() }} evidence</div>
  `,
  styles: `
    :host { display: flex; flex-direction: column; gap: 2px; padding: 10px 8px; }
    .title { font-size: 12px; color: var(--text-muted); padding: 2px 8px 6px; }
    .filter { height: 28px; font-size: 13px; margin: 0 0 6px; }
    .row {
      display: flex; align-items: center; gap: 8px; width: 100%; padding: 6px 8px;
      border: 0; background: transparent; text-align: left;
    }
    .row:hover { background: var(--surface-muted); }
    .row.selected { background: var(--accent-bg); }
    .row app-icon { color: var(--text-muted); }
    .name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; font-family: var(--font-mono); font-size: 13px; }
    .count { font-size: 12px; color: var(--text-muted); font-variant-numeric: tabular-nums; }
    .dot { width: 6px; height: 6px; border-radius: 50%; background: var(--warning); flex: none; }
    .none { padding: 8px; font-size: 12px; color: var(--text-muted); }
    .foot {
      margin-top: 8px; padding: 10px 8px 2px; border-top: 1px solid var(--border);
      font-size: 12px; line-height: 1.5; color: var(--text-secondary);
    }
  `,
})
export class KnowledgeTableList {
  readonly tables = input.required<KnowledgeTable[]>();
  readonly selectedKey = input<string | null>(null);
  readonly filter = input('');
  readonly total = input(0);
  readonly facts = input(0);
  readonly evidence = input(0);
  readonly pick = output<string>();
  readonly filterChange = output<string>();

  protected readonly key = tableKey;
}
