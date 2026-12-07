/** One line for a fact's stored JSON value, by field; unknown shapes fall back to compact JSON. */

type Json = unknown;
type Obj = Record<string, Json>;

const MAX = 160;

function isObj(v: Json): v is Obj {
  return typeof v === 'object' && v !== null && !Array.isArray(v);
}

function arr(v: Json): Json[] {
  return Array.isArray(v) ? v : [];
}

function num(v: Json): string {
  return typeof v === 'number' ? v.toLocaleString('en-US', { maximumFractionDigits: 3 }) : text(v);
}

export function pct(v: Json): string {
  const p = (typeof v === 'number' ? v : Number(v)) * 100;
  if (!Number.isFinite(p)) return '';
  return p === 0 || p >= 1 ? `${Math.round(p)}%` : `${Math.round(p * 10) / 10}%`;
}

function text(v: Json): string {
  if (v === null || v === undefined) return '—';
  if (typeof v === 'string') return v;
  if (typeof v === 'number' || typeof v === 'boolean') return String(v);
  return compact(v);
}

function compact(v: Json): string {
  const s = JSON.stringify(v) ?? '';
  return s.length > MAX ? `${s.slice(0, MAX - 1)}…` : s;
}

function plural(n: Json, word: string): string {
  return `${num(n)} ${word}${n === 1 ? '' : 's'}`;
}

function keys(v: Json): string {
  return arr(isObj(v) ? v['keys'] : null)
    .filter(isObj)
    .map((k) => `${k['kind'] === 'primary_key' ? 'PK' : 'UNIQUE'} (${arr(k['columns']).join(', ')})`)
    .join(' · ');
}

const BY_FIELD: Record<string, (v: Obj) => string> = {
  allowed_values: (v) => `${arr(v['values']).map(text).join(', ')}${v['source'] ? ` (${text(v['source'])})` : ''}`,
  common_values: (v) =>
    arr(v['values']).slice(0, 6).map((x) => (Array.isArray(x) ? `${text(x[0])} ${pct(x[1])}` : text(x))).join(', '),
  value_range: (v) => `${text(v['min'])} … ${text(v['max'])}`,
  example_values: (v) => arr(v['examples']).map(text).join(', '),
  table_keys: keys,
  key_membership: keys,
  numeric_shape: (v) => `${num(v['min'])} … ${num(v['max'])} · median ${num(v['median'])}`,
  text_length: (v) =>
    `${num(v['min'])}–${num(v['max'])} chars · median ${num(v['median'])}${v['free_text'] ? ' · free text' : ''}`,
  shape_masks: (v) => arr(v['masks']).filter(isObj).slice(0, 3).map((m) => `${text(m['mask'])} ${pct(m['share'])}`).join(', '),
  value_formats: (v) => arr(v['formats']).filter(isObj).map((f) => `${text(f['format'])} ${pct(f['share'])}`).join(', '),
  pii: (v) => (v['pii'] ? arr(v['kinds']).map(text).join(', ') || 'yes' : 'none'),
  query_activity: (v) =>
    `${plural(v['statements'], 'statement')}, ${plural(v['calls'], 'call')} · ${num(v['read_calls'])} read, ${num(v['write_calls'])} write`,
  usual_filters: (v) =>
    arr(v['filters']).filter(isObj)
      .map((f) => `${text(f['column'])} ${text(f['predicate']).replace(/_/g, ' ')} ${pct(f['share_calls'])}`)
      .join(', ') || 'none',
  column_usage: (v) =>
    Object.entries(v)
      .filter(([, u]) => isObj(u) && Number(u['statements']) > 0)
      .map(([clause, u]) => `${clause.replace(/_/g, ' ')} ${plural((u as Obj)['statements'], 'statement')}`)
      .join(' · ') || 'not used',
};

/** `null_fraction` 0.25 → "25%", `row_count` 1204551 → "1,204,551", objects by field, else compact JSON. */
export function formatFactValue(field: string, value: Json): string {
  if (value === null || value === undefined) return '—';
  if (field === 'null_fraction') return pct(value);
  if (typeof value === 'number') return num(value);
  if (typeof value === 'string' || typeof value === 'boolean') return String(value);
  if (field === 'value_aliases') {
    const aliased = arr(value).filter(isObj).filter((a) => arr(a['aliases']).length > 0);
    return aliased.map((a) => `${text(a['value'])} = ${arr(a['aliases']).map(text).join(', ')}`).join('; ') || 'none';
  }
  if (Array.isArray(value)) {
    return value.every((x) => typeof x !== 'object' || x === null) ? value.map(text).join(', ') : compact(value);
  }
  const f = BY_FIELD[field];
  if (f && isObj(value)) {
    try {
      const line = f(value);
      if (line) return line;
    } catch {
      // unexpected shape: fall through
    }
  }
  return compact(value);
}

/** The question id a `pending` fact waits on (its value holds it), e.g. 7 for "q7" or 7. */
export function pendingQuestion(value: Json): number | null {
  const n = Number(String(value ?? '').replace(/^q/i, ''));
  return Number.isInteger(n) && n > 0 ? n : null;
}
