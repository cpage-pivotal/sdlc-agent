import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';

import { AskableActor, Question } from './question.models';

/** A run's chat with its agents (question.QuestionController). */
@Injectable({ providedIn: 'root' })
export class QuestionsApi {
  private readonly http = inject(HttpClient);

  list(runId: string): Observable<Question[]> {
    return this.http.get<Question[]>(path(runId));
  }

  ask(runId: string, agent: AskableActor, question: string): Observable<Question> {
    return this.http.post<Question>(path(runId), { agent, question });
  }

  stop(runId: string, id: string): Observable<void> {
    return this.http.delete<void>(`${path(runId)}/${encodeURIComponent(id)}`);
  }
}

function path(runId: string): string {
  return `/api/runs/${encodeURIComponent(runId)}/questions`;
}
