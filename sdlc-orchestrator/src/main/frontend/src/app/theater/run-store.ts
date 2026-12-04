import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';

import { VoiceAlerts } from '../cast/voice-alerts';
import { RunsApi } from '../runs/runs-api';
import { FINAL_STATUSES, Run, RunEvent } from '../runs/run.models';
import { Session } from '../session/session';
import { Problem, problemOf } from '../shared/problem';
import { RunState, initialState, reduce } from './run-state';

/** An alert this recent when it arrives is announced; older ones are the log's history. */
const LIVE_WITHIN_MS = 15_000;
const RECONNECT_MS = 3_000;

/**
 * One run as a page follows it: its record, and its event log reduced to the theater's
 * state ({@link reduce}), fed by the run's event stream (`GET /api/runs/{id}/events`,
 * SSE). Provided per page.
 *
 * The stream replays the log, then goes on live. It ends with the run's final status, so
 * the store closes it then: an `EventSource` left open would reconnect.
 */
@Injectable()
export class RunStore {
  private readonly api = inject(RunsApi);
  private readonly voice = inject(VoiceAlerts);
  private readonly session = inject(Session);

  readonly run = signal<Run | null>(null);
  readonly state = signal<RunState>(initialState());
  readonly error = signal<Problem | null>(null);
  readonly streaming = signal(false);

  readonly status = computed(() => this.state().status?.status ?? this.run()?.status ?? null);

  private source: EventSource | null = null;
  private retry: ReturnType<typeof setTimeout> | null = null;
  private id: string | null = null;
  private announce = false;

  constructor() {
    inject(DestroyRef).onDestroy(() => this.close());
  }

  /**
   * Follows a run.
   * @param announce whether the run's new alerts are voiced on this page
   */
  open(id: string, announce: boolean): void {
    this.close();
    this.id = id;
    this.announce = announce;
    this.run.set(null);
    this.state.set(initialState());
    this.error.set(null);
    this.reload();
    this.connect();
  }

  /** Reads the run's record again (after an action). */
  reload(): void {
    if (!this.id) {
      return;
    }
    this.api.get(this.id).subscribe({
      next: (run) => this.run.set(run),
      error: (error) => this.fail(problemOf(error)),
    });
  }

  /** Takes the record an action answered with, and follows the run again if its stream had ended. */
  update(run: Run): void {
    this.run.set(run);
    if (!this.source && !FINAL_STATUSES.includes(run.status)) {
      this.connect();
    }
  }

  close(): void {
    this.source?.close();
    this.source = null;
    this.streaming.set(false);
    if (this.retry) {
      clearTimeout(this.retry);
      this.retry = null;
    }
    if (this.announce) {
      this.voice.reset();
    }
  }

  private connect(): void {
    if (!this.id || this.source) {
      return;
    }
    const after = this.state().lastSeq;
    const source = new EventSource(
      `/api/runs/${encodeURIComponent(this.id)}/events${after > 0 ? `?after=${after}` : ''}`,
    );
    this.source = source;
    source.onopen = () => this.streaming.set(true);
    source.onmessage = (message) => this.receive(JSON.parse(message.data) as RunEvent);
    source.onerror = () => {
      if (source.readyState !== EventSource.CLOSED) {
        return; // the browser reconnects, with Last-Event-ID
      }
      // refused (signed out, or no such run): find out which, then try again
      this.source = null;
      this.streaming.set(false);
      this.reload();
      this.retry = setTimeout(() => {
        this.retry = null;
        if (!this.error() && !FINAL_STATUSES.includes(this.status() ?? 'RUNNING')) {
          this.connect();
        }
      }, RECONNECT_MS);
    };
  }

  private receive(event: RunEvent): void {
    this.state.update((state) => reduce(state, event));
    if (event.type === 'status') {
      const data = event.data;
      this.run.update(
        (run) =>
          run && {
            ...run,
            status: data.status,
            stage: data.stage ?? run.stage,
            iteration: data.iteration,
            failure: data.failure ?? null,
            pullRequest: data.pullRequest ?? run.pullRequest,
            deployUrl: data.deployUrl ?? null,
          },
      );
      if (FINAL_STATUSES.includes(data.status)) {
        this.source?.close();
        this.source = null;
        this.streaming.set(false);
      }
    }
    if (event.type === 'alert' && this.announce && Date.now() - Date.parse(event.at) < LIVE_WITHIN_MS) {
      this.voice.announce(event.seq, event.data.actor, event.data.alert);
    }
  }

  private fail(problem: Problem): void {
    if (problem.status === 401) {
      this.session.signIn(problem.loginUrl);
      return;
    }
    this.error.set(problem);
    this.close();
  }
}
