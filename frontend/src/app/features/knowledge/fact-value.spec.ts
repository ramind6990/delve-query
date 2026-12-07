import { formatFactValue, pendingQuestion } from './fact-value';

describe('formatFactValue', () => {
  it('formats scalars by field', () => {
    expect(formatFactValue('row_count', 1204551)).toBe('1,204,551');
    expect(formatFactValue('null_fraction', 0.25)).toBe('25%');
    expect(formatFactValue('null_fraction', 0)).toBe('0%');
    expect(formatFactValue('table_type', 'current_state')).toBe('current_state');
    expect(formatFactValue('soft_delete', null)).toBe('—');
    expect(formatFactValue('synonyms', ['buyers', 'shop customers'])).toBe('buyers, shop customers');
  });

  it('formats known object shapes', () => {
    expect(formatFactValue('allowed_values', { source: 'check', values: ['pending', 'paid'], complete: true }))
      .toBe('pending, paid (check)');
    expect(formatFactValue('common_values', { values: [['t', 0.945], ['f', 0.055]], complete: true })).toBe('t 95%, f 6%');
    expect(formatFactValue('value_range', { min: 1, max: 200 })).toBe('1 … 200');
    expect(formatFactValue('table_keys', { keys: [{ kind: 'primary_key', columns: ['id'] }, { kind: 'unique', columns: ['email'] }] }))
      .toBe('PK (id) · UNIQUE (email)');
    expect(formatFactValue('pii', { pii: false, kinds: [] })).toBe('none');
    expect(formatFactValue('pii', { pii: true, kinds: ['email'] })).toBe('email');
    expect(formatFactValue('usual_filters', { filters: [{ column: 'delivered_at', predicate: 'is_null', share_calls: 0.8571 }] }))
      .toBe('delivered_at is null 86%');
    expect(formatFactValue('column_usage', { join: { statements: 0 }, group_by: { calls: 6, statements: 1 } }))
      .toBe('group by 1 statement');
    expect(formatFactValue('value_aliases', [{ value: 't', aliases: ['true'] }, { value: 'f', aliases: [] }])).toBe('t = true');
    expect(formatFactValue('value_aliases', [{ value: 'pending', aliases: [] }])).toBe('none');
  });

  it('falls back to compact JSON', () => {
    expect(formatFactValue('future_field', { a: 1 })).toBe('{"a":1}');
    expect(formatFactValue('table_keys', { nope: true })).toBe('{"nope":true}');
  });
});

describe('pendingQuestion', () => {
  it('reads the question id', () => {
    expect(pendingQuestion('q7')).toBe(7);
    expect(pendingQuestion(7)).toBe(7);
    expect(pendingQuestion('x')).toBeNull();
  });
});
