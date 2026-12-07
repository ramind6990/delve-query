import { ChangeDetectionStrategy, Component } from '@angular/core';

import { Placeholder } from '../placeholder';

@Component({
  selector: 'app-questions-page',
  imports: [Placeholder],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<app-placeholder title="Questions" text="Answering the agent's escalated questions comes next." />`,
})
export class QuestionsPage {}
