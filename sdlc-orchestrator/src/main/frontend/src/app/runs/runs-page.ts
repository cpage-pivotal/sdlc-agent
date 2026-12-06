import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { RouterLink } from '@angular/router';

import { Problem, problemOf } from '../shared/problem';
import { Run, RunStatus, issueNumber } from './run.models';
import { RunsApi } from './runs-api';

const STATUS: Record<RunStatus, { label: string; tone: string }> = {
  RUNNING: { label: 'Running', tone: 'running' },
  AWAITING_APPROVAL: { label: 'Your call', tone: 'waiting' },
  SUCCEEDED: { label: 'PR open', tone: 'done' },
  REJECTED: { label: 'Rejected', tone: 'muted' },
  FAILED: { label: 'Failed', tone: 'failed' },
  CANCELLED: { label: 'Cancelled', tone: 'muted' },
  DISCARDED: { label: 'Discarded', tone: 'muted' },
};

/** The signed-in user's runs, the most recent first. */
@Component({
  selector: 'app-runs-page',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [MatButtonModule, RouterLink],
  template: `
    <div class="top">
      <h1 class="sf-title">Your runs</h1>
      <a mat-flat-button routerLink="/new">New run</a>
    </div>
    @if (problem(); as error) {
      <div class="sf-banner error" role="alert">{{ error.detail }}</div>
    } @else if (runs(); as list) {
      <ul class="runs">
        @for (run of list; track run.id) {
          <li>
            <a class="sf-card run" [routerLink]="link(run)">
              <div class="what">
                <div class="sf-eyebrow">{{ run.repository }} · run {{ run.id }}</div>
                <div class="title">{{ title(run) }}</div>
              </div>
              <div class="where">
                <span class="status" [class]="status[run.status].tone">{{ status[run.status].label }}</span>
                <span class="sf-muted">{{ when(run.updatedAt) }}</span>
              </div>
            </a>
          </li>
        } @empty {
          <li class="sf-card empty">
            <p>No runs yet. Start one from a GitHub issue or a description of the change.</p>
            <a mat-flat-button routerLink="/new">New run</a>
          </li>
        }
      </ul>
    } @else {
      <p class="sf-muted">Loading your runs…</p>
    }
  `,
  styles: `
    :host {
      display: flex;
      flex-direction: column;
      gap: 20px;
    }
    .top {
      display: flex;
      align-items: flex-end;
      justify-content: space-between;
      gap: 16px;
    }
    .runs {
      list-style: none;
      margin: 0;
      padding: 0;
      display: flex;
      flex-direction: column;
      gap: 12px;
    }
    .run {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      gap: 16px;
      color: inherit;
      text-decoration: none;
      transition: box-shadow var(--sf-motion-duration-short4) var(--sf-motion-easing-standard);

      &:hover,
      &:focus-visible {
        box-shadow: 0 0 0 2px var(--mat-sys-primary);
      }
    }
    .what {
      flex: 1 1 400px;
      min-width: 0;
    }
    .title {
      font: 700 20px/26px var(--sf-font-display);
    }
    .where {
      display: flex;
      align-items: center;
      gap: 12px;
    }
    .status {
      padding: 4px 12px;
      border-radius: 999px;
      font-size: 13px;
      font-weight: 600;
      background: var(--mat-sys-surface-container-high);
      color: var(--mat-sys-on-surface-variant);

      &.running {
        background: var(--sf-ink);
        color: #fff;
      }
      &.waiting {
        background: var(--sf-spotlight);
        color: var(--sf-ink);
      }
      &.done {
        background: var(--sf-done-container);
        color: var(--sf-on-done-container);
      }
      &.failed {
        background: var(--mat-sys-error-container);
        color: var(--mat-sys-on-error-container);
      }
    }
    .empty {
      display: flex;
      flex-direction: column;
      align-items: flex-start;
      gap: 12px;
      p {
        margin: 0;
      }
    }
  `,
})
export class RunsPage implements OnInit {
  private readonly api = inject(RunsApi);

  protected readonly runs = signal<Run[] | null>(null);
  protected readonly problem = signal<Problem | null>(null);
  protected readonly status = STATUS;

  ngOnInit(): void {
    this.api.list().subscribe({
      next: (runs) => this.runs.set(runs),
      error: (error) => this.problem.set(problemOf(error)),
    });
  }

  protected link(run: Run): string[] {
    return run.status === 'AWAITING_APPROVAL' ? ['/runs', run.id, 'approval'] : ['/runs', run.id];
  }

  protected title(run: Run): string {
    const number = issueNumber(run.ticket);
    return number ? `#${number} ${run.title}` : run.title;
  }

  protected when(at: string): string {
    const minutes = Math.round((Date.now() - Date.parse(at)) / 60_000);
    if (minutes < 1) {
      return 'just now';
    }
    if (minutes < 60) {
      return `${minutes} min ago`;
    }
    const hours = Math.round(minutes / 60);
    if (hours < 48) {
      return `${hours} h ago`;
    }
    return new Date(at).toLocaleDateString();
  }
}
