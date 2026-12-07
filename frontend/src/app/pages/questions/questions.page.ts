import { ChangeDetectionStrategy, Component, computed, effect, inject, input, untracked } from '@angular/core';
import { Router, RouterLink } from '@angular/router';

import { QuestionItem } from '../../features/questions/components/question-item/question-item';
import { QuestionTableList } from '../../features/questions/components/question-table-list/question-table-list';
import { QuestionsStore } from '../../features/questions/store/questions.store';
import { FlowStore } from '../../features/harvest-flow/store/flow.store';
import { StatusBadge } from '../../shared/ui/status-badge/status-badge';
import { tableKey } from '../../shared/util/table-key';

/** Escalated questions: tables on the left, the picked table's questions on the right, answered one by one or all. */
@Component({
  selector: 'app-questions-page',
  imports: [QuestionTableList, QuestionItem, StatusBadge, RouterLink],
  providers: [QuestionsStore],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (!store.loaded()) {
      <div class="card empty">Loading…</div>
    } @else if (store.failed() && !store.questions().length) {
      <div class="card empty">{{ store.failed() }}</div>
    } @else if (!store.tables().length) {
      <div class="card empty">
        <h2>No questions</h2>
        <p>The agent asks here when it cannot settle something about a table. Run the
          <a routerLink="/harvest">harvest flow</a> to label tables.</p>
      </div>
    } @else {
      <div class="layout">
        <app-question-table-list class="card" [tables]="store.tables()" [selectedKey]="store.selectedTable()"
                                 [openTotal]="store.openTotal()" [openTables]="openTables()"
                                 (pick)="pick($event)" />
        @if (store.selected(); as t) {
          <section class="card">
            <div class="card-head">
              <div class="title">
                <h2 class="mono">{{ t.key }}</h2>
                <div class="secondary sub">
                  {{ t.total - t.open }} of {{ t.total }} answered ·
                  {{ t.open ? 'the harvest waits for the rest' : 'nothing left to answer' }}
                </div>
              </div>
              @if (flowStatus(); as s) {
                <app-status-badge [status]="s" [label]="flowLabel()" />
              }
              @if (store.selectedOpen().length) {
                <button type="button" [class.primary]="allDrafted()" [disabled]="store.saving()"
                        (click)="store.sendTable()">
                  Send all answers ({{ store.selectedDrafted() }}/{{ store.selectedOpen().length }})
                </button>
              }
            </div>
            @if (store.tableError()) {
              <div class="card-body table-error">{{ store.tableError() }}</div>
            }
            @for (q of store.selectedQuestions(); track q.id) {
              <app-question-item [question]="q" [draft]="store.drafts()[q.id]" [errors]="store.errors()[q.id] ?? []"
                                 [expanded]="store.expanded().includes(q.id)" [saving]="store.saving()"
                                 (toggle)="store.toggle(q.id)" (draftChange)="store.setDraft(q.id, $event)"
                                 (save)="store.save(q.id)" (dismiss)="store.dismiss(q.id)" />
            }
          </section>
        }
      </div>
    }
  `,
  styles: `
    .layout { display: grid; grid-template-columns: 240px minmax(0, 1fr); gap: var(--gap); align-items: start; }
    @media (max-width: 800px) { .layout { grid-template-columns: minmax(0, 1fr); } }
    .card-head { padding: 14px; }
    .title { flex: 1; min-width: 0; }
    .title h2 { font-size: 15px; }
    .sub { font-size: 13px; }
    .table-error { color: var(--danger); font-size: 13px; }
    .empty p { margin: 6px 0 0; }
  `,
})
export class QuestionsPage {
  protected readonly store = inject(QuestionsStore);
  private readonly flow = inject(FlowStore);
  private readonly router = inject(Router);

  /** `?table=schema.relation` picks a table, e.g. from the Harvest page's resolution list. */
  readonly table = input<string>();

  protected readonly openTables = computed(() => this.store.tables().filter((t) => t.open > 0).length);
  protected readonly allDrafted = computed(() => this.store.selectedDrafted() === this.store.selectedOpen().length);

  /** Where the selected table stands in the harvest flow. */
  private readonly flowTable = computed(() =>
    this.flow.resolutionTables().find((t) => tableKey(t) === this.store.selectedTable()) ?? null,
  );
  protected readonly flowStatus = computed(() => this.flowTable()?.status ?? null);
  protected readonly flowLabel = computed(() => {
    switch (this.flowStatus()) {
      case 'waiting': return 'waiting for answers';
      case 'ready': return 'ready to resolve';
      case 'running': return 'resolving';
      case 'done': return 'resolved';
      default: return undefined;
    }
  });

  constructor() {
    // Reload whenever the flow refetched its tables: a resolve run may have used answers or asked again.
    effect(() => {
      this.flow.resolutionTables();
      untracked(() => void this.store.load());
    });
    effect(() => {
      const key = this.table();
      if (key) untracked(() => this.store.select(key));
    });
  }

  protected pick(key: string): void {
    this.store.select(key);
    void this.router.navigate([], { queryParams: { table: key }, replaceUrl: true });
  }
}
