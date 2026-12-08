import { highlightSql } from './sql-highlight';

const kinds = (sql: string) => highlightSql(sql).filter((t) => t.kind !== 'plain').map((t) => `${t.kind}:${t.text}`);

describe('highlightSql', () => {
  it('keeps the SQL unchanged when joined back', () => {
    const sql = "SELECT wh_cd, COUNT(DISTINCT order_id) AS n\nFROM public.shipments\nWHERE note = 'it''s' -- done\nLIMIT 50";
    expect(highlightSql(sql).map((t) => t.text).join('')).toBe(sql);
  });

  it('colors keywords, functions, numbers, strings and comments', () => {
    expect(kinds("SELECT COUNT(DISTINCT order_id) FROM t WHERE s = 'x' LIMIT 50 -- top")).toEqual([
      'keyword:SELECT',
      'function:COUNT',
      'keyword:DISTINCT',
      'keyword:FROM',
      'keyword:WHERE',
      "string:'x'",
      'keyword:LIMIT',
      'number:50',
      'comment:-- top',
    ]);
  });

  it('leaves identifiers and quoted names plain', () => {
    expect(kinds('select "Order" , order_id2 from public.orders')).toEqual(['keyword:select', 'keyword:from']);
  });
});
