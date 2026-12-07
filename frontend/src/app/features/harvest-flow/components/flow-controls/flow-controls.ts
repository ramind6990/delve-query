import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';

import { ConfirmDialog } from '../../../../shared/ui/confirm-dialog/confirm-dialog';
import { Icon } from '../../../../shared/ui/icon/icon';
import { FlowStore } from '../../store/flow.store';

/** Start / continue / stop the loop, and re-harvest (behind a confirmation: it wipes the agent's work). */
@Component({
  selector: 'app-flow-controls',
  imports: [Icon, ConfirmDialog],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './flow-controls.html',
  styleUrl: './flow-controls.scss',
})
export class FlowControls {
  protected readonly store = inject(FlowStore);
  protected readonly confirmReharvest = signal(false);

  protected readonly startLabel = computed(() =>
    this.store.overview()?.metadata.status === 'not_run' ? 'Start' : 'Continue',
  );
  protected readonly chainText = computed(() => {
    switch (this.store.chain()) {
      case 'running':
        return 'Flow running';
      case 'waiting-answers':
        return 'Waiting for answers';
      default:
        return this.store.busy() ? 'Finishing current item' : '';
    }
  });
  protected readonly canReharvest = computed(() => {
    const status = this.store.overview()?.metadata.status;
    return status === 'done' || status === 'failed';
  });

  protected reharvest(): void {
    this.confirmReharvest.set(false);
    this.store.reharvest();
  }
}
