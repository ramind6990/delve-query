import { ChangeDetectionStrategy, Component, input } from '@angular/core';

/** A page that comes later. */
@Component({
  selector: 'app-placeholder',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="card empty">
      <h2>{{ title() }}</h2>
      <p>{{ text() }}</p>
    </div>
  `,
})
export class Placeholder {
  readonly title = input.required<string>();
  readonly text = input.required<string>();
}
