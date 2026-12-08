import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

const CIRCLE = 'M3 12a9 9 0 1 0 18 0a9 9 0 1 0 -18 0';

/** Outline icons, 24×24 stroke paths. */
const ICONS = {
  check: ['M5 12l5 5L20 7'],
  x: ['M18 6L6 18', 'M6 6l12 12'],
  lock: ['M7 11h10a2 2 0 0 1 2 2v6a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-6a2 2 0 0 1 2-2z', 'M8 11V7a4 4 0 0 1 8 0v4'],
  alert: [CIRCLE, 'M12 8v4', 'M12 16h.01'],
  loader: ['M12 3a9 9 0 1 0 9 9'],
  'chevron-right': ['M9 6l6 6-6 6'],
  'chevron-down': ['M6 9l6 6 6-6'],
  table: ['M4 5h16v14H4z', 'M4 10h16', 'M10 10v9'],
  column: ['M4 5h16v14H4z', 'M10 5v14', 'M14 5v14'],
  play: ['M7 4v16l13-8z'],
  pause: ['M7 5h3v14H7z', 'M14 5h3v14h-3z'],
  refresh: ['M20 11A8 8 0 0 0 4.9 7', 'M4 3v4h4', 'M4 13a8 8 0 0 0 15.1 4', 'M20 21v-4h-4'],
  question: [CIRCLE, 'M9.5 9a2.5 2.5 0 1 1 3.5 2.3c-.6.3-1 .9-1 1.7', 'M12 17h.01'],
  external: ['M14 4h6v6', 'M20 4l-9 9', 'M18 14v5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1h5'],
  database: ['M4 6a8 3 0 1 0 16 0a8 3 0 1 0 -16 0', 'M4 6v6a8 3 0 0 0 16 0V6', 'M4 12v6a8 3 0 0 0 16 0v-6'],
  file: ['M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z', 'M14 3v5h5'],
  clock: [CIRCLE, 'M12 7v5l3 3'],
  circle: [CIRCLE],
  minus: ['M6 12h12'],
  'arrow-up': ['M12 19V5', 'M5 12l7-7 7 7'],
  trash: ['M4 7h16', 'M10 11v6', 'M14 11v6', 'M5 7l1 12a2 2 0 0 0 2 2h8a2 2 0 0 0 2-2l1-12', 'M9 7V4h6v3'],
  login: ['M15 4h3a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2h-3', 'M3 12h12', 'M11 8l4 4-4 4'],
  logout: ['M9 4H6a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h3', 'M9 12h12', 'M17 8l4 4-4 4'],
} satisfies Record<string, string[]>;

export type IconName = keyof typeof ICONS;

@Component({
  selector: 'app-icon',
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: { class: 'app-icon', 'aria-hidden': 'true' },
  template: `
    <svg viewBox="0 0 24 24" [attr.width]="size()" [attr.height]="size()" [class.spin]="name() === 'loader'"
         fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
      @for (d of paths(); track $index) {
        <path [attr.d]="d" />
      }
    </svg>
  `,
  styles: `:host { display: inline-flex; flex: none; } svg { display: block; }`,
})
export class Icon {
  readonly name = input.required<IconName>();
  readonly size = input(16);
  protected readonly paths = computed(() => ICONS[this.name()]);
}
