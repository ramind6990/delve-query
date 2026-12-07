import { ChangeDetectionStrategy, Component, computed, effect, inject, input, untracked } from '@angular/core';
import { Router, RouterLink } from '@angular/router';

import { EvidenceList } from '../../features/knowledge/components/evidence-list/evidence-list';
import { EvidenceModal } from '../../features/knowledge/components/evidence-modal/evidence-modal';
import { FactList } from '../../features/knowledge/components/fact-list/fact-list';
import { KnowledgeTableList } from '../../features/knowledge/components/knowledge-table-list/knowledge-table-list';
import { formatFactValue } from '../../features/knowledge/fact-value';
import { KnowledgeStore, KnowledgeTab, StatusFilter } from '../../features/knowledge/store/knowledge.store';
import { FactStatus } from '../../services/api';
import { tableKey } from '../../shared/util/table-key';

const STATUSES: FactStatus[] = ['active', 'review', 'pending', 'rejected'];

/** What the harvest knows: tables on the left, the picked table's facts or evidence on the right. */
@Component({
  selector: 'app-knowledge-page',
  imports: [KnowledgeTableList, FactList, EvidenceList, EvidenceModal, RouterLink],
  providers: [KnowledgeStore],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (!store.loaded()) {
      <div class="card empty">Loading…</div>
    } @else if (store.failed()) {
      <div class="card empty">{{ store.failed() }}</div>
    } @else if (!store.known().length) {
      <div class="card empty">
        <h2>Nothing known yet</h2>
        <p>Facts and evidence appear once the <a routerLink="/harvest">harvest flow</a> has run.</p>
      </div>
    } @else {
      <div class="layout">
        <app-knowledge-table-list class="card" [tables]="store.visibleTables()" [selectedKey]="store.selectedTable()"
                                  [filter]="store.filter()" [total]="store.known().length"
                                  [facts]="store.totals().facts" [evidence]="store.totals().evidence"
                                  (pick)="pick($event)" (filterChange)="store.setFilter($event)" />
        @if (store.selected(); as t) {
          <section class="card detail">
            <div class="card-head">
              <div class="title">
                <h2 class="mono">{{ key(t) }}</h2>
                @if (headline()) {
                  <div class="secondary sub">{{ headline() }}</div>
                }
              </div>
              @if (t.reviewCount) {
                <button type="button" class="pill tone-warning" (click)="filterStatus('review')">{{ t.reviewCount }} to review</button>
              }
              @if (t.pendingCount) {
                <button type="button" class="pill tone-accent" (click)="filterStatus('pending')">{{ t.pendingCount }} pending</button>
              }
            </div>
            <div class="bar" role="tablist">
              <button type="button" role="tab" class="tab" [class.on]="store.tab() === 'facts'"
                      [attr.aria-selected]="store.tab() === 'facts'" (click)="setTab('facts')">
                Facts <span class="muted">{{ t.factCount }}</span>
              </button>
              <button type="button" role="tab" class="tab" [class.on]="store.tab() === 'evidence'"
                      [attr.aria-selected]="store.tab() === 'evidence'" (click)="setTab('evidence')">
                Evidence <span class="muted">{{ store.evidence()?.length ?? t.evidenceCount }}</span>
              </button>
              <span class="spacer"></span>
              <select aria-label="Subject" [value]="store.subject()" (change)="store.setSubject($any($event.target).value)">
                <option value="all">All subjects</option>
                <option value="table">Table only</option>
                @for (c of store.facts()?.columns ?? []; track c.name) {
                  <option [value]="c.name">{{ c.name }}</option>
                }
              </select>
              @if (store.tab() === 'facts') {
                <select aria-label="Status" [value]="store.status()" (change)="filterStatus($any($event.target).value)">
                  <option value="all">All statuses</option>
                  @for (s of statuses; track s) {
                    <option [value]="s">{{ s }}</option>
                  }
                </select>
              }
            </div>
            @if (store.tableError()) {
              <div class="card-body error">{{ store.tableError() }}</div>
            } @else if (store.tab() === 'facts') {
              @if (store.facts()) {
                <app-fact-list [groups]="store.groups()" [tableKey]="key(t)" (openEvidence)="store.openEvidence($event)" />
                <div class="foot">{{ store.shownFacts() }} facts shown. The bar is the confidence; a chip opens the evidence.</div>
              } @else {
                <div class="empty">Loading…</div>
              }
            } @else {
              <app-evidence-list [items]="store.evidence() ? store.shownEvidence() : null"
                                 (open)="store.openEvidence($event)" />
            }
          </section>
        }
      </div>
      <app-evidence-modal [id]="store.detailId()" [detail]="store.detail()" [error]="store.detailError()"
                          (closed)="store.closeEvidence()" />
    }
  `,
  styles: `
    .layout { display: grid; grid-template-columns: 240px minmax(0, 1fr); gap: var(--gap); align-items: start; }
    @media (max-width: 800px) { .layout { grid-template-columns: minmax(0, 1fr); } }
    .detail { overflow: hidden; }
    .card-head { padding: 14px; }
    .title { flex: 1; min-width: 0; }
    .title h2 { font-size: 15px; }
    .sub { font-size: 13px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    button.pill { height: auto; border: 0; cursor: pointer; }
    .bar { display: flex; align-items: center; gap: 4px; flex-wrap: wrap; padding: 0 10px 6px; }
    .bar .spacer { flex: 1; }
    .bar select { height: 28px; font-size: 13px; }
    .tab {
      height: 32px; border: 0; border-bottom: 2px solid transparent; border-radius: 0; background: none;
      color: var(--text-secondary); padding: 0 10px;
    }
    .tab:hover { background: none; color: var(--text); }
    .tab.on { border-bottom-color: var(--text); color: var(--text); }
    .foot { padding: 8px 14px; font-size: 12px; color: var(--text-muted); border-top: 1px solid var(--border); }
    .error { color: var(--danger); font-size: 13px; padding-top: 12px; border-top: 1px solid var(--border); }
    .empty p { margin: 6px 0 0; }
  `,
})
export class KnowledgePage {
  protected readonly store = inject(KnowledgeStore);
  private readonly router = inject(Router);

  /** `?table=schema.relation` picks a table; `?tab=evidence` opens the evidence tab. */
  readonly table = input<string>();
  readonly tab = input<string>();

  protected readonly statuses = STATUSES;
  protected readonly key = tableKey;

  /** "current_state · One row per order. · 200 rows" from the table's own facts. */
  protected readonly headline = computed(() => {
    const f = this.store.tableFacts();
    const parts: string[] = [];
    for (const field of ['table_type', 'grain']) {
      if (f[field]?.value) parts.push(formatFactValue(field, f[field].value));
    }
    if (f['row_count']?.value != null) parts.push(`${formatFactValue('row_count', f['row_count'].value)} rows`);
    return parts.join(' · ');
  });

  constructor() {
    void this.store.load();
    effect(() => {
      const key = this.table();
      if (key) untracked(() => this.store.select(key));
    });
    effect(() => {
      const tab = this.tab();
      if (tab === 'facts' || tab === 'evidence') untracked(() => this.store.setTab(tab));
    });
  }

  protected pick(key: string): void {
    this.store.select(key);
    this.navigate();
  }

  protected setTab(tab: KnowledgeTab): void {
    this.store.setTab(tab);
    this.navigate();
  }

  protected filterStatus(status: StatusFilter): void {
    this.store.setTab('facts');
    this.store.setStatus(status);
  }

  private navigate(): void {
    void this.router.navigate([], {
      queryParams: { table: this.store.selectedTable(), tab: this.store.tab() === 'evidence' ? 'evidence' : null },
      replaceUrl: true,
    });
  }
}
