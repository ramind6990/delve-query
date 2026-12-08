import { ChangeDetectionStrategy, Component, inject } from '@angular/core';

import { ChatThread } from '../../features/chat/components/chat-thread/chat-thread';
import { Composer } from '../../features/chat/components/composer/composer';
import { ChatStore } from '../../features/chat/store/chat.store';
import { Icon } from '../../shared/ui/icon/icon';

/**
 * The assistant: the datasource to ask about, the user's one session as a thread, the agent's progress, and the
 * message box at the bottom. Locked while no datasource has a finished harvest.
 */
@Component({
  selector: 'app-chat-page',
  imports: [ChatThread, Composer, Icon],
  providers: [ChatStore],
  host: { class: 'fill-page' },
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="card chat">
      <div class="card-head">
        <h2>Chat</h2>
        @if (store.datasources()?.length) {
          <select class="datasource" aria-label="Datasource" [value]="store.datasource()"
                  [disabled]="store.running()" (change)="store.selectDatasource($any($event.target).value)">
            @for (ds of store.datasources(); track ds) {
              <option [value]="ds" [selected]="ds === store.datasource()">{{ ds }}</option>
            }
          </select>
        }
        <span class="spacer"></span>
        @if (!store.locked()) {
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
        }
      </div>
      @if (store.locked()) {
        <div class="thread locked">
          <app-icon name="database" [size]="22" />
          <h3>There is no harvest to ask about</h3>
          <p class="muted">
            @if (store.datasourcesError()) {
              The datasources could not be loaded: {{ store.datasourcesError() }}
            } @else {
              No datasource has a finished harvest yet. The chat opens once an admin has run the harvest flow to the
              end.
            }
          </p>
          <button type="button" class="small" (click)="store.loadDatasources()">Check again</button>
        </div>
      } @else if (store.loaded()) {
        <app-chat-thread class="thread" [messages]="store.messages()" [running]="store.running()"
                         [progress]="store.progress()" />
      } @else {
        <div class="thread empty muted">Connecting…</div>
      }
      <app-composer [running]="store.running()" [connected]="store.connected()" [locked]="store.locked()"
                    (send)="store.ask($event)" />
    </div>
  `,
  styles: `
    :host { flex: 1 1 0px; min-height: 0; display: flex; flex-direction: column; }
    .chat { flex: 1 1 0px; min-height: 360px; display: flex; flex-direction: column; }
    .card-head { border-bottom: 1px solid var(--border); }
    .datasource { height: 28px; font-size: 13px; max-width: 240px; }
    .count { font-size: 12px; font-variant-numeric: tabular-nums; }
    .thread { flex: 1; min-height: 0; }
    .locked {
      display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 8px;
      padding: 24px; text-align: center; color: var(--text-secondary);
    }
    .locked h3 { margin: 4px 0 0; font-size: 15px; font-weight: 600; color: var(--text); }
    .locked p { margin: 0 0 6px; max-width: 420px; font-size: 13px; line-height: 1.5; }
  `,
})
export class ChatPage {
  protected readonly store = inject(ChatStore);
}
