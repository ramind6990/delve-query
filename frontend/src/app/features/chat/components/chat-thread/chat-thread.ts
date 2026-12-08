import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  afterNextRender,
  inject,
  input,
  viewChild,
} from '@angular/core';

import { ChatMessage } from '../../../../services/api';
import { ChatAnswer } from '../chat-answer/chat-answer';
import { ProgressLine } from '../progress-line/progress-line';

/** Scrolled this close to the end, the thread keeps following new content. */
const FOLLOW_PX = 80;

/** The session's questions and answers, then the progress line. Follows new content while scrolled to the end. */
@Component({
  selector: 'app-chat-thread',
  imports: [ChatAnswer, ProgressLine],
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: { '(scroll)': 'onScroll()' },
  template: `
    <div class="column" #column>
      @for (m of messages(); track m.id) {
        @if (m.role === 'user') {
          <div class="question"><span>{{ m.text }}</span></div>
        } @else {
          <app-chat-answer class="answer" [message]="m" />
        }
      } @empty {
        @if (!running()) {
          <div class="empty">
            <h2>Ask about your data</h2>
            <p class="secondary">Questions are answered from the harvested tables. Follow-ups keep the context until the session is cleared.</p>
          </div>
        }
      }
      @if (running()) {
        <app-progress-line class="progress" [text]="progress()" />
      }
    </div>
  `,
  styles: `
    :host { display: block; overflow-y: auto; }
    .column { max-width: 760px; margin: 0 auto; padding: 16px 16px 8px; }
    .question { display: flex; justify-content: flex-end; margin: 12px 0; }
    .question span {
      max-width: 80%; padding: 8px 12px; border-radius: var(--radius-card); background: var(--neutral-bg);
      white-space: pre-wrap; overflow-wrap: anywhere;
    }
    .answer { margin: 12px 0 20px; }
    .progress { margin: 8px 0 16px; }
    .empty { text-align: center; padding: 72px 16px; }
    .empty p { margin: 6px 0 0; font-size: 13px; }
  `,
})
export class ChatThread {
  readonly messages = input.required<ChatMessage[]>();
  readonly running = input(false);
  readonly progress = input('');

  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;
  private readonly column = viewChild.required<ElementRef<HTMLElement>>('column');
  private follow = true;

  constructor() {
    const destroyRef = inject(DestroyRef);
    afterNextRender(() => {
      const observer = new ResizeObserver(() => {
        if (this.follow) this.host.scrollTop = this.host.scrollHeight;
      });
      observer.observe(this.column().nativeElement);
      destroyRef.onDestroy(() => observer.disconnect());
    });
  }

  protected onScroll(): void {
    const h = this.host;
    this.follow = h.scrollHeight - h.scrollTop - h.clientHeight < FOLLOW_PX;
  }
}
