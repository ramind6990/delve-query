import { ChangeDetectionStrategy, Component, inject } from '@angular/core';

import { Icon } from '../../shared/ui/icon/icon';
import { NoticeStore } from './notice.store';

/** Bottom-right stack of notices. */
@Component({
  selector: 'app-toasts',
  imports: [Icon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @for (n of store.notices(); track n.id) {
      <div class="toast {{ n.tone }}" role="status">
        <span>{{ n.text }}</span>
        <button type="button" class="small" aria-label="Dismiss" (click)="store.dismiss(n.id)">
          <app-icon name="x" [size]="12" />
        </button>
      </div>
    }
  `,
  styles: `
    :host { position: fixed; right: 16px; bottom: 16px; display: flex; flex-direction: column; gap: 8px; z-index: 10; }
    .toast {
      display: flex; align-items: center; gap: 10px; max-width: 420px; padding: 8px 8px 8px 12px; font-size: 13px;
      background: var(--surface); border: 1px solid var(--border); border-left: 3px solid var(--accent);
      border-radius: var(--radius); box-shadow: 0 4px 14px rgba(0, 0, 0, 0.08);
    }
    .toast span { flex: 1; }
    .toast.success { border-left-color: var(--success); }
    .toast.warning { border-left-color: var(--warning); }
    .toast.danger { border-left-color: var(--danger); }
    button { border: none; background: transparent; }
  `,
})
export class Toasts {
  protected readonly store = inject(NoticeStore);
}
