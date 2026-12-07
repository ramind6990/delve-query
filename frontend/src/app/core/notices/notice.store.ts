import { patchState, signalStore, withMethods, withState } from '@ngrx/signals';

export type NoticeTone = 'info' | 'success' | 'warning' | 'danger';

export interface Notice {
  id: number;
  tone: NoticeTone;
  text: string;
}

let nextId = 1;

/** App-wide toasts. Any page or store pushes; the shell shows them. */
export const NoticeStore = signalStore(
  { providedIn: 'root' },
  withState({ notices: [] as Notice[] }),
  withMethods((store) => {
    const dismiss = (id: number) => patchState(store, { notices: store.notices().filter((n) => n.id !== id) });
    return {
      dismiss,
      push(tone: NoticeTone, text: string, ttlMs = tone === 'danger' ? 10000 : 5000): void {
        const notice = { id: nextId++, tone, text };
        patchState(store, { notices: [...store.notices().slice(-4), notice] });
        setTimeout(() => dismiss(notice.id), ttlMs);
      },
    };
  }),
);
