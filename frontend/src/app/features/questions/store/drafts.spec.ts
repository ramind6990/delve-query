import { Question, QuestionForm } from '../../../services/api';
import {
  describeAnswer,
  draftProblem,
  fromStoredAnswer,
  isDraftChanged,
  isDraftComplete,
  toAnswerInput,
  toDismissInput,
} from './drafts';

function question(form: QuestionForm, extra: Partial<Question> = {}): Question {
  return {
    id: 7, schemaName: 'public', relationName: 'orders', columnName: 'src', topic: 'meaning', form,
    question: 'What is src?', context: '', allowOther: false, guess: null, guessConfidence: null, evidenceIds: [],
    status: 'open', answeredBy: null, answeredAt: null,
    options: form === 'choice' ? [{ label: 'Channel', implies: null }, { label: 'External id', implies: null }] : [],
    answer: null,
    ...extra,
  };
}

describe('draftProblem', () => {
  it('needs yes or no', () => {
    expect(draftProblem(question('yes_no'), undefined)).toBe('Pick yes or no.');
    expect(isDraftComplete(question('yes_no'), { yesNo: false })).toBe(true);
  });

  it('needs an option, and text with "other"', () => {
    const q = question('choice', { allowOther: true });
    expect(draftProblem(q, {})).toBe('Pick an option.');
    expect(isDraftComplete(q, { choice: 'Channel' })).toBe(true);
    expect(draftProblem(q, { choice: 'other', text: '  ' })).toBe('Write your answer for "Other".');
    expect(isDraftComplete(q, { choice: 'other', text: 'web shop' })).toBe(true);
  });

  it('needs non-blank text', () => {
    expect(draftProblem(question('text'), { text: ' ' })).toBe('Write an answer.');
    expect(isDraftComplete(question('text'), { text: 'A standard' })).toBe(true);
  });
});

describe('toAnswerInput', () => {
  it('sends only the field of the form, trimmed, with the note', () => {
    expect(toAnswerInput(question('yes_no'), { yesNo: true, note: ' sure ' }))
      .toEqual({ questionId: 7, yesNo: true, note: 'sure' });
    expect(toAnswerInput(question('choice'), { choice: 'Channel', text: 'left over', note: '' }))
      .toEqual({ questionId: 7, choice: 'Channel', note: undefined });
    expect(toAnswerInput(question('choice'), { choice: 'other', text: ' 1 web ' }))
      .toEqual({ questionId: 7, choice: 'other', text: '1 web', note: undefined });
    expect(toAnswerInput(question('text'), { text: ' A ' })).toEqual({ questionId: 7, text: 'A', note: undefined });
  });

  it('dismisses with no answer fields', () => {
    expect(toDismissInput(question('text'), { text: 'x', note: 'no idea' }))
      .toEqual({ questionId: 7, dismiss: true, note: 'no idea' });
  });
});

describe('stored answers', () => {
  it('fill the draft so the answer can be changed', () => {
    const q = question('choice', { status: 'answered', answer: { choice: 'other', text: 'web', note: 'n' } });
    expect(fromStoredAnswer(q)).toEqual({ choice: 'other', text: 'web', note: 'n' });
    expect(isDraftChanged(q, { choice: 'other', text: 'web ', note: 'n' })).toBe(false);
    expect(isDraftChanged(q, { choice: 'Channel', note: 'n' })).toBe(true);
  });

  it('read as one line', () => {
    expect(describeAnswer({ yes_no: false })).toBe('No');
    expect(describeAnswer({ choice: 'other', text: 'web' })).toBe('Other: web');
    expect(describeAnswer({ dismissed: true })).toBe("I don't know");
    expect(describeAnswer({ text: 'A standard' })).toBe('A standard');
  });
});
