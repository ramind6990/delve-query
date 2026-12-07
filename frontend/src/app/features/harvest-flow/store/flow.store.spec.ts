import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';

import { FlowStore } from './flow.store';

describe('FlowStore', () => {
  it('initialises idle', () => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    const store = TestBed.inject(FlowStore);
    expect(store.chain()).toBe('idle');
    store.disconnect();
  });
});
