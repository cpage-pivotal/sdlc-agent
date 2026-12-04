import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { RouterLink } from '@angular/router';

import { ActorFace } from '../cast/actor-face';
import { METER_WARN_PERCENT } from '../cast/agent-avatar';
import { Cast, ROLE_LABELS } from '../cast/cast';
import { Actor, Run } from '../runs/run.models';
import { ActivityTicker } from './activity-ticker';
import { RunState } from './run-state';

/** The agent at work now (the latest to start, of those working): its context, tool calls and plan. */
@Component({
  selector: 'app-on-stage-now',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [ActivityTicker, ActorFace, RouterLink],
  template: `
    @if (focus(); as f) {
      <div class="who">
        <app-actor-face [actor]="f.actor" [size]="48" ring="#F2B33D" />
        <div>
          <h2 class="sf-section-title">{{ f.name }} is {{ f.doing }}</h2>
          <div class="sf-muted">{{ f.role }} · round {{ f.round + 1 }}</div>
        </div>
      </div>
      @if (f.usage; as usage) {
        <div class="context">
          <span>Context</span>
          <div class="bar" role="meter" aria-label="Context used" aria-valuemin="0" aria-valuemax="100" [attr.aria-valuenow]="usage.percent">
            <div class="fill" [class.warn]="usage.percent >= warnAt" [style.width.%]="usage.percent"></div>
          </div>
          <span>{{ usage.percent }}% used@if (usage.compacted) { · compacted from {{ usage.previousPercent }}%}</span>
        </div>
      }
      <app-activity-ticker [toolCalls]="f.toolCalls" [plan]="f.plan" />
      @if (f.text) {
        <p class="says" [class.reasoning]="f.reasoning">{{ f.text }}</p>
      }
      @if (others().length) {
        <p class="sf-muted">Also on stage: {{ others().join(', ') }}</p>
      }
    } @else {
      <h2 class="sf-section-title">On stage now</h2>
      @switch (run().status) {
        @case ('AWAITING_APPROVAL') {
          <p>Everyone is done. It's your call.</p>
          <a class="go" [routerLink]="['/runs', run().id, 'approval']">Review and decide</a>
        }
        @case ('SUCCEEDED') {
          <p>Done: the pull request is open.</p>
        }
        @case ('FAILED') {
          <p>Stopped: {{ run().failure?.message }}</p>
        }
        @case ('CANCELLED') {
          <p>Cancelled. Retry to go on from the last checkpoint.</p>
        }
        @default {
          <p class="sf-muted">Nobody is on stage right now.</p>
        }
      }
    }
  `,
  styles: `
    :host {
      display: flex;
      flex-direction: column;
      gap: 10px;
    }
    .who {
      display: flex;
      align-items: center;
      gap: 12px;
      h2 {
        font-size: 22px;
      }
    }
    .context {
      display: flex;
      align-items: center;
      gap: 10px;
      font-size: 13px;
      color: var(--mat-sys-on-surface-variant);
    }
    .bar {
      flex-grow: 1;
      height: 8px;
      border-radius: 4px;
      background: var(--mat-sys-surface-container-high);
    }
    .fill {
      height: 8px;
      border-radius: 4px;
      background: var(--sf-done-strong);
      transition: width var(--sf-motion-duration-long2) var(--sf-motion-easing-emphasized-decelerate);
      &.warn {
        background: var(--sf-spotlight);
      }
    }
    .says {
      margin: 0;
      font-size: 14px;
      color: var(--mat-sys-on-surface-variant);
      max-height: 110px;
      overflow: hidden;
      mask-image: linear-gradient(to bottom, transparent, #000 30%);
      display: flex;
      flex-direction: column;
      justify-content: flex-end;
      white-space: pre-wrap;
      &.reasoning {
        font-style: italic;
      }
    }
    p {
      margin: 0;
    }
    .go {
      display: flex;
      align-items: center;
      justify-content: center;
      height: 48px;
      border-radius: 999px;
      background: var(--sf-spotlight);
      color: var(--sf-ink);
      text-decoration: none;
      font-weight: 700;
    }
  `,
})
export class OnStageNow {
  private readonly cast = inject(Cast);

  readonly run = input.required<Run>();
  readonly state = input.required<RunState>();

  protected readonly warnAt = METER_WARN_PERCENT;

  private readonly working = computed(() => {
    const state = this.state();
    return (['triage', 'pipeline', 'coder', 'security', 'standards', 'deployer'] as Actor[])
      .filter((actor) => state.actors[actor].phase === 'working')
      .sort((a, b) => (state.actors[b].since ?? '').localeCompare(state.actors[a].since ?? ''));
  });

  protected readonly focus = computed(() => {
    const actor = this.working()[0];
    if (!actor) {
      return null;
    }
    const state = this.state().actors[actor];
    return {
      actor,
      name: this.cast.name(actor),
      doing: state.note || 'working',
      role: ROLE_LABELS[actor],
      round: state.round,
      usage: state.usage,
      toolCalls: state.toolCalls,
      plan: state.plan,
      text: state.text.trim(),
      reasoning: state.reasoning,
    };
  });

  protected readonly others = computed(() => this.working().slice(1).map((actor) => this.cast.name(actor)));
}
