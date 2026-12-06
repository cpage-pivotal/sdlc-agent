import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import {
  ApprovalView,
  Comparison,
  DecisionKind,
  Grants,
  Issue,
  NewRun,
  Repository,
  Run,
} from './run.models';

/** The orchestrator's REST API (run.RunController, github.GitHubController, identity). */
@Injectable({ providedIn: 'root' })
export class RunsApi {
  private readonly http = inject(HttpClient);

  list(): Observable<Run[]> {
    return this.http.get<Run[]>('/api/runs');
  }

  get(id: string): Observable<Run> {
    return this.http.get<Run>(`/api/runs/${encodeURIComponent(id)}`);
  }

  start(request: NewRun): Observable<Run> {
    return this.http.post<Run>('/api/runs', request);
  }

  approval(id: string): Observable<ApprovalView> {
    return this.http.get<ApprovalView>(`/api/runs/${encodeURIComponent(id)}/approval`);
  }

  diff(id: string): Observable<Comparison> {
    return this.http.get<Comparison>(`/api/runs/${encodeURIComponent(id)}/diff`);
  }

  decide(id: string, kind: DecisionKind, comment: string | null): Observable<Run> {
    return this.http.post<Run>(`/api/runs/${encodeURIComponent(id)}/decision`, { kind, comment });
  }

  cancel(id: string): Observable<Run> {
    return this.http.post<Run>(`/api/runs/${encodeURIComponent(id)}/cancel`, {});
  }

  retry(id: string): Observable<Run> {
    return this.http.post<Run>(`/api/runs/${encodeURIComponent(id)}/retry`, {});
  }

  discard(id: string): Observable<Run> {
    return this.http.delete<Run>(`/api/runs/${encodeURIComponent(id)}`);
  }

  repository(fullName: string): Observable<Repository> {
    return this.http.get<Repository>(`/api/github/repos/${repoPath(fullName)}`);
  }

  issues(fullName: string): Observable<Issue[]> {
    return this.http.get<Issue[]>(`/api/github/repos/${repoPath(fullName)}/issues`);
  }

  grants(): Observable<Grants> {
    return this.http.get<Grants>('/api/grants');
  }
}

function repoPath(fullName: string): string {
  const [owner, name] = fullName.split('/', 2);
  return `${encodeURIComponent(owner)}/${encodeURIComponent(name ?? '')}`;
}
