/** `schema.relation`, the key a table goes by everywhere in the UI. */
export function tableKey(t: { schemaName: string; relationName: string }): string {
  return `${t.schemaName}.${t.relationName}`;
}
