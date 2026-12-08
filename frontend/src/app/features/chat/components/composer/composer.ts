import { ChangeDetectionStrategy, Component, ElementRef, input, output, signal, viewChild } from '@angular/core';

import { Icon } from '../../../../shared/ui/icon/icon';

/** The textarea grows with its text up to this height, then scrolls. */
const MAX_HEIGHT_PX = 160;

/**
 * The message box: Enter sends, Shift+Enter starts a new line. One round button: send, or a loader while a question
 * runs (it then does nothing, but the next question can be typed).
 */
@Component({
  selector: 'app-composer',
  imports: [Icon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: { '[class.is-locked]': 'locked()' },
  template: `
    <div class="box">
      <textarea #area rows="1" aria-label="Question" [value]="text()" [disabled]="locked()"
                [placeholder]="locked() ? 'No harvested datasource to ask about' : 'Ask about your data'"
                (input)="onInput(area.value)" (keydown.enter)="onEnter($any($event))"></textarea>
      <button type="button" class="send" [class.running]="running()"
              [attr.aria-label]="running() ? 'Answering' : 'Send'" [attr.aria-disabled]="!canSend()"
              (click)="submit()">
        <app-icon [name]="running() ? 'loader' : 'arrow-up'" [size]="16" />
      </button>
    </div>
  `,
  styles: `
    :host { display: block; padding: 0 16px 16px; }
    .box {
      display: flex; align-items: flex-end; gap: 8px; max-width: 760px; margin: 0 auto; padding: 8px 8px 8px 14px;
      background: var(--surface); border: 1px solid var(--border-strong); border-radius: 16px;
    }
    .box:focus-within { border-color: var(--accent); }
    :host(.is-locked) .box { background: var(--surface-muted); }
    textarea:disabled { cursor: not-allowed; }
    textarea {
      flex: 1; min-height: 0; height: 24px; max-height: ${MAX_HEIGHT_PX}px; padding: 2px 0; margin-bottom: 4px;
      border: none; outline: none; resize: none; background: transparent; line-height: 1.45;
    }
    textarea:focus { outline: none; }
    .send {
      width: 32px; height: 32px; padding: 0; justify-content: center; border-radius: 50%;
      background: var(--text); color: var(--surface); border-color: var(--text);
    }
    .send:hover { background: #3c3c3a; }
    .send[aria-disabled='true']:not(.running) { opacity: 0.4; cursor: default; }
    .send.running { background: var(--surface-muted); color: var(--text-secondary); border-color: var(--border); cursor: default; }
  `,
})
export class Composer {
  readonly running = input(false);
  readonly connected = input(true);
  /** Nothing to ask about: the box is disabled. */
  readonly locked = input(false);
  readonly send = output<string>();

  protected readonly text = signal('');
  private readonly area = viewChild.required<ElementRef<HTMLTextAreaElement>>('area');

  protected canSend(): boolean {
    return !this.locked() && !this.running() && this.connected() && this.text().trim().length > 0;
  }

  protected onInput(value: string): void {
    this.text.set(value);
    this.fit();
  }

  protected onEnter(event: KeyboardEvent): void {
    if (event.shiftKey || event.isComposing) return;
    event.preventDefault();
    this.submit();
  }

  protected submit(): void {
    if (!this.canSend()) return;
    this.send.emit(this.text().trim());
    this.text.set('');
    this.area().nativeElement.value = '';
    this.fit();
  }

  private fit(): void {
    const el = this.area().nativeElement;
    el.style.height = 'auto';
    el.style.height = `${Math.min(el.scrollHeight, MAX_HEIGHT_PX)}px`;
  }
}
