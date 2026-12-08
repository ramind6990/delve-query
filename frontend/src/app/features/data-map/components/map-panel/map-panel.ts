import { ChangeDetectionStrategy, Component, computed, input, output } from '@angular/core';
import { RouterLink } from '@angular/router';

import { GraphEdge } from '../../../../services/api';
import { formatCount, humanize } from '../../../../shared/util/format';
import { DataMap, MapLink, MapTable } from '../../graph-model';

/** One edge as a line: `order_items.order_id → orders.id`. */
export function edgeLine(e: GraphEdge): string {
  const child = `${e.relationName}.${e.childColumns.join(', ')}`;
  if (!e.parentRelationName) return `${child} → external`;
  return `${child} → ${e.parentRelationName}.${(e.parentColumns ?? []).join(', ')}`;
}

/** The side panel of the Data map: the selected table or link, else what the picture means. */
@Component({
  selector: 'app-map-panel',
  imports: [RouterLink],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (table(); as t) {
      <h3 class="title">{{ t.key }}</h3>
      <p class="muted meta">
        {{ t.table.tableType ? humanize(t.table.tableType) : 'not labeled yet' }}
        @if (t.table.rows !== null) { · ~{{ count(t.table.rows) }} rows }
        · {{ t.table.columns }} columns
      </p>
      @if (t.lane !== 'group') {
        <p class="pill" [class.tone-accent]="t.lane === 'hub'">
          {{ t.lane === 'hub' ? 'Hub' : 'Lookup' }}: referenced by {{ t.refs }} tables
        </p>
      } @else if (groupLabel(); as g) {
        <p class="muted small">Group: {{ g }}</p>
      }
      @if (t.table.description) {
        <p class="description">{{ t.table.description }}</p>
      }

      <h4>References</h4>
      @for (l of outgoing(); track l.key) {
        @for (e of l.edges; track e.id) {
          <button type="button" class="edge" (click)="selectTable.emit(l.target)">
            <span class="mono">{{ line(e) }}</span>
            <span class="muted kind">{{ e.kind }}{{ e.status === 'unresolved' ? ' · unresolved' : '' }}</span>
          </button>
        }
      } @empty {
        <p class="muted small">None</p>
      }

      <h4>Referenced by</h4>
      @for (l of incoming(); track l.key) {
        @for (e of l.edges; track e.id) {
          <button type="button" class="edge" (click)="selectTable.emit(l.source)">
            <span class="mono">{{ line(e) }}</span>
            <span class="muted kind">{{ e.kind }}{{ e.status === 'unresolved' ? ' · unresolved' : '' }}</span>
          </button>
        }
      } @empty {
        <p class="muted small">None</p>
      }

      @if (t.external.length) {
        <h4>External references</h4>
        @for (e of t.external; track e.id) {
          <div class="edge static">
            <span class="mono">{{ e.childColumns.join(', ') }}</span>
            @if (e.note) { <span class="muted kind">{{ e.note }}</span> }
          </div>
        }
      }

      <a class="open" routerLink="/knowledge" [queryParams]="{ table: t.key }">Open in Knowledge →</a>
    } @else if (link(); as l) {
      <h3 class="title">{{ l.source }} → {{ l.target }}</h3>
      @for (e of l.edges; track e.id) {
        <div class="edge-card">
          <p class="mono">{{ line(e) }}</p>
          <dl class="kv">
            <dt>Kind</dt><dd>{{ e.kind }}</dd>
            <dt>Status</dt><dd>{{ e.status }}</dd>
            <dt>Cardinality</dt><dd>{{ e.cardinality ? humanize(e.cardinality) : '—' }}</dd>
            <dt>Confidence</dt><dd>{{ percent(e.confidence) }}</dd>
            @if (e.note) { <dt>Note</dt><dd>{{ e.note }}</dd> }
          </dl>
        </div>
      }
    } @else {
      <h3 class="title">How to read the map</h3>
      <p class="muted small">Click a table to see its references; double-click a group in the Groups view to open it.</p>
      <ul class="legend">
        <li><span class="swatch solid"></span> declared foreign key</li>
        <li><span class="swatch dashed"></span> inferred by the agent</li>
        <li><span class="swatch dotted"></span> polymorphic or JSON</li>
        <li><span class="swatch cross"></span> link between groups</li>
        <li><span class="swatch faint"></span> link to a hub</li>
        <li><span class="swatch unresolved"></span> unresolved</li>
        <li><span class="box hub"></span> hub: referenced by {{ map().hubThreshold }}+ tables</li>
        <li><span class="box lookup"></span> lookup (links hidden until selected)</li>
        <li><span class="box ext"></span> ↗ has external references</li>
      </ul>
    }
  `,
  styles: `
    :host { display: block; padding: 14px; overflow-y: auto; font-size: 13px; }
    .title { margin: 0; font-size: 15px; font-weight: 600; word-break: break-all; }
    .meta { margin: 2px 0 8px; font-size: 12px; }
    .small { font-size: 12px; }
    .pill { margin: 0 0 8px; }
    .description { margin: 0 0 10px; line-height: 1.45; }
    h4 { margin: 14px 0 4px; font-size: 12px; font-weight: 500; color: var(--text-secondary); }
    .mono { font-family: var(--font-mono); font-size: 11.5px; word-break: break-all; }
    .edge { display: flex; flex-direction: column; align-items: flex-start; gap: 1px; width: 100%; height: auto;
      padding: 5px 6px; margin: 0 0 2px; border: 0; background: transparent; text-align: left; border-radius: 6px; }
    .edge:hover { background: var(--surface-muted); }
    .edge.static:hover { background: transparent; }
    .kind { font-size: 11px; }
    .open { display: inline-block; margin-top: 14px; font-size: 12px; }
    .edge-card { padding: 8px 0; border-top: 1px solid var(--border); }
    .edge-card p { margin: 0 0 6px; }
    .legend { list-style: none; padding: 0; margin: 10px 0 0; display: grid; gap: 7px; font-size: 12px; }
    .legend li { display: flex; align-items: center; gap: 8px; }
    .swatch { width: 26px; border-top: 2px solid #9a9a94; flex: none; }
    .swatch.dashed { border-top-style: dashed; }
    .swatch.dotted { border-top-style: dotted; }
    .swatch.cross { border-top-color: #378ADD; }
    .swatch.faint { opacity: 0.3; }
    .swatch.unresolved { border-top: 2px dashed #BA7517; }
    .box { width: 26px; height: 14px; border-radius: 4px; border: 1px solid #cbcbc6; flex: none; }
    .box.hub { background: #EEEDFE; border-color: #534AB7; }
    .box.lookup { background: #F1EFE8; border-color: #888780; }
    .box.ext { border: 3px double #cbcbc6; }
  `,
})
export class MapPanel {
  readonly map = input.required<DataMap>();
  readonly table = input<MapTable | null>(null);
  readonly link = input<MapLink | null>(null);

  readonly selectTable = output<string>();

  protected readonly humanize = humanize;
  protected readonly count = formatCount;
  protected readonly line = edgeLine;

  protected readonly outgoing = computed(() => {
    const key = this.table()?.key;
    return key ? this.map().links.filter((l) => l.source === key) : [];
  });
  protected readonly incoming = computed(() => {
    const key = this.table()?.key;
    return key ? this.map().links.filter((l) => l.target === key && !l.selfLoop) : [];
  });
  protected readonly groupLabel = computed(() => {
    const g = this.table()?.group;
    return g === null || g === undefined ? null : (this.map().groups[g]?.label ?? null);
  });

  protected percent(value: number): string {
    return `${Math.round(value * 100)} %`;
  }
}
