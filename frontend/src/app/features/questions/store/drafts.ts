import { AnswerInput, OTHER_CHOICE, Question, QuestionStatus, StoredAnswer } from '../../../services/api';

/** What the admin has typed or picked for a question, not sent yet. */
export interface Draft {
  yesNo?: boolean;
  choice?: string;
  /** The answer of a `text` question, or the explanation of choice `other`. */
  text?: string;
  note?: string;
}

/** Questions a human may still answer or change; `resolved` and `stale` are final. */
export function isEditable(status: QuestionStatus): boolean {
  return status === 'open' || status === 'answered' || status === 'dismissed';
}

/** Why the draft cannot be sent yet; null when it can. */
export function draftProblem(q: Question, d: Draft | undefined): string | null {
  switch (q.form) {
    case 'yes_no':
      return d?.yesNo === undefined ? 'Pick yes or no.' : null;
    case 'choice':
      if (!d?.choice) return 'Pick an option.';
      if (d.choice === OTHER_CHOICE) return d.text?.trim() ? null : 'Write your answer for "Other".';
      return null;
    case 'text':
      return d?.text?.trim() ? null : 'Write an answer.';
  }
}

export function isDraftComplete(q: Question, d: Draft | undefined): boolean {
  return draftProblem(q, d) === null;
}

/** The request body for one answer. The draft must be complete. */
export function toAnswerInput(q: Question, d: Draft): AnswerInput {
  const note = d.note?.trim() || undefined;
  switch (q.form) {
    case 'yes_no':
      return { questionId: q.id, yesNo: d.yesNo, note };
    case 'choice':
      return d.choice === OTHER_CHOICE
        ? { questionId: q.id, choice: OTHER_CHOICE, text: d.text!.trim(), note }
        : { questionId: q.id, choice: d.choice, note };
    case 'text':
      return { questionId: q.id, text: d.text!.trim(), note };
  }
}

/** "I don't know", with the draft's note if any. */
export function toDismissInput(q: Question, d: Draft | undefined): AnswerInput {
  return { questionId: q.id, dismiss: true, note: d?.note?.trim() || undefined };
}

/** A draft that shows the stored answer, so it can be changed; empty for open or dismissed questions. */
export function fromStoredAnswer(q: Question): Draft {
  const a = q.answer;
  if (!a || a.dismissed) return a?.note ? { note: a.note } : {};
  const draft: Draft = {};
  if (a.note) draft.note = a.note;
  if (q.form === 'yes_no' && a.yes_no !== undefined) draft.yesNo = a.yes_no;
  if (q.form === 'choice' && a.choice) {
    draft.choice = a.choice;
    if (a.choice === OTHER_CHOICE) draft.text = a.text;
  }
  if (q.form === 'text' && a.text) draft.text = a.text;
  return draft;
}

/** The stored answer as one short line. */
export function describeAnswer(a: StoredAnswer | null): string {
  if (!a) return '';
  if (a.dismissed) return "I don't know";
  if (a.yes_no !== undefined) return a.yes_no ? 'Yes' : 'No';
  if (a.choice) return a.choice === OTHER_CHOICE ? `Other: ${a.text ?? ''}` : a.choice;
  return a.text ?? '';
}

/** True when the draft differs from what is stored (an answered question being changed). */
export function isDraftChanged(q: Question, d: Draft | undefined): boolean {
  const stored = fromStoredAnswer(q);
  const norm = (x: Draft | undefined) => ({
    yesNo: x?.yesNo,
    choice: x?.choice,
    text: x?.text?.trim() || undefined,
    note: x?.note?.trim() || undefined,
  });
  return JSON.stringify(norm(stored)) !== JSON.stringify(norm(d));
}
