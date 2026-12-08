import {
  ChangeDetectionStrategy, Component, DestroyRef, ElementRef, afterNextRender, effect, inject, input, output, signal,
  untracked, viewChild,
} from '@angular/core';
import cytoscape, { Core, EdgeSingular, ElementDefinition, NodeSingular } from 'cytoscape';
import fcose from 'cytoscape-fcose';

import { formatCount } from '../../../../shared/util/format';
import { DataMap, MapTable, groupLinks, seededRandom } from '../../graph-model';
import { MapSelection, MapView } from '../../store/data-map.store';

cytoscape.use(fcose);

/** Group colors (fill, border, label), from the app's palette; the catch-all groups are gray. */
const GROUP_COLORS = [
  ['#E1F5EE', '#5DCAA5', '#085041'],
  ['#E6F1FB', '#85B7EB', '#0C447C'],
  ['#FAECE7', '#F0997B', '#712B13'],
  ['#EAF3DE', '#97C459', '#27500A'],
  ['#FBEAF0', '#ED93B1', '#72243E'],
  ['#FAEEDA', '#EF9F27', '#633806'],
];
const GRAY = ['#F1EFE8', '#B4B2A9', '#444441'];
const HUB = ['#EEEDFE', '#534AB7', '#3C3489'];
const ACCENT = '#378ADD';
const WARNING = '#BA7517';
const LINE = '#9a9a94';

const LANE_X = 0;
const LANE_STEP = 52;
const GROUPS_LEFT = 260;

/** Draws the Data map with Cytoscape: the Tables view (lanes + groups) or the Groups view. */
@Component({
  selector: 'app-graph-canvas',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<div #host class="cy"></div>`,
  styles: `:host { display: block; position: relative; } .cy { position: absolute; inset: 0; }`,
})
export class GraphCanvas {
  readonly map = input.required<DataMap>();
  readonly view = input.required<MapView>();
  readonly showHubLinks = input(true);
  readonly showUnresolved = input(false);
  readonly selection = input<MapSelection>(null);
  readonly focusGroup = input<number | null>(null);

  readonly selectTable = output<string | null>();
  readonly selectLink = output<string>();
  readonly openGroup = output<number>();

  private readonly host = viewChild.required<ElementRef<HTMLDivElement>>('host');
  private readonly ready = signal(false);
  private cy: Core | null = null;
  private centered: string | null = null;

  constructor() {
    afterNextRender(() => {
      this.cy = cytoscape({
        container: this.host().nativeElement,
        style: STYLE,
        minZoom: 0.08,
        maxZoom: 3,
        wheelSensitivity: 0.25,
        boxSelectionEnabled: false,
      });
      this.listen(this.cy);
      this.ready.set(true);
    });
    effect(() => {
      const map = this.map();
      const view = this.view();
      if (!this.ready()) return;
      untracked(() => this.build(map, view));
    });
    effect(() => {
      this.showHubLinks();
      this.showUnresolved();
      this.selection();
      this.map();
      this.view();
      if (!this.ready()) return;
      untracked(() => this.applyClasses());
    });
    effect(() => {
      const id = this.focusGroup();
      this.map();
      if (!this.ready() || id === null || this.view() !== 'tables') return;
      untracked(() => {
        const group = this.cy!.$id(`group:${id}`);
        if (group.nonempty()) this.cy!.animate({ fit: { eles: group, padding: 40 } }, { duration: 300 });
      });
    });
    inject(DestroyRef).onDestroy(() => this.cy?.destroy());
  }

  /** Zooms out to the whole map. */
  fit(): void {
    this.cy?.animate({ fit: { eles: this.cy.elements(), padding: 30 } }, { duration: 250 });
  }

  private listen(cy: Core): void {
    cy.on('tap', (event) => {
      const target = event.target;
      if (target === cy) {
        this.selectTable.emit(null);
      } else if (target.isNode() && target.hasClass('table')) {
        this.selectTable.emit(target.id());
      } else if (target.isNode() && target.hasClass('ghub')) {
        this.selectTable.emit(target.id());
      } else if (target.isEdge() && target.hasClass('link')) {
        this.selectLink.emit(target.data('link'));
      }
    });
    cy.on('dbltap', 'node.gnode', (event) => {
      const group = event.target.data('group');
      if (group !== undefined) this.openGroup.emit(group);
    });
  }

  private build(map: DataMap, view: MapView): void {
    const cy = this.cy!;
    this.centered = null;
    cy.elements().remove();
    if (view === 'groups') {
      cy.add(groupsViewElements(map));
      runSeeded(() => cy.layout({ ...FCOSE, idealEdgeLength: 140, nodeRepulsion: 20000 } as cytoscape.LayoutOptions).run());
    } else {
      cy.add(tablesViewElements(map));
      layoutTables(cy, map);
    }
    cy.fit(undefined, 30);
    this.applyClasses();
  }

  private applyClasses(): void {
    const cy = this.cy!;
    const selection = this.selection();
    cy.batch(() => {
      cy.elements().removeClass('hidden faded selected near');
      if (this.view() === 'tables') {
        const selectedKey = selection?.type === 'table' ? selection.key : null;
        cy.edges('.link').forEach((edge) => {
          const touchesSelected = selectedKey !== null
            && (edge.data('source') === selectedKey || edge.data('target') === selectedKey);
          const hidden = (edge.hasClass('unresolved') && !this.showUnresolved())
            || edge.hasClass('to-lookup')
            || (edge.hasClass('to-hub') && !this.showHubLinks());
          if (hidden && !touchesSelected) edge.addClass('hidden');
        });
      }
      if (selection) {
        const target = selection.type === 'table' ? cy.$id(selection.key) : cy.$id(`link:${selection.key}`);
        if (target.nonempty()) {
          target.addClass('selected');
          const isNode = selection.type === 'table';
          if (isNode) target.connectedEdges().addClass('near');
          const keep = isNode
            ? target.closedNeighborhood().union(target.connectedEdges())
            : target.union((target as unknown as EdgeSingular).connectedNodes());
          cy.elements('node.table, node.gnode, edge').not(keep).addClass('faded');
          if (selection.type === 'table' && this.centered !== selection.key) {
            this.centered = selection.key;
            const node = target as NodeSingular;
            cy.animate({ center: { eles: node }, zoom: Math.max(cy.zoom(), 0.9) }, { duration: 300 });
          }
        }
      } else {
        this.centered = null;
      }
    });
  }
}

const FCOSE = {
  name: 'fcose',
  quality: 'default',
  randomize: true,
  animate: false,
  fit: false,
  nodeDimensionsIncludeLabels: true,
  packComponents: true,
  tile: true,
  nodeRepulsion: 6500,
  idealEdgeLength: 70,
  nestingFactor: 0.15,
  gravity: 0.35,
  gravityCompound: 1.2,
  numIter: 2500,
};

/** fcose draws on Math.random: seed it, so the same data gives the same picture. */
function runSeeded(run: () => void): void {
  const random = Math.random;
  Math.random = seededRandom(1);
  try {
    run();
  } finally {
    Math.random = random;
  }
}

function name(t: MapTable, schemas: number): string {
  return schemas > 1 ? t.key : t.table.relationName;
}

function nodeWidth(label: string): number {
  const longest = Math.max(...label.split('\n').map((l) => l.length));
  return Math.max(70, longest * 6.6 + 22);
}

function tablesViewElements(map: DataMap): ElementDefinition[] {
  const schemas = new Set([...map.tables.values()].map((t) => t.table.schemaName)).size;
  const els: ElementDefinition[] = [];
  if (map.hubs.length) els.push({ data: { id: 'lane:hub', label: 'Hubs' }, classes: 'lane' });
  if (map.lookups.length) els.push({ data: { id: 'lane:lookup', label: 'Lookups' }, classes: 'lane' });
  for (const g of map.groups) {
    const [fill, stroke, ink] = g.kind === 'community' ? GROUP_COLORS[g.id % GROUP_COLORS.length] : GRAY;
    els.push({ data: { id: `group:${g.id}`, label: g.label, fill, stroke, ink }, classes: `group ${g.kind}` });
  }
  let y = 0;
  const lanePosition = (): { x: number; y: number } => {
    const p = { x: LANE_X, y };
    y += LANE_STEP;
    return p;
  };
  const node = (t: MapTable, parent: string, position?: { x: number; y: number }): void => {
    const second = t.lane === 'hub' || t.lane === 'lookup'
      ? `${t.refs} refs`
      : t.table.rows !== null ? `~${formatCount(t.table.rows)} rows` : '';
    const external = t.external.length ? ` ↗${t.external.length}` : '';
    const label = `${name(t, schemas)}${external}${second ? `\n${second}` : ''}`;
    els.push({
      data: { id: t.key, label, parent, w: nodeWidth(label) },
      classes: `table lane-${t.lane}${t.external.length ? ' external' : ''}`,
      ...(position ? { position } : {}),
    });
  };
  map.hubs.forEach((k) => node(map.tables.get(k)!, 'lane:hub', lanePosition()));
  if (map.hubs.length && map.lookups.length) y += 40;
  map.lookups.forEach((k) => node(map.tables.get(k)!, 'lane:lookup', lanePosition()));
  for (const g of map.groups) {
    g.tables.forEach((k) => node(map.tables.get(k)!, `group:${g.id}`));
  }
  for (const l of map.links) {
    const classes = ['link', `kind-${l.kind}`, l.status];
    if (l.crossGroup) classes.push('cross');
    if (l.toLane) classes.push(`to-${l.toLane}`);
    if (l.selfLoop) classes.push('loop');
    els.push({
      data: {
        id: `link:${l.key}`, link: l.key, source: l.source, target: l.target,
        label: l.edges.length > 1 ? `${l.edges.length} links` : '',
        opacity: 0.45 + 0.55 * l.confidence,
      },
      classes: classes.join(' '),
    });
  }
  return els;
}

/** Groups by fcose (packed, members together), shifted right of the lanes; Unconnected as a grid under them. */
function layoutTables(cy: Core, map: DataMap): void {
  const grouped = cy.nodes('node.group').not('.unconnected');
  const members = grouped.children();
  const eles = grouped.union(members);
  const withEdges = eles.union(members.edgesWith(members));
  if (members.nonempty()) {
    runSeeded(() => withEdges.layout(FCOSE as cytoscape.LayoutOptions).run());
    const bb = members.boundingBox();
    members.positions((n) => ({ x: n.position('x') - bb.x1 + GROUPS_LEFT, y: n.position('y') - bb.y1 }));
  }
  const unconnected = map.groups.find((g) => g.kind === 'unconnected');
  if (unconnected) {
    const top = members.nonempty() ? members.boundingBox().y2 + 90 : 0;
    const columns = Math.max(3, Math.ceil(Math.sqrt(unconnected.tables.length) * 1.6));
    unconnected.tables.forEach((k, i) => {
      cy.$id(k).position({ x: GROUPS_LEFT + (i % columns) * 140, y: top + Math.floor(i / columns) * 56 });
    });
  }
}

function groupsViewElements(map: DataMap): ElementDefinition[] {
  const els: ElementDefinition[] = [];
  for (const g of map.groups) {
    const [fill, stroke, ink] = g.kind === 'community' ? GROUP_COLORS[g.id % GROUP_COLORS.length] : GRAY;
    const size = 34 + 9 * Math.sqrt(g.tables.length);
    const label = g.label.replace(' · ', '\n');
    els.push({
      data: { id: `group:${g.id}`, group: g.id, label, fill, stroke, ink, h: size, w: Math.max(size * 1.8, nodeWidth(label)) },
      classes: 'gnode',
    });
  }
  for (const k of map.hubs) {
    const t = map.tables.get(k)!;
    const label = `${t.table.relationName}\n${t.refs} refs`;
    els.push({ data: { id: k, label, fill: HUB[0], stroke: HUB[1], ink: HUB[2], h: 40, w: nodeWidth(label) }, classes: 'gnode ghub' });
  }
  for (const l of groupLinks(map, false)) {
    els.push({
      data: { id: `glink:${l.key}`, source: l.source, target: l.target, label: String(l.count), width: 1 + Math.log2(l.count + 1) },
      classes: `glink${l.target.startsWith('group:') ? '' : ' to-hub'}`,
    });
  }
  return els;
}

const STYLE: cytoscape.StylesheetJson = [
  {
    selector: 'node.table',
    style: {
      shape: 'round-rectangle', width: 'data(w)', height: 34, 'background-color': '#ffffff', 'border-width': 1,
      'border-color': '#cbcbc6', label: 'data(label)', 'font-size': 11, color: '#1d1d1b', 'text-valign': 'center',
      'text-halign': 'center', 'text-wrap': 'wrap', 'line-height': 1.25, 'min-zoomed-font-size': 7,
    },
  },
  { selector: 'node.lane-hub', style: { 'background-color': HUB[0], 'border-color': HUB[1], color: HUB[2] } },
  { selector: 'node.lane-lookup', style: { 'background-color': GRAY[0], 'border-color': GRAY[1], color: GRAY[2] } },
  { selector: 'node.external', style: { 'border-style': 'double', 'border-width': 3 } },
  {
    selector: 'node.group',
    style: {
      shape: 'round-rectangle', 'background-color': 'data(fill)', 'background-opacity': 0.75, 'border-width': 1,
      'border-color': 'data(stroke)', label: 'data(label)', 'text-valign': 'top', 'text-halign': 'center',
      'text-margin-y': -4, 'font-size': 13, 'font-weight': 600, color: 'data(ink)', padding: '16px',
    },
  },
  {
    selector: 'node.lane',
    style: {
      shape: 'round-rectangle', 'background-opacity': 0, 'border-width': 1, 'border-style': 'dashed',
      'border-color': '#b4b2a9', label: 'data(label)', 'text-valign': 'top', 'text-halign': 'center',
      'text-margin-y': -4, 'font-size': 13, 'font-weight': 600, color: '#62625e', padding: '14px',
    },
  },
  {
    selector: 'edge.link',
    style: {
      'curve-style': 'bezier', width: 1.3, 'line-color': LINE, 'target-arrow-shape': 'triangle',
      'target-arrow-color': LINE, 'arrow-scale': 0.8, opacity: 'data(opacity)' as unknown as number,
      label: 'data(label)', 'font-size': 9, color: '#62625e', 'text-background-color': '#ffffff',
      'text-background-opacity': 1, 'text-background-padding': '2px', 'min-zoomed-font-size': 8,
    },
  },
  { selector: 'edge.kind-inferred', style: { 'line-style': 'dashed' } },
  { selector: 'edge.kind-polymorphic, edge.kind-jsonb', style: { 'line-style': 'dotted' } },
  { selector: 'edge.cross', style: { 'line-color': ACCENT, 'target-arrow-color': ACCENT, width: 1.6 } },
  { selector: 'edge.to-hub', style: { opacity: 0.22, width: 0.8 } },
  { selector: 'edge.unresolved', style: { 'line-color': WARNING, 'target-arrow-color': WARNING, 'line-style': 'dashed' } },
  { selector: 'edge.loop', style: { 'loop-direction': '-45deg', 'loop-sweep': '-90deg', 'control-point-step-size': 36 } },
  {
    selector: 'node.gnode',
    style: {
      shape: 'round-rectangle', width: 'data(w)', height: 'data(h)', 'background-color': 'data(fill)',
      'border-width': 1.5, 'border-color': 'data(stroke)', label: 'data(label)', color: 'data(ink)', 'font-size': 13,
      'font-weight': 600, 'text-valign': 'center', 'text-halign': 'center', 'text-wrap': 'wrap', 'line-height': 1.3,
    },
  },
  {
    selector: 'edge.glink',
    style: {
      'curve-style': 'bezier', width: 'data(width)', 'line-color': '#b4b2a9', 'target-arrow-shape': 'triangle',
      'target-arrow-color': '#b4b2a9', 'arrow-scale': 0.8, label: 'data(label)', 'font-size': 10, color: '#62625e',
      'text-background-color': '#ffffff', 'text-background-opacity': 1, 'text-background-padding': '2px',
    },
  },
  { selector: 'edge.glink.to-hub', style: { opacity: 0.35 } },
  { selector: '.hidden', style: { display: 'none' } },
  { selector: '.faded', style: { opacity: 0.12 } },
  { selector: 'edge.near', style: { opacity: 1, width: 1.8, 'z-index': 9 } },
  { selector: 'node.selected', style: { 'border-width': 2.5, 'border-color': ACCENT } },
  { selector: 'edge.selected', style: { width: 2.6, opacity: 1, 'z-index': 10 } },
];
