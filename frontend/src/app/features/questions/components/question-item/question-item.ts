import { ChangeDetectionStrategy, Component, computed, input, output } from '@angular/core';

import { Question } from '../../../../services/api';
import { Icon } from '../../../../shared/ui/icon/icon';
import { Tone } from '../../../../shared/ui/status-badge/status-tone';
import { Draft, describeAnswer, isDraftChanged, isDraftComplete, isEditable } from '../../store/drafts';
import { AnswerControl } from '../answer-control/answer-control';

/**
 * One question as a row: the question alone while folded; opened, its context, the agent's guess, the answer box
 * for its form, an optional note, and Save / "I don't know".
 */
@Component({
  selector: 'app-question-item',
  imports: [Icon, AnswerControl],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @let q = question();
    <button type="button" class="head" [attr.aria-expanded]="expanded()" (click)="toggle.emit()">
      <app-icon [name]="expanded() ? 'chevron-down' : 'chevron-right'" class="chevron" />
      <span class="main">
        <span class="pills">
          <span class="pill mono">{{ q.columnName ?? 'table' }}</span>
          <span class="pill">{{ q.topic }}</span>
          <span class="pill">{{ formLabel() }}</span>
        </span>
        <span class="text">{{ q.question }}</span>
        @if (!expanded() && q.answer) {
          <span class="stored">↳ {{ answerLine() }}</span>
        }
      </span>
      <span class="pill tone-{{ badge().tone }}">{{ badge().label }}</span>
    </button>

    @if (expanded()) {
      <div class="body">
        <p class="context">{{ q.context }}</p>
        @if (q.guess) {
          <div class="guess">
            <span class="secondary">Agent's guess{{ q.guessConfidence != null ? ' (' + percent(q.guessConfidence) + ')' : '' }}:</span>
            {{ q.guess }}
          </div>
        }
        @if (!editable()) {
          <div class="final">
            <span class="secondary">Answer:</span> {{ answerLine() || '—' }}
            <span class="muted">· {{ q.status === 'resolved' ? 'used by the agent, cannot change' : 'subject is gone' }}</span>
          </div>
        } @else {
          <app-answer-control [question]="q" [draft]="draft()" [readonly]="saving()"
                              (draftChange)="draftChange.emit($event)" />
          <input type="text" class="note" placeholder="Note for the agent (optional)" aria-label="Note"
                 [value]="draft()?.note ?? ''" [disabled]="saving()"
                 (input)="draftChange.emit({ note: $any($event.target).value })" />
          @for (e of errors(); track $index) {
            <div class="error">{{ e }}</div>
          }
          <div class="actions">
            <button type="button" [class.primary]="canSave()" [disabled]="saving()" (click)="save.emit()">
              <app-icon name="check" />{{ q.status === 'open' ? 'Save answer' : 'Update answer' }}
            </button>
            @if (q.status !== 'dismissed') {
              <button type="button" class="ghost" [disabled]="saving()" (click)="dismiss.emit()">I don't know</button>
            }
            @if (q.answeredBy && q.status !== 'open') {
              <span class="muted by">answered by {{ q.answeredBy }}</span>
            }
          </div>
        }
      </div>
    }
  `,
  styles: `
    :host { display: block; border-top: 1px solid var(--border); }
    .head {
      display: flex; align-items: flex-start; gap: 10px; width: 100%; height: auto; padding: 12px 14px;
      border: 0; border-radius: 0; background: transparent; text-align: left; white-space: normal;
    }
    .head:hover { background: var(--surface-muted); }
    .chevron { margin-top: 3px; color: var(--text-muted); }
    .main { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 4px; }
    .pills { display: flex; flex-wrap: wrap; gap: 6px; }
    .text { line-height: 1.45; }
    .stored { font-size: 13px; color: var(--success); }
    .body { padding: 0 14px 14px 40px; display: flex; flex-direction: column; gap: 10px; }
    .context { margin: 0; font-size: 13px; line-height: 1.55; color: var(--text-secondary); }
    .guess, .final { font-size: 13px; padding: 8px 10px; border-radius: var(--radius); background: var(--surface-muted); }
    .error { color: var(--danger); font-size: 13px; }
    .actions { display: flex; align-items: center; gap: 8px; }
    .ghost { border-color: transparent; color: var(--text-secondary); }
    .by { font-size: 12px; margin-left: auto; }
  `,
})
export class QuestionItem {
  readonly question = input.required<Question>();
  readonly draft = input<Draft | undefined>();
  readonly errors = input<string[]>([]);
  readonly expanded = input(false);
  readonly saving = input(false);
  readonly toggle = output<void>();
  readonly draftChange = output<Partial<Draft>>();
  readonly save = output<void>();
  readonly dismiss = output<void>();

  protected readonly editable = computed(() => isEditable(this.question().status));
  protected readonly formLabel = computed(() => ({ yes_no: 'yes / no', choice: 'choice', text: 'text' })[this.question().form]);
  protected readonly answerLine = computed(() => describeAnswer(this.question().answer));
  protected readonly canSave = computed(() => {
    const q = this.question();
    return isDraftComplete(q, this.draft()) && (q.status !== 'answered' || isDraftChanged(q, this.draft()));
  });

  protected readonly badge = computed<{ tone: Tone; label: string }>(() => {
    const q = this.question();
    switch (q.status) {
      case 'open':
        return isDraftComplete(q, this.draft()) ? { tone: 'accent', label: 'draft' } : { tone: 'warning', label: 'open' };
      case 'answered':
        return isDraftChanged(q, this.draft()) ? { tone: 'accent', label: 'edited' } : { tone: 'success', label: 'answered' };
      case 'dismissed':
        return { tone: 'neutral', label: "don't know" };
      case 'resolved':
        return { tone: 'success', label: 'resolved' };
      case 'stale':
        return { tone: 'neutral', label: 'stale' };
    }
  });

  protected percent(v: number): string {
    return `${Math.round(v * 100)}%`;
  }
}
