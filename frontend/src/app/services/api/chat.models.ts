/** The chat WebSocket of the backend (docs/chat-session.md). */
export const CHAT_WS_PATH = '/api/chat/ws';

export type ChatRole = 'user' | 'assistant';
/** Where the session stands after an answer. */
export type ChatSessionState = 'ok' | 'near_limit' | 'cleared';
export type ChatClearReason = 'limit' | 'user' | 'datasource';
export type ChatErrorCode = 'empty' | 'busy' | 'no_harvest' | 'no_answer' | 'failed' | 'bad_request';

/** A datasource the chat can ask about (its harvest is finished). */
export interface ChatDatasource {
  name: string;
}

/** A stored question or answer. An answer keeps its SQL, the tables it used and its assumptions. */
export interface ChatMessage {
  /** Negative for a question shown before the backend stored it. */
  id: number;
  role: ChatRole;
  text: string;
  sql: string | null;
  tables: string[] | null;
  assumptions: string[] | null;
  /** The agent run's status, for an answer. */
  status: string | null;
  createdAt: string;
}

/** Frames the server sends. */
export type ChatFrame =
  | {
      type: 'session';
      datasource: string;
      messages: ChatMessage[];
      questions: number;
      maxQuestions: number;
      state: ChatSessionState;
    }
  | { type: 'question'; text: string }
  | { type: 'progress'; tool: string | null; text: string }
  | {
      type: 'answer';
      question: ChatMessage;
      message: ChatMessage;
      questions: number;
      maxQuestions: number;
      state: ChatSessionState;
    }
  | { type: 'session_near_limit'; questions: number; maxQuestions: number; text: string }
  | { type: 'session_cleared'; reason: ChatClearReason; text: string }
  | { type: 'error'; code: ChatErrorCode; message: string };

/** Frames the client sends. */
export type ChatRequest =
  | { type: 'open'; datasource: string }
  | { type: 'ask'; text: string; datasource: string }
  | { type: 'clear' };
