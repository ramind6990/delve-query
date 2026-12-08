import { TestBed } from '@angular/core/testing';
import { of } from 'rxjs';

import { AuthStore } from '../../../auth';
import { NoticeStore } from '../../../core/notices/notice.store';
import { ChatApi, ChatDatasource, ChatFrame, ChatMessage } from '../../../services/api';
import { CHAT_SOCKET, ChatStore, chatSocketUrl } from './chat.store';

class FakeSocket {
  readyState = 0;
  readonly sent: unknown[] = [];
  onopen: (() => void) | null = null;
  onmessage: ((event: { data: string }) => void) | null = null;
  onclose: (() => void) | null = null;

  constructor(readonly url: string) {}

  send(data: string): void {
    this.sent.push(JSON.parse(data));
  }

  close(): void {
    this.readyState = 3;
    this.onclose?.();
  }

  open(): void {
    this.readyState = 1;
    this.onopen?.();
  }

  receive(frame: ChatFrame): void {
    this.onmessage?.({ data: JSON.stringify(frame) });
  }
}

function message(id: number, role: 'user' | 'assistant', text: string, sql: string | null = null): ChatMessage {
  return { id, role, text, sql, tables: [], assumptions: [], status: role === 'assistant' ? 'done' : null, createdAt: '' };
}

function setUp(available: ChatDatasource[]) {
  const sockets: FakeSocket[] = [];
  const api = { datasources: vi.fn(() => of(available)) };
  const auth = { token: () => 'tok en', isExpired: () => false, logout: vi.fn() };
  TestBed.configureTestingModule({
    providers: [
      ChatStore,
      { provide: AuthStore, useValue: auth },
      { provide: ChatApi, useValue: api },
      {
        provide: CHAT_SOCKET,
        useValue: (url: string) => {
          const s = new FakeSocket(url);
          sockets.push(s);
          return s as unknown as WebSocket;
        },
      },
    ],
  });
  return { sockets, api, auth, store: TestBed.inject(ChatStore), notices: TestBed.inject(NoticeStore) };
}

describe('ChatStore', () => {
  let sockets: FakeSocket[];
  let api: { datasources: ReturnType<typeof vi.fn> };
  let opened: unknown[];
  let store: InstanceType<typeof ChatStore>;
  let notices: InstanceType<typeof NoticeStore>;
  let auth: { token: () => string | null; isExpired: () => boolean; logout: ReturnType<typeof vi.fn> };

  const socket = () => sockets[sockets.length - 1];

  beforeEach(() => {
    localStorage.removeItem('delveq.chat.datasource');
    ({ sockets, api, auth, store, notices } = setUp([{ name: 'ds-a' }, { name: 'ds-b' }]));
    socket().open();
    opened = [...socket().sent];
    socket().sent.length = 0;
    socket().receive({
      type: 'session', datasource: 'ds-a', messages: [message(1, 'user', 'how many orders?'), message(2, 'assistant', '1000', 'SELECT 1')],
      questions: 1, maxQuestions: 20, state: 'ok',
    });
  });

  afterEach(() => store.disconnect());

  it('opens the session about the first harvested datasource once connected', () => {
    expect(store.datasources()).toEqual(['ds-a', 'ds-b']);
    expect(store.datasource()).toBe('ds-a');
    expect(store.locked()).toBe(false);
    expect(opened).toEqual([{ type: 'open', datasource: 'ds-a' }]);
  });

  it('switches the datasource: opens its session and follows the session frame', () => {
    store.selectDatasource('ds-b');
    expect(socket().sent).toEqual([{ type: 'open', datasource: 'ds-b' }]);
    expect(store.loaded()).toBe(false);
    socket().receive({ type: 'session', datasource: 'ds-b', messages: [], questions: 0, maxQuestions: 20, state: 'ok' });
    expect(store.datasource()).toBe('ds-b');
    expect(store.messages()).toEqual([]);
    expect(localStorage.getItem('delveq.chat.datasource')).toBe('ds-b');

    store.selectDatasource('not-listed');
    expect(socket().sent).toHaveLength(1);
  });

  it('loads the datasources again when the backend says one has no harvest', () => {
    socket().receive({ type: 'error', code: 'no_harvest', message: 'No harvest.' });
    expect(api.datasources).toHaveBeenCalledTimes(2);
  });

  it('connects to the chat socket and loads the session', () => {
    expect(socket().url).toBe(chatSocketUrl('tok en'));
    expect(socket().url).toMatch(/\/api\/chat\/ws\?access_token=tok%20en$/);
    expect(store.connected()).toBe(true);
    expect(store.loaded()).toBe(true);
    expect(store.messages().map((m) => m.id)).toEqual([1, 2]);
    expect(store.questions()).toBe(1);
    expect(store.maxQuestions()).toBe(20);
  });

  it('runs a question: question, progress, answer', () => {
    expect(store.ask('  per year?  ')).toBe(true);
    expect(socket().sent).toEqual([{ type: 'ask', text: 'per year?', datasource: 'ds-a' }]);
    expect(store.running()).toBe(true);
    expect(store.ask('another')).toBe(false);

    socket().receive({ type: 'question', text: 'per year?' });
    socket().receive({ type: 'progress', tool: 'run_sql', text: 'Running query' });
    expect(store.messages().at(-1)?.text).toBe('per year?');
    expect(store.messages().at(-1)!.id).toBeLessThan(0);
    expect(store.progress()).toBe('Running query');

    socket().receive({
      type: 'answer', question: message(3, 'user', 'per year?'), message: message(4, 'assistant', '500 a year'),
      questions: 2, maxQuestions: 20, state: 'ok',
    });
    expect(store.messages().map((m) => m.id)).toEqual([1, 2, 3, 4]);
    expect(store.running()).toBe(false);
    expect(store.progress()).toBe('');
    expect(store.questions()).toBe(2);
  });

  it('ignores a blank question', () => {
    expect(store.ask('   ')).toBe(false);
    expect(socket().sent).toEqual([]);
  });

  it('warns near the limit and empties the thread when the session is cleared', () => {
    socket().receive({ type: 'session_near_limit', questions: 19, maxQuestions: 20, text: 'One more question.' });
    expect(notices.notices().at(-1)).toMatchObject({ tone: 'warning', text: 'One more question.' });

    socket().receive({ type: 'session_cleared', reason: 'limit', text: 'Cleared.' });
    expect(store.messages()).toEqual([]);
    expect(store.questions()).toBe(0);
    expect(notices.notices().at(-1)).toMatchObject({ tone: 'info', text: 'Cleared.' });
  });

  it('drops the unstored question when the run fails', () => {
    store.ask('bad');
    socket().receive({ type: 'question', text: 'bad' });
    socket().receive({ type: 'error', code: 'failed', message: 'The agent failed.' });
    expect(store.messages().map((m) => m.id)).toEqual([1, 2]);
    expect(store.running()).toBe(false);
    expect(notices.notices().at(-1)).toMatchObject({ tone: 'danger', text: 'The agent failed.' });
  });

  it('sends clear only when nothing runs', () => {
    store.clear();
    expect(socket().sent).toEqual([{ type: 'clear' }]);
    socket().receive({ type: 'progress', tool: null, text: 'Thinking' });
    store.clear();
    expect(socket().sent).toHaveLength(1);
  });

  it('reconnects after the socket closes', () => {
    vi.useFakeTimers();
    try {
      socket().close();
      expect(store.connected()).toBe(false);
      vi.advanceTimersByTime(1000);
      expect(sockets).toHaveLength(2);
      socket().open();
      expect(socket().sent).toEqual([{ type: 'open', datasource: 'ds-a' }]);
    } finally {
      vi.useRealTimers();
    }
  });

  it('logs out instead of reconnecting once the token expired', () => {
    vi.useFakeTimers();
    try {
      auth.isExpired = () => true;
      socket().close();
      vi.advanceTimersByTime(1000);
      expect(sockets).toHaveLength(1);
      expect(auth.logout).toHaveBeenCalledWith('expired');
    } finally {
      vi.useRealTimers();
    }
  });
});

describe('ChatStore without a harvested datasource', () => {
  afterEach(() => TestBed.resetTestingModule());

  it('stays locked and does not connect', () => {
    const { sockets, store } = setUp([]);
    expect(store.locked()).toBe(true);
    expect(store.datasource()).toBeNull();
    expect(sockets).toHaveLength(0);
    expect(store.ask('anything')).toBe(false);
  });
});
