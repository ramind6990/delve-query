import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';

import { Icon } from '../../../../shared/ui/icon/icon';
import { QuestionTable } from '../../store/questions.store';

/** The sidebar: tables with questions, open ones first, each with how many of its questions are settled. */
@Component({
  selector: 'app-question-table-list',
  imports: [Icon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="title">Tables with questions</div>
    @for (t of tables(); track t.key) {
      <button type="button" class="row" [class.selected]="t.key === selectedKey()"
              [attr.aria-current]="t.key === selectedKey()" (click)="pick.emit(t.key)">
        <app-icon [name]="t.open ? 'table' : 'check'" [class.done]="!t.open" />
        <span class="name" [title]="t.key">{{ t.relationName }}
          @if (t.schemaName !== 'public') {
            <span class="muted">{{ t.schemaName }}</span>
          }
        </span>
        <span class="pill" [class.tone-warning]="t.open" [class.tone-success]="!t.open">
          {{ t.total - t.open }}/{{ t.total }}
        </span>
      </button>
    }
    <div class="foot">
      @if (openTotal()) {
        {{ openTotal() }} open in {{ openTables() }} table{{ openTables() === 1 ? '' : 's' }}.
        A table is resolved once all its questions are answered.
      } @else {
        Every question is answered.
      }
    </div>
  `,
  styles: `
    :host { display: flex; flex-direction: column; gap: 2px; padding: 10px 8px; }
    .title { font-size: 12px; color: var(--text-muted); padding: 2px 8px 6px; }
    .row {
      display: flex; align-items: center; gap: 8px; width: 100%; padding: 6px 8px;
      border: 0; background: transparent; text-align: left;
    }
    .row:hover { background: var(--surface-muted); }
    .row.selected { background: var(--accent-bg); }
    .row app-icon { color: var(--text-muted); }
    .row app-icon.done { color: var(--success); }
    .name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; font-family: var(--font-mono); font-size: 13px; }
    .foot {
      margin-top: 8px; padding: 10px 8px 2px; border-top: 1px solid var(--border);
      font-size: 12px; line-height: 1.5; color: var(--text-secondary);
    }
  `,
})
export class QuestionTableList {
  readonly tables = input.required<QuestionTable[]>();
  readonly selectedKey = input<string | null>(null);
  readonly openTotal = input(0);
  readonly openTables = input(0);
  readonly pick = output<string>();
}
