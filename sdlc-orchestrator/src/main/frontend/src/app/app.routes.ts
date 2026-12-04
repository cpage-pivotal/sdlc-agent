import { Routes } from '@angular/router';

// The server forwards each of these paths to the app (org.tanzu.sdlc.ui.UiRoutes): keep them in step.
export const routes: Routes = [
  { path: '', pathMatch: 'full', redirectTo: 'runs' },
  {
    path: 'runs',
    title: 'Runs · SDLC Agent',
    loadComponent: () => import('./runs/runs-page').then((m) => m.RunsPage),
  },
  {
    path: 'new',
    title: 'New run · SDLC Agent',
    loadComponent: () => import('./new-run/new-run-page').then((m) => m.NewRunPage),
  },
  {
    path: 'runs/:id',
    title: 'Run theater · SDLC Agent',
    loadComponent: () => import('./theater/run-theater').then((m) => m.RunTheater),
  },
  {
    path: 'runs/:id/approval',
    title: 'Approval · SDLC Agent',
    loadComponent: () => import('./approval/approval-page').then((m) => m.ApprovalPage),
  },
  { path: '**', redirectTo: 'runs' },
];
