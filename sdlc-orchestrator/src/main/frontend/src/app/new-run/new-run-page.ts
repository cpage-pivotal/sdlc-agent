import { ChangeDetectionStrategy, Component, OnInit, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatButtonToggleModule } from '@angular/material/button-toggle';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';
import { MatRadioModule } from '@angular/material/radio';
import { Router } from '@angular/router';

import { RunsApi } from '../runs/runs-api';
import { Grants, Issue, Repository } from '../runs/run.models';
import { Problem, describeCode, problemOf } from '../shared/problem';

const LAST_REPOSITORY = 'sdlc.newRun.repository';
const REPOSITORY = /^[A-Za-z0-9-]+\/[A-Za-z0-9._-]+$/;

/** Starts a run: a repository, then an open issue of it or a description of the change. */
@Component({
  selector: 'app-new-run-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [
    FormsModule,
    MatButtonModule,
    MatButtonToggleModule,
    MatFormFieldModule,
    MatInputModule,
    MatRadioModule,
  ],
  templateUrl: './new-run-page.html',
  styleUrl: './new-run-page.scss',
})
export class NewRunPage implements OnInit {
  private readonly api = inject(RunsApi);
  private readonly router = inject(Router);

  protected readonly repositoryName = signal(stored(LAST_REPOSITORY) ?? '');
  protected readonly repository = signal<Repository | null>(null);
  protected readonly repositoryProblem = signal<Problem | null>(null);
  protected readonly looking = signal(false);
  protected readonly baseBranch = signal('');
  protected readonly source = signal<'issue' | 'text'>('issue');
  protected readonly issues = signal<Issue[] | null>(null);
  protected readonly issue = signal<number | null>(null);
  protected readonly text = signal('');
  protected readonly grants = signal<Grants | null>(null);
  protected readonly starting = signal(false);
  protected readonly problem = signal<Problem | null>(null);

  protected readonly missing = computed(() => {
    const grants = this.grants();
    return grants && !grants.ready
      ? Object.entries(grants.systems)
          .filter(([, granted]) => !granted)
          .map(([system]) => system)
      : [];
  });

  protected readonly canStart = computed(
    () =>
      !!this.repository() &&
      !this.starting() &&
      (this.source() === 'issue' ? this.issue() !== null : this.text().trim().length > 0),
  );

  protected readonly advice = computed(() => {
    const problem = this.problem();
    return problem ? describeCode(problem.code) : '';
  });

  ngOnInit(): void {
    this.api.grants().subscribe({ next: (grants) => this.grants.set(grants), error: () => {} });
    if (this.repositoryName()) {
      this.lookUp();
    }
  }

  protected lookUp(): void {
    const name = this.repositoryName().trim();
    this.repository.set(null);
    this.issues.set(null);
    this.issue.set(null);
    this.repositoryProblem.set(null);
    if (!REPOSITORY.test(name)) {
      this.repositoryProblem.set({ status: 400, code: 'invalid_request', detail: 'Name the repository as owner/name.' });
      return;
    }
    this.looking.set(true);
    this.api.repository(name).subscribe({
      next: (repository) => {
        this.looking.set(false);
        this.repository.set(repository);
        this.baseBranch.set(repository.defaultBranch);
        remember(LAST_REPOSITORY, repository.fullName);
        this.api.issues(repository.fullName).subscribe({
          next: (issues) => {
            this.issues.set(issues);
            if (issues.length === 0) {
              this.source.set('text');
            }
          },
          error: () => this.issues.set([]),
        });
      },
      error: (error) => {
        this.looking.set(false);
        this.repositoryProblem.set(problemOf(error));
      },
    });
  }

  protected start(): void {
    const repository = this.repository();
    if (!repository || !this.canStart()) {
      return;
    }
    const base = this.baseBranch().trim();
    this.starting.set(true);
    this.problem.set(null);
    this.api
      .start({
        repository: repository.fullName,
        baseBranch: base && base !== repository.defaultBranch ? base : null,
        ...(this.source() === 'issue' ? { issue: this.issue() } : { text: this.text().trim() }),
      })
      .subscribe({
        next: (run) => this.router.navigate(['/runs', run.id]),
        error: (error) => {
          this.starting.set(false);
          this.problem.set(problemOf(error));
        },
      });
  }
}

function stored(key: string): string | null {
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
}

function remember(key: string, value: string): void {
  try {
    localStorage.setItem(key, value);
  } catch {
    // private mode
  }
}
