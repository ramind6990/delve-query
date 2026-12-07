import { ChangeDetectionStrategy, Component } from '@angular/core';

import { Placeholder } from '../placeholder';

@Component({
  selector: 'app-knowledge-page',
  imports: [Placeholder],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<app-placeholder title="Knowledge" text="Browsing tables, facts, edges, and evidence comes later." />`,
})
export class KnowledgePage {}
