import { ChangeDetectionStrategy, Component, OnInit, inject, input, signal, viewChild } from '@angular/core';

import { GraphCanvas } from '../../features/data-map/components/graph-canvas/graph-canvas';
import { MapPanel } from '../../features/data-map/components/map-panel/map-panel';
import { DataMapStore, MapView } from '../../features/data-map/store/data-map.store';

/** The tables of the active datasource as a graph: groups of related tables, hubs and lookups set apart. */
@Component({
  selector: 'app-data-map-page',
  imports: [GraphCanvas, MapPanel],
  providers: [DataMapStore],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (store.loading() && !store.map()) {
      <div class="card empty">Loading…</div>
    } @else if (store.error()) {
      <div class="card empty">{{ store.error() }}</div>
    } @else if (store.map(); as map) {
      @if (!map.tables.size) {
        <div class="card empty">
          <h2>No tables</h2>
          <p>The harvest found no tables on this datasource.</p>
        </div>
      } @else {
        <div class="toolbar card">
          <form class="find" (submit)="find(query.value); $event.preventDefault()">
            <input #query type="search" placeholder="Find table" aria-label="Find table"
                   [class.miss]="missed()" (input)="missed.set(false)" />
          </form>
          <div class="switch" role="tablist" aria-label="View">
            @for (v of views; track v.id) {
              <button type="button" role="tab" [class.on]="store.view() === v.id"
                      [attr.aria-selected]="store.view() === v.id" (click)="store.setView(v.id)">{{ v.label }}</button>
            }
          </div>
          <label class="toggle"><input type="checkbox" [checked]="store.showHubLinks()" (change)="store.toggleHubLinks()" /> Hub links</label>
          <label class="toggle"><input type="checkbox" [checked]="store.showUnresolved()" (change)="store.toggleUnresolved()" /> Unresolved</label>
          <span class="spacer"></span>
          @if (store.counts(); as c) {
            <span class="muted counts">
              {{ c.tables }} tables · {{ c.groups }} groups · {{ c.hubs }} hubs
              @if (c.lookups) { · {{ c.lookups }} lookups }
              · {{ c.edges }} edges
            </span>
          }
          <button type="button" (click)="canvas()?.fit()">Fit</button>
        </div>
        <div class="layout">
          <app-graph-canvas class="card canvas" [map]="map" [view]="store.view()" [showHubLinks]="store.showHubLinks()"
                            [showUnresolved]="store.showUnresolved()" [selection]="store.selection()"
                            [focusGroup]="store.focusGroup()"
                            (selectTable)="store.selectTable($event)" (selectLink)="store.selectLink($event)"
                            (openGroup)="store.openGroup($event)" />
          <app-map-panel class="card panel" [map]="map" [table]="store.selectedTable()" [link]="store.selectedLink()"
                         (selectTable)="store.selectTable($event)" />
        </div>
      }
    }
  `,
  styles: `
    :host { display: flex; flex-direction: column; gap: var(--gap); height: calc(100vh - 110px); min-height: 520px; }
    .toolbar { display: flex; align-items: center; gap: 12px; padding: 8px 12px; flex-wrap: wrap; }
    .find input { width: 200px; height: 30px; }
    .find input.miss { border-color: var(--danger, #c0392b); }
    .switch { display: inline-flex; border: 1px solid var(--border); border-radius: 8px; overflow: hidden; }
    .switch button { height: 28px; border: 0; border-radius: 0; background: transparent; padding: 0 12px; }
    .switch button.on { background: var(--surface-muted); font-weight: 500; }
    .toggle { display: inline-flex; align-items: center; gap: 6px; font-size: 13px; cursor: pointer; }
    .spacer { flex: 1; }
    .counts { font-size: 12px; }
    .layout { flex: 1; min-height: 0; display: grid; grid-template-columns: minmax(0, 1fr) 300px; gap: var(--gap); }
    .canvas { min-height: 0; overflow: hidden; }
    .panel { min-height: 0; }
    @media (max-width: 900px) {
      :host { height: auto; }
      .layout { grid-template-columns: minmax(0, 1fr); }
      .canvas { height: 70vh; }
    }
  `,
})
export class DataMapPage implements OnInit {
  /** Dev aid: `?demo=200` draws a synthetic schema of that many tables. */
  readonly demo = input<string>();

  protected readonly store = inject(DataMapStore);
  protected readonly canvas = viewChild(GraphCanvas);
  protected readonly missed = signal(false);
  protected readonly views: { id: MapView; label: string }[] = [
    { id: 'tables', label: 'Tables' },
    { id: 'groups', label: 'Groups' },
  ];

  ngOnInit(): void {
    const demo = Number(this.demo());
    void this.store.load(Number.isInteger(demo) && demo > 0 ? Math.min(demo, 500) : undefined);
  }

  protected find(query: string): void {
    this.missed.set(!this.store.find(query));
  }
}
