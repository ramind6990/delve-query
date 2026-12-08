import { Routes } from '@angular/router';

import { authGuard, guestGuard, roleGuard } from './auth';
import { metadataReadyGuard } from './features/data-map/metadata-ready.guard';

/** STAFF sees the chat only; ADMIN everything. Both land on the chat after login. */
export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'chat' },
  { path: 'login', title: 'Log in · delve-query', canActivate: [guestGuard], loadComponent: () => import('./pages/login/login.page').then((m) => m.LoginPage) },
  { path: 'chat', title: 'Chat · delve-query', canActivate: [authGuard], loadComponent: () => import('./pages/chat/chat.page').then((m) => m.ChatPage) },
  { path: 'harvest', title: 'Harvest · delve-query', canActivate: [authGuard, roleGuard('ADMIN')], loadComponent: () => import('./pages/harvest/harvest.page').then((m) => m.HarvestPage) },
  { path: 'questions', title: 'Questions · delve-query', canActivate: [authGuard, roleGuard('ADMIN')], loadComponent: () => import('./pages/questions/questions.page').then((m) => m.QuestionsPage) },
  { path: 'knowledge', title: 'Knowledge · delve-query', canActivate: [authGuard, roleGuard('ADMIN')], loadComponent: () => import('./pages/knowledge/knowledge.page').then((m) => m.KnowledgePage) },
  { path: 'data-map', title: 'Data map · delve-query', canActivate: [authGuard, roleGuard('ADMIN'), metadataReadyGuard], loadComponent: () => import('./pages/data-map/data-map.page').then((m) => m.DataMapPage) },
  { path: '**', redirectTo: 'chat' },
];
