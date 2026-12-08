import { ChangeDetectionStrategy, Component, DestroyRef, effect, inject, input, signal, untracked } from '@angular/core';

import { Icon } from '../../../../shared/ui/icon/icon';
import { sleep } from '../../../../shared/util/sleep';

/** Time between two words when the progress line erases or types. */
export const WORD_MS = 2;

const words = (text: string) => (text.trim() ? text.trim().split(/\s+/) : []);

/**
 * What the line shows on the way from `from` to `to`: `from` erased word by word from its end, then `to` typed word
 * by word from its beginning. Each entry is one step; the last one is `to`.
 */
export function wordSteps(from: string, to: string): string[] {
  const steps: string[] = [];
  const old = words(from);
  for (let n = old.length - 1; n >= 0; n--) steps.push(old.slice(0, n).join(' '));
  const next = words(to);
  for (let n = 1; n <= next.length; n++) steps.push(next.slice(0, n).join(' '));
  return steps;
}

/**
 * The agent's current activity, after a spinning loader. A new text erases the shown one from its end, then types
 * itself in.
 */
@Component({
  selector: 'app-progress-line',
  imports: [Icon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <app-icon class="loader" name="loader" [size]="14" />
    <span aria-hidden="true">{{ shown() }}</span>
    <span class="announce" aria-live="polite">{{ text() }}</span>
  `,
  styles: `
    :host { display: flex; align-items: center; gap: 8px; min-height: 20px; font-size: 13px; color: var(--text-secondary); }
    .loader { color: var(--accent); }
    .announce { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); white-space: nowrap; }
  `,
})
export class ProgressLine {
  readonly text = input('');
  protected readonly shown = signal('');
  private run = 0;

  constructor() {
    effect(() => {
      const target = this.text();
      untracked(() => void this.animate(target));
    });
    inject(DestroyRef).onDestroy(() => this.run++);
  }

  private async animate(target: string): Promise<void> {
    const run = ++this.run;
    for (const step of wordSteps(this.shown(), target)) {
      await sleep(WORD_MS);
      if (run !== this.run) return;
      this.shown.set(step);
    }
  }
}
