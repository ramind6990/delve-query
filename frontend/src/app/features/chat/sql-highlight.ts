/** What a piece of SQL is, for its color. */
export type SqlTokenKind = 'keyword' | 'function' | 'string' | 'number' | 'comment' | 'plain';

export interface SqlToken {
  kind: SqlTokenKind;
  text: string;
}

const KEYWORDS = new Set(
  `select from where and or not null is in as on join left right inner outer full cross lateral group by order
   having limit offset distinct case when then else end union all intersect except with recursive asc desc nulls
   first last between like ilike similar exists any some true false over partition rows range unbounded preceding
   following current row filter within interval cast using natural fetch next only values default
   date time timestamp boolean integer int bigint numeric text varchar`
    .split(/\s+/)
    .filter(Boolean),
);

/**
 * Comments, strings, quoted identifiers, numbers, words, then anything else one character at a time. The SQL comes
 * from the agent (PostgreSQL), so this only colors it: it never has to parse it.
 */
const TOKEN = /(--[^\n]*|\/\*[\s\S]*?(?:\*\/|$))|('(?:[^']|'')*'?)|("(?:[^"]|"")*"?)|(\b\d+(?:\.\d+)?\b)|([A-Za-z_][A-Za-z0-9_$]*)|([\s\S])/g;

/** Splits SQL into colored pieces; joined back, the pieces are the SQL unchanged. */
export function highlightSql(sql: string): SqlToken[] {
  const tokens: SqlToken[] = [];
  const push = (kind: SqlTokenKind, text: string) => {
    const last = tokens[tokens.length - 1];
    if (last && last.kind === kind && kind === 'plain') last.text += text;
    else tokens.push({ kind, text });
  };
  for (const m of sql.matchAll(TOKEN)) {
    const [text, comment, string, , number, word] = m;
    if (comment) push('comment', text);
    else if (string) push('string', text);
    else if (number) push('number', text);
    else if (word) {
      const next = sql.slice(m.index + text.length).match(/^\s*\(/);
      if (KEYWORDS.has(word.toLowerCase())) push('keyword', text);
      else if (next) push('function', text);
      else push('plain', text);
    } else push('plain', text);
  }
  return tokens;
}
