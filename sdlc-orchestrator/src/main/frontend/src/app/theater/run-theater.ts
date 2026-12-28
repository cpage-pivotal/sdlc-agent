import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  OnInit,
  computed,
  inject,
  input,
  signal,
} from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { RouterLink } from '@angular/router';
import { Observable } from 'rxjs';

import { VoiceAlerts } from '../cast/voice-alerts';
import { QuestionChat } from '../questions/question-chat';
import { RunsApi } from '../runs/runs-api';
import { Run, issueNumber } from '../runs/run.models';
import { Session } from '../session/session';
import { Problem, describeCode, problemOf } from '../shared/problem';
import { FlowLog } from './flow-log';
import { OnStageNow } from './on-stage-now';
import { PipelineStageMap } from './pipeline-stage-map';
import { lastRound } from './run-state';
import { RunStore } from './run-store';

const STAGE_NAMES: Record<string, string> = {
  triage: 'Triage',
  implement: 'Coding',
  reviews: 'Reviews',
  deploy: 'Dev deploy',
  approve: 'Your decision',
  openPullRequest: 'Pull request',
  cleanup: 'Cleanup',
};

const STATUS_NAMES: Record<string, string> = {
  RUNNING: 'Running',
  AWAITING_APPROVAL: 'Awaiting your approval',
  SUCCEEDED: 'Pull request open',
  REJECTED: 'Rejected',
  FAILED: 'Failed',
  CANCELLED: 'Cancelled',
  DISCARDED: 'Discarded',
};

/** The run theater: the run as the cast plays it, live. */
@Component({
  selector: 'app-run-theater',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [FlowLog, MatButtonModule, OnStageNow, PipelineStageMap, QuestionChat, RouterLink],
  providers: [RunStore],
  templateUrl: './run-theater.html',
  styleUrl: './run-theater.scss',
})
export class RunTheater implements OnInit {
  protected readonly store = inject(RunStore);
  protected readonly voice = inject(VoiceAlerts);
  protected readonly session = inject(Session);
  private readonly api = inject(RunsApi);

  /** The run's id, from the route. */
  readonly id = input.required<string>();

  protected readonly busy = signal(false);
  protected readonly actionError = signal<Problem | null>(null);
  protected readonly grantUrl = signal<string | null>(null);
  private readonly now = signal(Date.now());

  protected readonly heading = computed(() => {
    const run = this.store.run();
    if (!run) {
      return null;
    }
    const number = issueNumber(run.ticket);
    return {
      eyebrow: `${run.repository} · ${run.ticket.repo.baseBranch} ← ${run.branch} · run ${run.id}`,
      title: number ? `#${number} ${run.title}` : run.title,
    };
  });

  protected readonly stageChip = computed(() => {
    const run = this.store.run();
    if (!run) {
      return '';
    }
    if (run.status !== 'RUNNING') {
      const round = lastRound(this.store.state());
      return round > 0 ? `${STATUS_NAMES[run.status]} · round ${round + 1}` : STATUS_NAMES[run.status];
    }
    const current = this.store.state().stage ?? (run.stage ? { name: run.stage, iteration: run.iteration } : null);
    if (!current) {
      return 'Starting';
    }
    const stage = STAGE_NAMES[current.name] ?? current.name;
    return current.iteration > 0 || current.name === 'reviews' ? `${stage} · round ${current.iteration + 1}` : stage;
  });

  protected readonly pace = computed(() => {
    const state = this.store.state();
    if (!state.firstAt) {
      return '';
    }
    const end = this.store.status() === 'RUNNING' ? this.now() : Date.parse(state.lastAt ?? state.firstAt);
    const calls = state.toolCalls;
    return `${duration(end - Date.parse(state.firstAt))} · ${calls} tool ${calls === 1 ? 'call' : 'calls'}`;
  });

  protected readonly failureAdvice = computed(() => {
    const code = this.store.run()?.failure?.code;
    return code ? describeCode(code) : '';
  });

  constructor() {
    const timer = setInterval(() => this.now.set(Date.now()), 1000);
    inject(DestroyRef).onDestroy(() => clearInterval(timer));
  }

  ngOnInit(): void {
    this.store.open(this.id(), true);
    this.api.grants().subscribe({ next: (grants) => this.grantUrl.set(grants.grantUrl), error: () => {} });
  }

  protected cancel(): void {
    this.act(this.api.cancel(this.id()));
  }

  protected retry(): void {
    this.act(this.api.retry(this.id()));
  }

  protected discard(): void {
    this.act(this.api.discard(this.id()));
  }

  private act(call: Observable<Run>): void {
    this.busy.set(true);
    this.actionError.set(null);
    call.subscribe({
      next: (run) => {
        this.busy.set(false);
        this.store.update(run);
      },
      error: (error) => {
        this.busy.set(false);
        this.actionError.set(problemOf(error));
      },
    });
  }
}

export function duration(ms: number): string {
  const seconds = Math.max(0, Math.round(ms / 1000));
  if (seconds < 60) {
    return `${seconds} s`;
  }
  const minutes = Math.round(seconds / 60);
  return minutes < 90 ? `${minutes} min` : `${Math.floor(minutes / 60)} h ${minutes % 60} min`;
}
