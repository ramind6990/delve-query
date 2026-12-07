import { ChangeDetectionStrategy, Component, inject } from '@angular/core';

import { DocumentsPanel } from '../../features/harvest-flow/components/documents-panel/documents-panel';
import { FlowControls } from '../../features/harvest-flow/components/flow-controls/flow-controls';
import { LabelingPanel } from '../../features/harvest-flow/components/labeling-panel/labeling-panel';
import { MetadataPanel } from '../../features/harvest-flow/components/metadata-panel/metadata-panel';
import { ResolutionPanel } from '../../features/harvest-flow/components/resolution-panel/resolution-panel';
import { StepBar } from '../../features/harvest-flow/components/step-bar/step-bar';
import { FlowStore } from '../../features/harvest-flow/store/flow.store';

/** The harvest flow: steps on top, the viewed step's panel below. */
@Component({
  selector: 'app-harvest-page',
  imports: [StepBar, FlowControls, MetadataPanel, LabelingPanel, ResolutionPanel, DocumentsPanel],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="card flow-bar">
      <app-step-bar [steps]="store.steps()" [viewStep]="store.viewStep()" (selectStep)="store.selectStep($event)" />
      <app-flow-controls />
    </div>

    @if (!store.loaded()) {
      <div class="card empty">{{ store.connected() ? 'Loading…' : 'Backend not reachable. Retrying…' }}</div>
    } @else {
      @switch (store.viewStep()) {
        @case ('metadata') {
          <app-metadata-panel class="card" />
        }
        @case ('labeling') {
          <app-labeling-panel />
        }
        @case ('resolution') {
          <app-resolution-panel />
        }
        @case ('documents') {
          <app-documents-panel />
        }
      }
    }
  `,
  styles: `
    :host { display: flex; flex-direction: column; gap: var(--gap); }
    .flow-bar { display: flex; align-items: center; gap: 12px; padding: 8px 12px; }
    app-metadata-panel { display: block; }
  `,
})
export class HarvestPage {
  protected readonly store = inject(FlowStore);
}
