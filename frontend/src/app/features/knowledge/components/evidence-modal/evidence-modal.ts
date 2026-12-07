import { ChangeDetectionStrategy, Component, ElementRef, computed, effect, input, output, viewChild } from '@angular/core';

import { CitingEdge, CitingFact, EvidenceDetail } from '../../../../services/api';
import { Icon } from '../../../../shared/ui/icon/icon';
import { formatAgo, parseTime } from '../../../../shared/util/format';
import { formatFactValue } from '../../fact-value';

/** One evidence row in full on the native <dialog>: summary, where it comes from, what cites it, the raw result. */
@Component({
  selector: 'app-evidence-modal',
  imports: [Icon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <dialog #dialog (close)="onClose()" (click)="backdrop($event)" aria-labelledby="evidence-title">
      <div class="head">
        <span class="chip mono">e{{ id() }}</span>
        <h2 id="evidence-title" class="mono">{{ detail()?.type ?? 'Evidence' }}</h2>
        <button type="button" class="small" aria-label="Close" (click)="closed.emit()"><app-icon name="x" /></button>
      </div>
      <div class="body">
        @if (error()) {
          <p class="error">{{ error() }}</p>
        } @else if (detail(); as d) {
          <p class="summary">{{ d.summary }}</p>
          <dl class="kv">
            <dt>subject</dt><dd class="mono">{{ subject(d) }}</dd>
            <dt>source</dt><dd class="mono">{{ d.source }} <span class="muted">· rank {{ d.sourceRank }} (lower wins)</span></dd>
            <dt>stage</dt><dd class="mono">{{ d.stage }}</dd>
            <dt>measured</dt><dd [title]="d.measuredAt">{{ measured(d.measuredAt) }}</dd>
          </dl>
          <h3>Cited by</h3>
          @if (d.citedByFacts.length || d.citedByEdges.length) {
            <ul class="cited">
              @for (f of d.citedByFacts; track f.id) {
                <li>
                  <span class="mono muted">f{{ f.id }}</span>
                  <span class="mono">{{ factSubject(f) }}</span>
                  <span class="mono">{{ f.field }}</span>
                  <span class="val" [title]="factValue(f)">{{ factValue(f) }}</span>
                  @if (f.status !== 'active') { <span class="pill">{{ f.status }}</span> }
                </li>
              }
              @for (g of d.citedByEdges; track g.id) {
                <li>
                  <span class="mono muted">g{{ g.id }}</span>
                  <span class="mono">{{ edge(g) }}</span>
                  <span class="pill">{{ g.kind }}</span>
                  @if (g.status !== 'active') { <span class="pill">{{ g.status }}</span> }
                </li>
              }
            </ul>
          } @else {
            <p class="muted">Nothing cites it.</p>
          }
          <details>
            <summary>Raw result</summary>
            <pre class="json">{{ raw(d) }}</pre>
          </details>
        } @else {
          <p class="muted">Loading…</p>
        }
      </div>
    </dialog>
  `,
  styles: `
    dialog {
      border: 1px solid var(--border); border-radius: var(--radius-card); padding: 0;
      width: min(620px, calc(100vw - 32px)); max-height: calc(100vh - 64px); color: var(--text); background: var(--surface);
    }
    dialog::backdrop { background: rgba(0, 0, 0, 0.35); }
    .head { display: flex; align-items: center; gap: 8px; padding: 12px 14px; border-bottom: 1px solid var(--border); }
    .head h2 { flex: 1; font-size: 14px; }
    .body { padding: 12px 14px 16px; }
    .summary { margin: 0 0 12px; font-size: 14px; line-height: 1.5; overflow-wrap: anywhere; }
    .kv { margin: 0; }
    .kv dd { overflow-wrap: anywhere; }
    h3 { margin: 16px 0 6px; font-size: 13px; color: var(--text-secondary); font-weight: 500; }
    .cited { list-style: none; margin: 0; padding: 0; font-size: 13px; }
    .cited li { display: flex; align-items: center; gap: 8px; padding: 5px 0; border-top: 1px solid var(--border); min-width: 0; }
    .val { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    details { margin-top: 14px; }
    summary { cursor: pointer; font-size: 13px; color: var(--text-secondary); margin-bottom: 6px; }
    .chip { padding: 0 6px; border-radius: 6px; font-size: 11px; line-height: 18px; color: var(--accent); background: var(--accent-bg); }
    .error { color: var(--danger); margin: 0; }
  `,
})
export class EvidenceModal {
  /** The evidence to show; null closes the dialog. */
  readonly id = input<number | null>(null);
  readonly detail = input<EvidenceDetail | null>(null);
  readonly error = input<string | null>(null);
  readonly closed = output<void>();

  private readonly dialog = viewChild.required<ElementRef<HTMLDialogElement>>('dialog');
  private readonly open = computed(() => this.id() !== null);

  constructor() {
    effect(() => {
      const el = this.dialog().nativeElement;
      if (this.open() && !el.open) el.showModal();
      if (!this.open() && el.open) el.close();
    });
  }

  protected onClose(): void {
    if (this.open()) this.closed.emit();
  }

  /** A click on the backdrop lands on the dialog element itself. */
  protected backdrop(event: MouseEvent): void {
    if (event.target === this.dialog().nativeElement) this.closed.emit();
  }

  protected subject(d: EvidenceDetail): string {
    if (!d.relationName) return 'the datasource';
    return `${d.schemaName}.${d.relationName}${d.columnName ? '.' + d.columnName : ''}`;
  }

  protected factSubject(f: CitingFact): string {
    if (!f.relationName) return 'datasource';
    return `${f.relationName}${f.columnName ? '.' + f.columnName : ''}`;
  }

  protected factValue(f: CitingFact): string {
    return formatFactValue(f.field, f.value);
  }

  protected edge(g: CitingEdge): string {
    const parent = g.parentRelationName ? `${g.parentRelationName} (${(g.parentColumns ?? []).join(', ')})` : 'external';
    return `${g.relationName} (${g.childColumns.join(', ')}) → ${parent}`;
  }

  protected measured(time: string): string {
    const at = parseTime(time);
    return at ? `${at.toLocaleString()} · ${formatAgo(time)}` : time;
  }

  protected raw(d: EvidenceDetail): string {
    return JSON.stringify(d.result, null, 2);
  }
}
