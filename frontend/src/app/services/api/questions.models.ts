import { BatchTable } from './agent.models';

export type QuestionForm = 'yes_no' | 'choice' | 'text';
/** `open -> answered | dismissed -> resolved`; `stale` when the subject is gone. */
export type QuestionStatus = 'open' | 'answered' | 'dismissed' | 'resolved' | 'stale';

/** One option of a `choice` question: what to pick, and what the agent does with it. */
export interface QuestionOption {
  label: string;
  implies: string | null;
}

/** The answer as stored on the question. */
export interface StoredAnswer {
  yes_no?: boolean;
  choice?: string;
  text?: string;
  note?: string;
  dismissed?: boolean;
}

/** An escalated question as the backend sends it: `options` and `answer` are JSON text. */
export interface QuestionDto {
  id: number;
  schemaName: string;
  relationName: string;
  columnName: string | null;
  topic: string;
  form: QuestionForm;
  question: string;
  context: string;
  options: string | null;
  allowOther: boolean;
  guess: string | null;
  guessConfidence: number | null;
  evidenceIds: string[];
  status: QuestionStatus;
  answer: string | null;
  answeredBy: string | null;
  answeredAt: string | null;
}

/** A question with its JSON fields parsed. */
export interface Question extends Omit<QuestionDto, 'options' | 'answer'> {
  options: QuestionOption[];
  answer: StoredAnswer | null;
}

/** One answer for `POST /api/questions/answers`: exactly one of yesNo / choice / text, or dismiss. */
export interface AnswerInput {
  questionId: number;
  yesNo?: boolean;
  choice?: string;
  text?: string;
  note?: string;
  dismiss?: boolean;
}

export interface Answered {
  question: string;
  status: QuestionStatus;
  evidence: string | null;
  schemaName: string;
  relationName: string;
}

export interface AnswersResponse {
  answered: Answered[];
  /** The tables answered on, as the batch flow now sees them. */
  tables: BatchTable[];
}

/** 400 body: problems by question id (0 = the request as a whole). */
export type AnswerProblems = Record<string, string[]>;

/** `choice` value for an answer outside the options. */
export const OTHER_CHOICE = 'other';
