import {
  ChangeDetectionStrategy,
  Component,
  OnInit,
  computed,
  inject,
  input,
  signal,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { Router, RouterLink } from '@angular/router';

import { ActorFace } from '../cast/actor-face';
import { Cast } from '../cast/cast';
import { VoiceAlerts } from '../cast/voice-alerts';
import { QuestionChat } from '../questions/question-chat';
import { RunsApi } from '../runs/runs-api';
import { ApprovalView, Comparison, DecisionKind, issueNumber } from '../runs/run.models';
import { Problem, describeCode, problemOf } from '../shared/problem';
import { RunStore } from '../theater/run-store';
import { chain, findingRows, loops } from './approval-story';
import { DiffViewer } from './diff-viewer';

/**
 * The approver's screen: how the change got to them (the chain of hand-offs), what
 * changed, the findings, the dev deployment, and their decision.
 */
@Component({
  selector: 'app-approval-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    ActorFace,
    DiffViewer,
    FormsModule,
    MatButtonModule,
    MatFormFieldModule,
    MatInputModule,
    QuestionChat,
    RouterLink,
  ],
  providers: [RunStore],
  host: { '(document:keydown.escape)': 'collapse()' },
  templateUrl: './approval-page.html',
  styleUrl: './approval-page.scss',
})
export class ApprovalPage implements OnInit {
  protected readonly store = inject(RunStore);
  private readonly api = inject(RunsApi);
  private readonly cast = inject(Cast);
  private readonly voice = inject(VoiceAlerts);
  private readonly router = inject(Router);

  readonly id = input.required<string>();

  protected readonly view = signal<ApprovalView | null>(null);
  protected readonly diff = signal<Comparison | null>(null);
  protected readonly problem = signal<Problem | null>(null);
  protected readonly diffProblem = signal<Problem | null>(null);
  protected readonly wide = signal(false);
  protected readonly comment = signal('');
  protected readonly deciding = signal<DecisionKind | null>(null);
  protected readonly decisionProblem = signal<string | null>(null);
  /** Where to sign in again, when the decision was refused for want of a sign-in. */
  protected readonly decisionSignIn = signal<string | null>(null);

  protected readonly names = (actor: string) => this.cast.name(actor as never);

  protected readonly title = computed(() => {
    const run = this.store.run();
    if (!run) {
      return '';
    }
    const number = issueNumber(run.ticket);
    return number ? `#${number} ${run.title}` : run.title;
  });

  protected readonly eyebrow = computed(() => {
    const run = this.store.run();
    const view = this.view();
    if (!run || !view) {
      return '';
    }
    const rounds = view.packet.iteration + 1;
    return `AWAITING YOUR APPROVAL · ${run.repository} · run ${run.id} · ${rounds} ${rounds === 1 ? 'round' : 'rounds'}`;
  });

  /** The host's line, from when the run came to the approver. */
  protected readonly hostLine = computed(() => {
    const alert = this.store.state().alerts.findLast((a) => a.alert === 'awaiting_approval');
    const line = alert
      ? (this.voice.spoken().get(alert.seq) ?? this.cast.lineFor('pipeline', 'awaiting_approval', alert.seq))
      : this.cast.lines('pipeline', 'awaiting_approval')[0];
    return line?.text ?? 'Ready for your decision.';
  });

  protected readonly deployLine = computed(() => {
    const alert = this.store.state().alerts.findLast((a) => a.alert === 'deploy_succeeded' || a.alert === 'deploy_skipped');
    if (!alert) {
      return null;
    }
    return (this.voice.spoken().get(alert.seq) ?? this.cast.lineFor('deployer', alert.alert, alert.seq))?.text ?? null;
  });

  protected readonly chain = computed(() => {
    const view = this.view();
    const run = this.store.run();
    return view && run ? chain(view, this.store.state(), issueNumber(run.ticket), this.names) : [];
  });

  protected readonly loops = computed(() => {
    const view = this.view();
    return view ? loops(view, this.store.state(), this.names) : null;
  });

  protected readonly findings = computed(() => {
    const view = this.view();
    return view ? findingRows(view, this.store.state()) : [];
  });

  protected readonly openBlocking = computed(() => this.findings().filter((row) => row.status === 'open-blocking').length);

  protected readonly totals = computed(() => {
    const files = this.diff()?.files ?? [];
    const add = files.reduce((sum, file) => sum + file.additions, 0);
    const del = files.reduce((sum, file) => sum + file.deletions, 0);
    return `${files.length} ${files.length === 1 ? 'file' : 'files'} · +${add} −${del}`;
  });

  protected readonly firstFile = computed(() => this.diff()?.files[0]?.filename.split('/').at(-1) ?? '');

  ngOnInit(): void {
    this.store.open(this.id(), false);
    this.api.approval(this.id()).subscribe({
      next: (view) => this.view.set(view),
      error: (error) => this.problem.set(problemOf(error)),
    });
    this.api.diff(this.id()).subscribe({
      next: (diff) => this.diff.set(diff),
      error: (error) => this.diffProblem.set(problemOf(error)),
    });
  }

  protected toggleWide(): void {
    this.wide.update((wide) => !wide);
  }

  protected collapse(): void {
    this.wide.set(false);
  }

  protected decide(kind: DecisionKind): void {
    const comment = this.comment().trim() || null;
    if (kind === 'CHANGES_REQUESTED' && !comment) {
      this.decisionProblem.set('Say what to change: the note goes to the coder.');
      return;
    }
    this.deciding.set(kind);
    this.decisionProblem.set(null);
    this.decisionSignIn.set(null);
    this.api.decide(this.id(), kind, comment).subscribe({
      next: () => this.router.navigate(['/runs', this.id()]),
      error: (error) => {
        this.deciding.set(null);
        const problem = problemOf(error);
        if (problem.status === 401) {
          // The run still waits for the decision: sign in, then decide again
          this.decisionProblem.set(describeCode('sign_in_required'));
          this.decisionSignIn.set(problem.loginUrl ?? '/oauth2/authorization/sso');
          return;
        }
        this.decisionProblem.set(problem.detail);
      },
    });
  }
}
