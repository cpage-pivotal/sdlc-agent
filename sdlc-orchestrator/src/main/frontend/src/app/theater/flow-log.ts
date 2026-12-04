import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';

import { ActorFace } from '../cast/actor-face';
import { Cast } from '../cast/cast';
import { VoiceAlerts } from '../cast/voice-alerts';
import { Handoff, HandoffKind, RunState } from './run-state';

const KIND_LABELS: Record<HandoffKind, string> = {
  ticket: 'ticket',
  plan: 'plan',
  commit: 'commit',
  finding: 'finding',
  clear: 'all clear',
  deploy: 'dev URL',
  skipped: 'no deploy',
  waiting: 'your call',
  changes: 'changes',
  approved: 'approved',
  rejected: 'rejected',
  pr: 'pull request',
  failed: 'failed',
  note: 'note',
};

/** "Who told whom": every hand-off of the run, from → to, its kind, what was passed, and what was said. */
@Component({
  selector: 'app-flow-log',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [ActorFace],
  template: `
    <h2 class="sf-section-title">Who told whom</h2>
    @for (row of rows(); track row.seq) {
      <div class="row">
        <span class="time">{{ row.time }}</span>
        <div class="faces">
          <app-actor-face [actor]="row.from" />
          <svg width="18" height="18" viewBox="0 0 24 24" role="img" aria-label="to">
            <path d="M4 12h15M13 6l6 6-6 6" />
          </svg>
          @for (to of row.to; track to) {
            <app-actor-face class="stacked" [actor]="to" />
          }
        </div>
        <div class="what">
          <span class="sf-kind" [class]="row.kind">{{ row.label }}</span>
          @if (row.link) {
            <a [href]="row.link" target="_blank" rel="noopener">{{ row.text }}</a>
          } @else {
            <span>{{ row.text }}</span>
          }
          @if (row.line) {
            <q>{{ row.line }}</q>
          }
        </div>
      </div>
    } @empty {
      <p class="sf-muted">Nothing handed on yet.</p>
    }
  `,
  styles: `
    :host {
      display: flex;
      flex-direction: column;
    }
    h2 {
      margin-bottom: 8px;
    }
    .row {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      gap: 12px;
      padding: 10px 0;
      border-top: 1px solid var(--mat-sys-surface-container-high);
    }
    .time {
      width: 44px;
      font-size: 13px;
      color: var(--mat-sys-outline);
      font-variant-numeric: tabular-nums;
    }
    .faces {
      display: flex;
      align-items: center;
      gap: 6px;
      width: 132px;
      flex-shrink: 0;

      svg {
        fill: none;
        stroke: var(--mat-sys-outline);
        stroke-width: 2.5;
      }
      .stacked {
        margin-right: -10px;
      }
    }
    .what {
      flex: 1 1 260px;
      min-width: 0;
      overflow-wrap: anywhere;

      .sf-kind {
        margin-right: 6px;
      }
      q {
        margin-left: 6px;
        color: var(--mat-sys-on-surface-variant);
        quotes: '“' '”';
      }
    }
  `,
})
export class FlowLog {
  private readonly cast = inject(Cast);
  private readonly voice = inject(VoiceAlerts);

  readonly state = input.required<RunState>();

  protected readonly rows = computed(() => {
    const state = this.state();
    const start = state.firstAt ? Date.parse(state.firstAt) : 0;
    const spoken = this.voice.spoken();
    return state.handoffs.map((row: Handoff) => {
      const alert = row.alert;
      const line = alert
        ? (spoken.get(alert.seq) ?? this.cast.lineFor(alert.actor, alert.kind, alert.seq))?.text
        : undefined;
      return {
        ...row,
        time: clock(Date.parse(row.at) - start),
        label: KIND_LABELS[row.kind],
        line,
      };
    });
  });
}

/** mm:ss since the run started. */
export function clock(ms: number): string {
  const seconds = Math.max(0, Math.floor(ms / 1000));
  const minutes = Math.floor(seconds / 60);
  return `${String(minutes).padStart(2, '0')}:${String(seconds % 60).padStart(2, '0')}`;
}
