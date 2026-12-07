import { ChangeDetectionStrategy, Component, ElementRef, effect, input, output, viewChild } from '@angular/core';

/** A modal yes/no question on the native <dialog>. Open it by setting `open`. */
@Component({
  selector: 'app-confirm-dialog',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <dialog #dialog (cancel)="cancelled.emit()" (close)="onClose()">
      <h2>{{ title() }}</h2>
      <p class="secondary"><ng-content /></p>
      <div class="actions">
        <button type="button" (click)="cancelled.emit()">Cancel</button>
        <button type="button" [class]="danger() ? 'primary danger-fill' : 'primary'" (click)="confirmed.emit()">
          {{ confirmLabel() }}
        </button>
      </div>
    </dialog>
  `,
  styles: `
    dialog { border: 1px solid var(--border); border-radius: var(--radius-card); padding: 18px 20px; width: min(440px, 90vw); }
    dialog::backdrop { background: rgba(0, 0, 0, 0.35); }
    p { margin: 8px 0 16px; }
    .actions { display: flex; justify-content: flex-end; gap: 8px; }
    .danger-fill { background: var(--danger); border-color: var(--danger); }
  `,
})
export class ConfirmDialog {
  readonly open = input(false);
  readonly title = input.required<string>();
  readonly confirmLabel = input('Confirm');
  readonly danger = input(false);
  readonly confirmed = output<void>();
  readonly cancelled = output<void>();

  private readonly dialog = viewChild.required<ElementRef<HTMLDialogElement>>('dialog');

  constructor() {
    effect(() => {
      const el = this.dialog().nativeElement;
      if (this.open() && !el.open) el.showModal();
      if (!this.open() && el.open) el.close();
    });
  }

  protected onClose(): void {
    if (this.open()) this.cancelled.emit();
  }
}
