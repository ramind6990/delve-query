/** Backend times come as Postgres text (`2026-12-07 20:35:39.123+00`); turns them into a Date. */
export function parseTime(text: string | null | undefined): Date | null {
  if (!text) return null;
  let iso = text.trim().replace(' ', 'T');
  iso = iso.replace(/([+-]\d{2})$/, '$1:00');
  const date = new Date(iso);
  return Number.isNaN(date.getTime()) ? null : date;
}

/** 950 → "950", 12 400 → "12.4k", 1 230 000 → "1.23M". */
export function formatCount(value: number | null | undefined): string {
  if (value == null) return '';
  if (value < 1000) return String(Math.round(value));
  if (value < 1_000_000) return `${(value / 1000).toFixed(value < 10_000 ? 1 : 0)}k`;
  return `${(value / 1_000_000).toFixed(2)}M`;
}

/** Seconds between two times (end defaults to now): "8s", "3m 12s", "1h 4m". */
export function formatDuration(start: string | null | undefined, end?: string | null, now = Date.now()): string {
  const from = parseTime(start);
  if (!from) return '';
  const to = parseTime(end)?.getTime() ?? now;
  const seconds = Math.max(0, Math.round((to - from.getTime()) / 1000));
  if (seconds < 60) return `${seconds}s`;
  const minutes = Math.floor(seconds / 60);
  if (minutes < 60) return `${minutes}m ${seconds % 60}s`;
  return `${Math.floor(minutes / 60)}h ${minutes % 60}m`;
}

/** "just now", "4m ago", "2h ago", "3d ago". */
export function formatAgo(time: string | null | undefined, now = Date.now()): string {
  const at = parseTime(time);
  if (!at) return '';
  const seconds = Math.max(0, Math.round((now - at.getTime()) / 1000));
  if (seconds < 45) return 'just now';
  const minutes = Math.round(seconds / 60);
  if (minutes < 60) return `${minutes}m ago`;
  const hours = Math.round(minutes / 60);
  if (hours < 24) return `${hours}h ago`;
  return `${Math.round(hours / 24)}d ago`;
}

/** Local clock time, "20:35:39". */
export function formatClock(time: string | null | undefined): string {
  const at = parseTime(time);
  return at ? at.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' }) : '';
}

/** "query_mining" → "Query mining", "not_run" → "Not run". */
export function humanize(key: string | null | undefined): string {
  if (!key) return '';
  const text = key.replace(/_/g, ' ');
  return text.charAt(0).toUpperCase() + text.slice(1);
}
