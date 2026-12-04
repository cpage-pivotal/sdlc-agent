import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

import { PlanEntry } from '../runs/run.models';
import { ToolCallState } from './run-state';

/** What an agent is doing: its tool calls, the latest first, and its plan for the turn. */
@Component({
  selector: 'app-activity-ticker',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (current(); as call) {
      <code class="current" [attr.aria-label]="'Now: ' + call.title">{{ call.title }}</code>
    }
    @if (earlier().length) {
      <ol class="calls" aria-label="Earlier tool calls">
        @for (call of earlier(); track call.id) {
          <li [class]="call.status">
            <span class="mark" aria-hidden="true">{{ mark(call.status) }}</span>
            <span class="title">{{ call.title }}</span>
            <span class="sr-only">{{ call.status }}</span>
          </li>
        }
      </ol>
    }
    @if (plan().length) {
      <ol class="plan" aria-label="Plan">
        @for (entry of plan(); track $index) {
          <li [class]="entry.status ?? 'pending'">
            <span class="dot" aria-hidden="true"></span>
            <span>{{ entry.content }}</span>
            <span class="sr-only">{{ entry.status ?? 'pending' }}</span>
          </li>
        }
      </ol>
    }
  `,
  styles: `
    :host {
      display: flex;
      flex-direction: column;
      gap: 10px;
    }
    .current {
      font-size: 13px;
      background: var(--sf-stage);
      color: var(--sf-on-stage);
      padding: 10px 12px;
      border-radius: 12px;
      overflow-wrap: anywhere;
    }
    ol {
      list-style: none;
      margin: 0;
      padding: 0;
      display: flex;
      flex-direction: column;
      gap: 6px;
    }
    .calls li {
      display: flex;
      gap: 8px;
      font: 12.5px/18px var(--sf-font-code);
      color: var(--mat-sys-on-surface-variant);
      .title {
        overflow: hidden;
        text-overflow: ellipsis;
        white-space: nowrap;
      }
      &.failed {
        color: var(--mat-sys-error);
      }
    }
    .mark {
      width: 14px;
      flex: none;
      text-align: center;
    }
    .plan li {
      display: flex;
      gap: 10px;
      align-items: center;
      color: var(--mat-sys-outline);

      .dot {
        flex: none;
        width: 18px;
        height: 18px;
        border-radius: 50%;
        box-sizing: border-box;
        border: 2px solid var(--mat-sys-outline-variant);
        background: var(--mat-sys-surface-container-lowest);
      }
      &.completed {
        color: var(--mat-sys-on-surface-variant);
        .dot {
          border-color: var(--sf-done-strong);
          background: var(--sf-done-strong);
        }
      }
      &.in_progress {
        color: var(--mat-sys-on-surface);
        .dot {
          border-color: var(--sf-spotlight);
          background: var(--sf-finding-container);
        }
      }
    }
  `,
})
export class ActivityTicker {
  readonly toolCalls = input<ToolCallState[]>([]);
  readonly plan = input<PlanEntry[]>([]);
  /** How many earlier tool calls to list. */
  readonly history = input(4);

  protected readonly current = computed(() => {
    const last = this.toolCalls().at(-1);
    return last && (last.status === 'pending' || last.status === 'in_progress') ? last : null;
  });

  protected readonly earlier = computed(() => {
    const calls = this.toolCalls();
    const shown = this.current() ? calls.slice(0, -1) : calls;
    return shown.slice(-this.history()).reverse();
  });

  protected mark(status: string): string {
    return status === 'completed' ? '✓' : status === 'failed' ? '✕' : '·';
  }
}
