import { InjectionToken, computed, inject } from '@angular/core';
import { patchState, signalStore, withComputed, withHooks, withMethods, withState } from '@ngrx/signals';

import { AuthStore } from '../../../auth';
import { NoticeStore } from '../../../core/notices/notice.store';
import { CHAT_WS_PATH, ChatFrame, ChatMessage, ChatRequest } from '../../../services/api';

/** Opens the chat socket; replaced by a fake in tests. */
export const CHAT_SOCKET = new InjectionToken<(url: string) => WebSocket>('CHAT_SOCKET', {
  providedIn: 'root',
  factory: () => (url: string) => new WebSocket(url),
});

/** Waits before reconnecting: the first retry, the second, then every later one. */
const RECONNECT_MS = [1000, 2000, 5000];
/** How long the near-limit and cleared notices stay. */
export const CHAT_NOTICE_MS = 3000;
const OPEN = 1;

/** The socket's URL; the token goes in the query, since a browser cannot set headers on a WebSocket handshake. */
export function chatSocketUrl(token: string | null, loc: Pick<Location, 'protocol' | 'host'> = location): string {
  const base = `${loc.protocol === 'https:' ? 'wss' : 'ws'}://${loc.host}${CHAT_WS_PATH}`;
  return token ? `${base}?access_token=${encodeURIComponent(token)}` : base;
}

interface ChatViewState {
  /** The session's questions and answers, oldest first; a question not stored yet has a negative id. */
  messages: ChatMessage[];
  questions: number;
  maxQuestions: number;
  /** A question of this user is being answered (from any tab). */
  running: boolean;
  /** What the agent does now ("Searching tables for …"); empty when nothing runs. */
  progress: string;
  connected: boolean;
  /** The first `session` frame came. */
  loaded: boolean;
}

const initialState: ChatViewState = {
  messages: [],
  questions: 0,
  maxQuestions: 0,
  running: false,
  progress: '',
  connected: false,
  loaded: false,
};

let nextPendingId = -1;

function pendingQuestion(text: string): ChatMessage {
  return {
    id: nextPendingId--, role: 'user', text, sql: null, tables: [], assumptions: [], status: null,
    createdAt: new Date().toISOString(),
  };
}

const stored = (messages: ChatMessage[]) => messages.filter((m) => m.id > 0);

/**
 * The chat page's connection to `/api/chat/ws`: the user's one session, the question being answered and its
 * progress. Provided by the page, so the socket lives as long as the page. Reconnects by itself; every connect gets
 * the session again. A connect with an expired token logs the user out instead.
 */
export const ChatStore = signalStore(
  withState(initialState),
  withComputed((store) => ({
    empty: computed(() => store.messages().length === 0),
  })),
  withMethods((store) => {
    const notices = inject(NoticeStore);
    const openSocket = inject(CHAT_SOCKET);
    const auth = inject(AuthStore);
    let socket: WebSocket | null = null;
    let retries = 0;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let stopped = false;

    const handle = (frame: ChatFrame): void => {
      switch (frame.type) {
        case 'session':
          patchState(store, {
            messages: frame.messages, questions: frame.questions, maxQuestions: frame.maxQuestions, loaded: true,
            running: false, progress: '',
          });
          break;
        case 'question':
          patchState(store, { messages: [...stored(store.messages()), pendingQuestion(frame.text)], running: true });
          break;
        case 'progress':
          patchState(store, { running: true, progress: frame.text });
          break;
        case 'answer':
          patchState(store, {
            messages: [...stored(store.messages()), frame.question, frame.message],
            questions: frame.questions, maxQuestions: frame.maxQuestions, running: false, progress: '',
          });
          break;
        case 'session_near_limit':
          notices.push('warning', frame.text, CHAT_NOTICE_MS);
          break;
        case 'session_cleared':
          patchState(store, { messages: [], questions: 0 });
          notices.push('info', frame.text, CHAT_NOTICE_MS);
          break;
        case 'error':
          // busy: another question runs, and its answer comes to this tab too.
          if (frame.code !== 'busy') {
            patchState(store, { messages: stored(store.messages()), running: false, progress: '' });
          }
          notices.push('danger', frame.message);
          break;
      }
    };

    const connect = (): void => {
      stopped = false;
      clearTimeout(timer);
      if (auth.isExpired()) {
        stopped = true;
        auth.logout('expired');
        return;
      }
      const ws = openSocket(chatSocketUrl(auth.token()));
      socket = ws;
      ws.onopen = () => {
        if (socket !== ws) return;
        retries = 0;
        patchState(store, { connected: true });
      };
      ws.onmessage = (event: MessageEvent) => {
        if (socket !== ws) return;
        try {
          handle(JSON.parse(String(event.data)) as ChatFrame);
        } catch {
          // not a frame of ours
        }
      };
      ws.onclose = () => {
        if (socket !== ws) return;
        socket = null;
        patchState(store, { connected: false, running: false, progress: '', messages: stored(store.messages()) });
        if (!stopped) {
          timer = setTimeout(connect, RECONNECT_MS[Math.min(retries++, RECONNECT_MS.length - 1)]);
        }
      };
    };

    const send = (request: ChatRequest): boolean => {
      if (!socket || socket.readyState !== OPEN) {
        notices.push('danger', 'The chat is not connected. Try again in a moment.');
        return false;
      }
      socket.send(JSON.stringify(request));
      return true;
    };

    return {
      connect,
      disconnect(): void {
        stopped = true;
        clearTimeout(timer);
        const ws = socket;
        socket = null;
        ws?.close();
        patchState(store, { connected: false });
      },
      /** Sends a question; false when it was not sent (blank, a question runs, not connected). */
      ask(text: string): boolean {
        const question = text.trim();
        if (!question || store.running()) return false;
        if (!send({ type: 'ask', text: question })) return false;
        patchState(store, { running: true });
        return true;
      },
      clear(): void {
        if (!store.running()) send({ type: 'clear' });
      },
    };
  }),
  withHooks({
    onInit(store) {
      store.connect();
    },
    onDestroy(store) {
      store.disconnect();
    },
  }),
);
