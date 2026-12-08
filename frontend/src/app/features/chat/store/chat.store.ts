import { InjectionToken, computed, inject } from '@angular/core';
import { patchState, signalStore, withComputed, withHooks, withMethods, withState } from '@ngrx/signals';

import { AuthStore } from '../../../auth';
import { NoticeStore } from '../../../core/notices/notice.store';
import { apiErrorMessage } from '../../../core/http/api-error';
import { CHAT_WS_PATH, ChatApi, ChatFrame, ChatMessage, ChatRequest } from '../../../services/api';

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
const DATASOURCE_KEY = 'delveq.chat.datasource';

function savedDatasource(): string | null {
  try {
    return localStorage.getItem(DATASOURCE_KEY);
  } catch {
    return null;
  }
}

function saveDatasource(name: string): void {
  try {
    localStorage.setItem(DATASOURCE_KEY, name);
  } catch {
    // storage unavailable: the first datasource is picked next time
  }
}

/** The socket's URL; the token goes in the query, since a browser cannot set headers on a WebSocket handshake. */
export function chatSocketUrl(token: string | null, loc: Pick<Location, 'protocol' | 'host'> = location): string {
  const base = `${loc.protocol === 'https:' ? 'wss' : 'ws'}://${loc.host}${CHAT_WS_PATH}`;
  return token ? `${base}?access_token=${encodeURIComponent(token)}` : base;
}

interface ChatViewState {
  /** Datasources with a finished harvest; null until loaded. */
  datasources: string[] | null;
  /** Why the list could not be loaded; empty when it was. */
  datasourcesError: string;
  /** The datasource the session is about; null when there is none to pick. */
  datasource: string | null;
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
  datasources: null,
  datasourcesError: '',
  datasource: null,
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
 * The chat page's connection to `/api/chat/ws`: the datasources it can ask about, the user's one session (about the
 * picked datasource), the question being answered and its progress. Provided by the page, so the socket lives as long
 * as the page. Connects only when a datasource has a finished harvest; reconnects by itself and opens the session again
 * on every connect. A connect with an expired token logs the user out instead.
 */
export const ChatStore = signalStore(
  withState(initialState),
  withComputed((store) => ({
    empty: computed(() => store.messages().length === 0),
    /** No datasource has a finished harvest: nothing to ask about. */
    locked: computed(() => store.datasources() !== null && store.datasources()!.length === 0),
  })),
  withMethods((store) => {
    const notices = inject(NoticeStore);
    const api = inject(ChatApi);
    const openSocket = inject(CHAT_SOCKET);
    const auth = inject(AuthStore);
    let socket: WebSocket | null = null;
    let retries = 0;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let stopped = false;

    const handle = (frame: ChatFrame): void => {
      switch (frame.type) {
        case 'session':
          saveDatasource(frame.datasource);
          patchState(store, {
            datasource: frame.datasource, messages: frame.messages, questions: frame.questions, maxQuestions: frame.maxQuestions, loaded: true,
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
          // the list was stale (a re-harvest started, or documents failed): load it again
          if (frame.code === 'no_harvest') loadDatasources();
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
        const datasource = store.datasource();
        if (datasource) send({ type: 'open', datasource });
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

    const disconnect = (): void => {
      stopped = true;
      clearTimeout(timer);
      const ws = socket;
      socket = null;
      ws?.close();
      patchState(store, { connected: false });
    };

    /** Loads the datasources with a finished harvest, keeps the picked one if still there, connects when any. */
    function loadDatasources(): void {
      api.datasources().subscribe({
        next: (list) => {
          const names = list.map((d) => d.name);
          const wanted = store.datasource() ?? savedDatasource();
          const datasource = wanted && names.includes(wanted) ? wanted : (names[0] ?? null);
          const switched = datasource !== store.datasource();
          patchState(store, { datasources: names, datasourcesError: '', datasource });
          if (!datasource) {
            disconnect();
            patchState(store, { messages: [], questions: 0, loaded: false });
          } else if (!socket) {
            connect();
          } else if (switched) {
            patchState(store, { loaded: false });
            send({ type: 'open', datasource });
          }
        },
        error: (error: unknown) => patchState(store, { datasources: [], datasourcesError: apiErrorMessage(error) }),
      });
    }

    return {
      connect,
      disconnect,
      loadDatasources,
      /** Switches the session to another datasource (the backend clears the old session). */
      selectDatasource(name: string): void {
        if (name === store.datasource() || store.running() || !store.datasources()?.includes(name)) return;
        saveDatasource(name);
        patchState(store, { datasource: name, loaded: false });
        send({ type: 'open', datasource: name });
      },
      /** Sends a question; false when it was not sent (blank, a question runs, not connected). */
      ask(text: string): boolean {
        const question = text.trim();
        const datasource = store.datasource();
        if (!question || !datasource || store.running()) return false;
        if (!send({ type: 'ask', text: question, datasource })) return false;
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
      store.loadDatasources();
    },
    onDestroy(store) {
      store.disconnect();
    },
  }),
);
