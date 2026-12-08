import { wordSteps } from './progress-line';

describe('wordSteps', () => {
  it('erases the old text from its end, then types the new one from its beginning', () => {
    expect(wordSteps('Reading the card', 'Running query')).toEqual([
      'Reading the',
      'Reading',
      '',
      'Running',
      'Running query',
    ]);
  });

  it('types from nothing and erases to nothing', () => {
    expect(wordSteps('', 'Thinking')).toEqual(['Thinking']);
    expect(wordSteps('Running query', '')).toEqual(['Running', '']);
  });

  it('ends on the new text', () => {
    const steps = wordSteps('Searching tables for “orders”', 'Reading the card of public.orders');
    expect(steps.at(-1)).toBe('Reading the card of public.orders');
  });
});
