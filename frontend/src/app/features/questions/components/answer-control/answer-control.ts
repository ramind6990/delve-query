import { ChangeDetectionStrategy, Component, computed, input, output } from '@angular/core';

import { OTHER_CHOICE, Question } from '../../../../services/api';
import { Draft } from '../../store/drafts';

/** An agent option that is only a catch-all: "Other", "Other (explain)". */
const CATCH_ALL = /^other\s*(\(.*\))?$/i;

/** The answer box of a question, by its form: Yes/No buttons, a list of options (plus "Other"), or free text. */
@Component({
  selector: 'app-answer-control',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @let q = question();
    @let d = draft();
    @switch (q.form) {
      @case ('yes_no') {
        <div class="yes-no" role="group" aria-label="Answer">
          <button type="button" [class.on]="d?.yesNo === true" [attr.aria-pressed]="d?.yesNo === true"
                  [disabled]="readonly()" (click)="draftChange.emit({ yesNo: true })">Yes</button>
          <button type="button" [class.on]="d?.yesNo === false" [attr.aria-pressed]="d?.yesNo === false"
                  [disabled]="readonly()" (click)="draftChange.emit({ yesNo: false })">No</button>
        </div>
      }
      @case ('choice') {
        <div class="options" role="radiogroup" aria-label="Answer">
          @for (o of options(); track o.label) {
            <label class="option" [class.on]="d?.choice === o.label">
              <input type="radio" [name]="'q' + q.id" [checked]="d?.choice === o.label" [disabled]="readonly()"
                     (change)="draftChange.emit({ choice: o.label })" />
              <span>
                <span class="label">{{ o.label }}</span>
                @if (o.implies) {
                  <span class="implies">{{ o.implies }}</span>
                }
              </span>
            </label>
          }
          @if (q.allowOther) {
            <label class="option" [class.on]="d?.choice === other">
              <input type="radio" [name]="'q' + q.id" [checked]="d?.choice === other" [disabled]="readonly()"
                     (change)="draftChange.emit({ choice: other })" />
              <span class="grow">
                <span class="label">Other</span>
                @if (d?.choice === other) {
                  <textarea rows="2" placeholder="Your own answer" [value]="d?.text ?? ''" [disabled]="readonly()"
                            (input)="draftChange.emit({ text: $any($event.target).value })"></textarea>
                }
              </span>
            </label>
          }
        </div>
      }
      @case ('text') {
        <textarea rows="3" aria-label="Answer" placeholder="Your answer" [value]="d?.text ?? ''"
                  [disabled]="readonly()" (input)="draftChange.emit({ text: $any($event.target).value })"></textarea>
      }
    }
  `,
  styles: `
    .yes-no { display: flex; gap: 8px; }
    .yes-no button { min-width: 80px; justify-content: center; }
    .yes-no button.on { background: var(--text); color: var(--surface); border-color: var(--text); }
    .options { display: flex; flex-direction: column; gap: 6px; }
    .option {
      display: flex; gap: 10px; align-items: flex-start; padding: 8px 10px; cursor: pointer;
      border: 1px solid var(--border); border-radius: var(--radius);
    }
    .option:hover { background: var(--surface-muted); }
    .option.on { border-color: var(--accent); background: var(--accent-bg); }
    .option input { margin: 3px 0 0; accent-color: var(--accent); }
    .option .label { display: block; }
    .option .implies { display: block; font-size: 12px; color: var(--text-secondary); }
    .option textarea { margin-top: 6px; }
    .grow { flex: 1; }
  `,
})
export class AnswerControl {
  readonly question = input.required<Question>();
  readonly draft = input<Draft | undefined>();
  readonly readonly = input(false);
  readonly draftChange = output<Partial<Draft>>();
  protected readonly other = OTHER_CHOICE;
  /** The options as asked; with "Other" allowed, a catch-all option gives way to the built-in "Other" text box. */
  protected readonly options = computed(() => {
    const q = this.question();
    return q.allowOther ? q.options.filter((o) => !CATCH_ALL.test(o.label.trim())) : q.options;
  });
}
