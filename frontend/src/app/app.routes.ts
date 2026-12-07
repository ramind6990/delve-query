import { Routes } from '@angular/router';

export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'harvest' },
  { path: 'harvest', title: 'Harvest · delve-query', loadComponent: () => import('./pages/harvest/harvest.page').then((m) => m.HarvestPage) },
  { path: 'questions', title: 'Questions · delve-query', loadComponent: () => import('./pages/questions/questions.page').then((m) => m.QuestionsPage) },
  { path: 'knowledge', title: 'Knowledge · delve-query', loadComponent: () => import('./pages/knowledge/knowledge.page').then((m) => m.KnowledgePage) },
  { path: 'chat', title: 'Chat · delve-query', loadComponent: () => import('./pages/chat/chat.page').then((m) => m.ChatPage) },
  { path: '**', redirectTo: 'harvest' },
];
