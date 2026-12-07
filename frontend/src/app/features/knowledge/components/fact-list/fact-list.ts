import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';
import { RouterLink } from '@angular/router';

import { Fact } from '../../../../services/api';
import { Icon } from '../../../../shared/ui/icon/icon';
import { formatFactValue, pendingQuestion } from '../../fact-value';
import { FactGroup } from '../../store/knowledge.store';

/** Facts grouped by subject (the table, then each column): field, value, confidence, and the evidence it cites. */
@Component({
  selector: 'app-fact-list',
  imports: [Icon, RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @for (g of groups(); track g.key) {
      <div class="group">
        <app-icon [name]="g.column ? 'column' : 'table'" [size]="14" />
        @if (g.column; as c) {
          <span class="mono">{{ c.name }}</span><span class="muted mono">{{ c.dataType }}</span>
        } @else {
          <span>Table</span>
        }
      </div>
      @for (f of g.facts; track f.id) {
        <div class="row" [class.dim]="f.status === 'rejected'">
          <span class="field mono" [title]="'f' + f.id + ' · ' + f.stage">{{ f.field }}</span>
          <span class="value">
            @if (f.status === 'pending') {
              <span class="secondary">waiting on</span>
              @if (question(f); as q) {
                <a [routerLink]="'/questions'" [queryParams]="{ table: tableKey() }">q{{ q }}</a>
              } @else {
                <span>a question</span>
              }
            } @else {
              <span [title]="value(f)">{{ value(f) }}</span>
            }
            @if (f.status !== 'active') {
              <span class="pill" [class.tone-warning]="f.status === 'review'" [class.tone-accent]="f.status === 'pending'"
                    [class.tone-danger]="f.status === 'rejected'">{{ f.status }}</span>
            }
          </span>
          <span class="conf" [title]="'confidence ' + f.confidence.toFixed(2)">
            <span class="bar"><i [style.width.%]="f.confidence * 100"></i></span>
          </span>
          <span class="chips">
            @for (e of f.evidenceIds; track e) {
              <button type="button" class="chip" [title]="'Open evidence e' + e" (click)="openEvidence.emit(e)">e{{ e }}</button>
            }
          </span>
        </div>
      }
    } @empty {
      <div class="empty">No fact matches the filters.</div>
    }
  `,
  styles: `
    :host { display: block; }
    .group {
      display: flex; align-items: center; gap: 6px; padding: 8px 14px 6px; font-size: 12px;
      color: var(--text-secondary); background: var(--surface-muted); border-top: 1px solid var(--border);
    }
    .row {
      display: grid; grid-template-columns: 160px minmax(0, 1fr) 56px 232px;
      align-items: center; gap: 10px; padding: 7px 14px; border-top: 1px solid var(--border); font-size: 13px;
    }
    .row.dim .value { color: var(--text-muted); text-decoration: line-through; }
    .field { overflow: hidden; text-overflow: ellipsis; }
    .value { display: flex; align-items: center; gap: 6px; min-width: 0; }
    .value > span:first-child { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    .bar { display: block; height: 4px; border-radius: 2px; background: var(--neutral-bg); overflow: hidden; }
    .bar i { display: block; height: 100%; background: var(--text-secondary); }
    .chips { display: flex; flex-wrap: wrap; gap: 4px; justify-content: flex-end; }
    .chip {
      height: auto; padding: 0 6px; border-radius: 6px; font: 11px/18px var(--font-mono);
      color: var(--accent); background: var(--accent-bg); border: 1px solid transparent;
    }
    .chip:hover { background: var(--accent-bg); border-color: var(--accent); }
    @media (max-width: 800px) {
      .row { grid-template-columns: minmax(0, 1fr) 48px; }
      .value { grid-column: 1 / -1; grid-row: 2; }
      .chips { grid-column: 1 / -1; justify-content: flex-start; }
    }
  `,
})
export class FactList {
  readonly groups = input.required<FactGroup[]>();
  readonly tableKey = input.required<string>();
  readonly openEvidence = output<number>();

  protected value(f: Fact): string {
    return formatFactValue(f.field, f.value);
  }

  protected question(f: Fact): number | null {
    return pendingQuestion(f.value);
  }
}
