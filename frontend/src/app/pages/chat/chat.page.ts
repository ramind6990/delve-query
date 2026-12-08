import { ChangeDetectionStrategy, Component, inject } from '@angular/core';

import { ChatThread } from '../../features/chat/components/chat-thread/chat-thread';
import { Composer } from '../../features/chat/components/composer/composer';
import { ChatStore } from '../../features/chat/store/chat.store';
import { Icon } from '../../shared/ui/icon/icon';

/** The assistant: the user's one session as a thread, the agent's progress, and the message box at the bottom. */
@Component({
  selector: 'app-chat-page',
  imports: [ChatThread, Composer, Icon],
  providers: [ChatStore],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="card chat">
      <div class="card-head">
        <h2>Chat</h2>
        <span class="spacer"></span>
        @if (!store.connected()) {
          <span class="pill tone-danger">offline</span>
        }
        @if (store.maxQuestions()) {
          <span class="muted count">{{ store.questions() }} / {{ store.maxQuestions() }} questions</span>
        }
        <button type="button" class="small" [disabled]="store.running() || store.empty() || !store.connected()"
                (click)="store.clear()">
          <app-icon name="trash" [size]="12" /> Clear
        </button>
      </div>
      @if (store.loaded()) {
        <app-chat-thread class="thread" [messages]="store.messages()" [running]="store.running()"
                         [progress]="store.progress()" />
      } @else {
        <div class="thread empty muted">Connecting…</div>
      }
      <app-composer [running]="store.running()" [connected]="store.connected()" (send)="store.ask($event)" />
    </div>
  `,
  styles: `
    .chat { display: flex; flex-direction: column; height: calc(100dvh - 52px - 56px); min-height: 360px; }
    .card-head { border-bottom: 1px solid var(--border); }
    .count { font-size: 12px; font-variant-numeric: tabular-nums; }
    .thread { flex: 1; min-height: 0; }
  `,
})
export class ChatPage {
  protected readonly store = inject(ChatStore);
}
