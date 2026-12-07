import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

import { Icon } from '../icon/icon';
import { statusLook } from './status-tone';

/** A status key as a tinted pill with its icon (spinner while running). */
@Component({
  selector: 'app-status-badge',
  imports: [Icon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <span class="pill tone-{{ look().tone }}">
      <app-icon [name]="look().icon" [size]="12" />
      {{ label() ?? look().label }}
    </span>
  `,
})
export class StatusBadge {
  readonly status = input.required<string | null | undefined>();
  /** Overrides the status's own label. */
  readonly label = input<string>();
  protected readonly look = computed(() => statusLook(this.status()));
}
