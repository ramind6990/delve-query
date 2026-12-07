import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';

import { EvidenceItem } from '../../../../services/api';
import { formatAgo } from '../../../../shared/util/format';

/** Evidence of the table, then evidence elsewhere its facts cite; each row opens the evidence in full. */
@Component({
  selector: 'app-evidence-list',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (items(); as list) {
      @if (list.length) {
        <div class="row head"><span>id</span><span>type</span><span>subject</span><span>summary</span></div>
        @for (e of list; track e.id) {
          <button type="button" class="row" (click)="open.emit(e.id)" [title]="e.summary">
            <span class="chip mono">e{{ e.id }}</span>
            <span class="mono type">{{ e.type }}</span>
            <span class="mono subject" [class.muted]="!e.own">{{ subject(e) }}</span>
            <span class="summary">{{ e.summary }}</span>
          </button>
        }
        <div class="foot">Measured {{ ago(list[0].measuredAt) }}. Grey subjects: evidence of other tables, cited here.</div>
      } @else {
        <div class="empty">No evidence matches the filter.</div>
      }
    } @else {
      <div class="empty">Loading…</div>
    }
  `,
  styles: `
    :host { display: block; }
    .row {
      all: unset; box-sizing: border-box; width: 100%; cursor: pointer;
      display: grid; grid-template-columns: 56px 150px 120px minmax(0, 1fr); align-items: center; gap: 10px;
      padding: 7px 14px; border-top: 1px solid var(--border); font-size: 13px;
    }
    .row:hover { background: var(--surface-muted); }
    .row:focus-visible { outline: 2px solid var(--accent); outline-offset: -2px; }
    .row.head { cursor: default; font-size: 12px; color: var(--text-muted); }
    .row.head:hover { background: none; }
    .type, .subject, .summary { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    .chip {
      justify-self: start; padding: 0 6px; border-radius: 6px; font-size: 11px; line-height: 18px;
      color: var(--accent); background: var(--accent-bg);
    }
    .foot { padding: 8px 14px; font-size: 12px; color: var(--text-muted); border-top: 1px solid var(--border); }
    @media (max-width: 800px) {
      .row { grid-template-columns: 56px minmax(0, 1fr); }
      .subject { display: none; }
      .summary { grid-column: 1 / -1; }
      .row.head { display: none; }
    }
  `,
})
export class EvidenceList {
  readonly items = input<EvidenceItem[] | null>(null);
  readonly open = output<number>();

  protected readonly ago = formatAgo;

  protected subject(e: EvidenceItem): string {
    if (!e.relationName) return 'datasource';
    if (!e.own) return `${e.relationName}${e.columnName ? '.' + e.columnName : ''}`;
    return e.columnName ?? 'table';
  }
}
