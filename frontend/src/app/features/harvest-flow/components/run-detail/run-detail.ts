import { JsonPipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

import { RunView } from '../../../../services/api';
import { Metric } from '../../../../shared/ui/metric/metric';
import { StatusBadge } from '../../../../shared/ui/status-badge/status-badge';
import { ClockPipe, CountPipe, DurationPipe } from '../../../../shared/util/format.pipe';

/** One agent run: budget use, tokens, violations, error and raw result. */
@Component({
  selector: 'app-run-detail',
  imports: [Metric, StatusBadge, CountPipe, DurationPipe, ClockPipe, JsonPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './run-detail.html',
  styleUrl: './run-detail.scss',
})
export class RunDetail {
  readonly run = input.required<RunView | null>();
  /** Ticking clock for a running duration. */
  readonly now = input<number>();

  protected readonly violationCount = computed(() => {
    const v = this.run()?.violations;
    return Array.isArray(v) ? v.length : v ? 1 : 0;
  });
}
