import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';

import { Icon } from '../../../../shared/ui/icon/icon';
import { statusLook } from '../../../../shared/ui/status-badge/status-tone';
import { StepKey, StepView } from '../../flow.models';

/** The four flow steps across the top. A step lights up while its work runs; clicking one shows its panel. */
@Component({
  selector: 'app-step-bar',
  imports: [Icon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './step-bar.html',
  styleUrl: './step-bar.scss',
})
export class StepBar {
  readonly steps = input.required<StepView[]>();
  readonly viewStep = input.required<StepKey>();
  readonly selectStep = output<StepKey>();

  protected look(step: StepView) {
    return statusLook(step.active ? 'running' : step.status);
  }
}
