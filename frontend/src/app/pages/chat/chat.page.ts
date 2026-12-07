import { ChangeDetectionStrategy, Component } from '@angular/core';

import { Placeholder } from '../placeholder';

@Component({
  selector: 'app-chat-page',
  imports: [Placeholder],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<app-placeholder title="Chat" text="The assistant's chat page isn't built yet." />`,
})
export class ChatPage {}
