# Data map

An ADMIN page (`/data-map`, tab "Data map") that draws the tables of the active datasource and the edges between them.
The tab and the route appear only once the metadata harvest of that datasource is `done` (edges from declared FKs exist
from then on; inferred, polymorphic, jsonb and external edges are added as the table agent runs).

## Backend

`GET /api/graph` (`api/GraphController`, `@PreAuthorize("hasRole('ADMIN')")`, 409 until the metadata harvest is done),
read by `metadata/graph/GraphStore`:

- `tables`: relations of kind `table` / `partitioned_table` with their column count and the active facts `row_count`,
  `table_type` and `description` (highest confidence; null before labeling).
- `edges`: every edge with status `active` or `unresolved`, with child and parent columns, kind, cardinality,
  confidence and note. External edges have no parent.

No layout or grouping on the backend: it serves facts only.

## How the picture is built (`features/data-map/graph-model.ts`)

1. Edges between the same child and parent merge into one drawn link. Self-references are a loop and do not count.
   External edges are a badge on the table (↗ n), not a link.
2. **Lookups**: tables the agent typed `lookup` and referenced by at least 2 tables. Own lane; their links are hidden
   until one end is selected.
3. **Hubs**: `refs(t)` = distinct other tables with an edge to `t` (lookups excluded).
   `hub ⇔ refs ≥ max(4, ⌈0.08 × N⌉)`, N = tables with at least one edge; at most 10 % of N stay hubs (top refs).
   5 tables → none, 50 → refs ≥ 4, 200 → refs ≥ 16. Own lane; links to hubs are faint and can be switched off.
4. **Groups**: Louvain communities (graphology, fixed seed) on the graph without hubs and lookups. Groups of 1–2
   tables join the group they have most links to; groups above 30 tables are split again at a higher resolution;
   tables with no link left go to "Unconnected". A group is named after its most connected table.

## Rendering

Cytoscape.js with the fcose layout (seeded, so the map does not move between visits). Two views:

- **Tables**: groups as boxes, hubs and lookups in lanes on the left. Declared edges solid, inferred dashed,
  polymorphic/jsonb dotted, links between groups in the accent color, unresolved amber (behind a toggle).
- **Groups**: one node per group sized by its table count, plus the hubs; links weighted by the number of edges.
  Double-click a group to open it in the Tables view. Default from 80 tables on.

Clicking a table highlights its links and shows its type, rows, description, references, referenced-by, external
references and a link to Knowledge; clicking a link shows its edges. "Find table" selects a table by name.

`/data-map?demo=200` draws a synthetic schema of that many tables (`graph-demo.ts`, also used by the specs) to check
how the map reads at size.
