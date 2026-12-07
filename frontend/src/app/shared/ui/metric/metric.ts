import { ChangeDetectionStrategy, Component, input } from '@angular/core';

/** A small number tile: muted label over a value. */
@Component({
  selector: 'app-metric',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="label">{{ label() }}</div>
    <div class="value">{{ value() }}</div>
    @if (hint()) {
      <div class="hint">{{ hint() }}</div>
    }
  `,
  styles: `
    :host { display: block; background: var(--surface-muted); border-radius: var(--radius); padding: 8px 10px; }
    .label { font-size: 11px; color: var(--text-secondary); }
    .value { font-size: 18px; font-weight: 600; font-variant-numeric: tabular-nums; }
    .hint { font-size: 11px; color: var(--text-muted); }
  `,
})
export class Metric {
  readonly label = input.required<string>();
  readonly value = input.required<string | number | null | undefined>();
  readonly hint = input<string>();
}
