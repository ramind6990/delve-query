import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { firstValueFrom } from 'rxjs';

import { PipelineApi } from '../../services/api';

/** The Data map shows edges, which exist once the metadata harvest of the active datasource is done. */
export const metadataReadyGuard: CanActivateFn = async () => {
  const router = inject(Router);
  try {
    const overview = await firstValueFrom(inject(PipelineApi).overview());
    return overview.metadata.status === 'done' ? true : router.createUrlTree(['/harvest']);
  } catch {
    return router.createUrlTree(['/harvest']);
  }
};
