import { ChangeDetectionStrategy, Component, computed, input, signal } from '@angular/core';

import { ChatMessage } from '../../../../services/api';
import { Icon } from '../../../../shared/ui/icon/icon';
import { highlightSql } from '../../sql-highlight';

/**
 * An agent answer: its text, then a "› SQL" line that opens the query, colored. The tables and assumptions are kept
 * for follow-ups but not shown: the answer states the assumptions that matter.
 */
@Component({
  selector: 'app-chat-answer',
  imports: [Icon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="text">{{ message().text }}</div>
    @if (message().sql; as sql) {
      <button type="button" class="sql-toggle" [attr.aria-expanded]="open()" (click)="open.set(!open())">
        <app-icon [name]="open() ? 'chevron-down' : 'chevron-right'" [size]="14" /> SQL
      </button>
      @if (open()) {
        <pre class="sql mono">@for (t of sqlTokens(); track $index) {<span [class]="t.kind">{{ t.text }}</span>}</pre>
      }
    }
  `,
  styles: `
    :host { display: block; line-height: 1.6; }
    .text { white-space: pre-wrap; overflow-wrap: anywhere; }
    .sql-toggle {
      height: auto; padding: 0; margin-top: 6px; gap: 2px; border: none; background: none;
      font-size: 12px; color: var(--text-secondary);
    }
    .sql-toggle:hover { background: none; color: var(--text); }
    .sql {
      margin: 6px 0 0; padding: 8px 10px; background: var(--surface-muted); border: 1px solid var(--border);
      border-radius: var(--radius); white-space: pre-wrap; overflow-wrap: anywhere;
    }
    .keyword, .function { color: var(--code-keyword); }
    .string { color: var(--code-string); }
    .number { color: var(--code-number); }
    .comment { color: var(--text-muted); font-style: italic; }
  `,
})
export class ChatAnswer {
  readonly message = input.required<ChatMessage>();
  protected readonly open = signal(false);
  protected readonly sqlTokens = computed(() => highlightSql(this.message().sql ?? ''));
}
