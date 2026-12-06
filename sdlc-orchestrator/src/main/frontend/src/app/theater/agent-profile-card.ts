import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

import { AgentProfile } from '../runs/run.models';
import { Phase } from './run-state';

/** What each runtime is called, by its id. */
const RUNTIMES: Record<string, string> = {
  goose: 'goose',
  opencode: 'OpenCode',
  codex: 'Codex',
  'chat-client': 'Spring AI ChatClient',
};

/** How an agent's requests for permission are answered, by the profile's value. */
const PERMISSIONS: Record<NonNullable<AgentProfile['permissions']>, string> = {
  APPROVE: 'all granted: works unattended',
  READ_ONLY: 'read-only shell commands granted, the rest denied',
  DENY: 'all denied: read-only',
};

/** Triage without a model: the ticket is the brief, as written. */
const DIRECT = 'direct';

/**
 * What an agent runs with, as its run recorded it: its runtime, model, mode and
 * permissions, skills, and MCP servers. Shown over the stage when the agent is hovered
 * or focused.
 */
@Component({
  selector: 'app-agent-profile-card',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <header>
      <span class="name">{{ name() }}</span>
      <span class="role">{{ part() }}</span>
    </header>
    @if (profile(); as p) {
      @if (p.runtime === direct) {
        <p class="note">No model: the ticket is the coder's brief, as written.</p>
      } @else {
        <dl>
          <dt>Runtime</dt>
          <dd>{{ runtime() }}</dd>
          <dt>Model</dt>
          <dd [class.code]="!!p.model">{{ p.model || "the runtime's default" }}</dd>
          @if (p.mode) {
            <dt>Mode</dt>
            <dd class="code">{{ p.mode }}</dd>
          }
          @if (p.permissions) {
            <dt>Permissions</dt>
            <dd>{{ permissions[p.permissions] }}</dd>
          }
          <dt>Skills</dt>
          <dd>
            @for (skill of p.skills; track skill) {
              <span class="tag">{{ skill }}</span>
            } @empty {
              <span class="none">none</span>
            }
            @if (skillsFrom(); as from) {
              <span class="from">from {{ from }}</span>
            }
          </dd>
          <dt>MCP servers</dt>
          <dd>
            @for (server of p.mcpServers; track server) {
              <span class="tag">{{ server }}</span>
            } @empty {
              <span class="none">none</span>
            }
          </dd>
        </dl>
      }
    } @else {
      <p class="note">
        {{ phase() === 'idle' ? 'Says what it runs with once the run reaches it.' : 'Not recorded for this run.' }}
      </p>
    }
  `,
  styles: `
    :host {
      display: block;
      width: 300px;
      padding: 14px 16px;
      border-radius: 16px;
      /* Lighter than the stage and its pills, edged like its paths, and lifted off them */
      background: var(--sf-stage-floor);
      border: 1.5px solid var(--sf-stage-edge);
      box-shadow:
        0 12px 32px rgb(0 0 0 / 0.55),
        0 0 0 6px color-mix(in srgb, var(--sf-stage) 60%, transparent);
      color: var(--sf-on-stage);
      font-size: 13px;
      line-height: 18px;
      animation: sf-pop var(--sf-motion-duration-short4) var(--sf-motion-easing-emphasized-decelerate);
    }
    header {
      display: flex;
      align-items: baseline;
      gap: 8px;
      margin: 0 -16px 10px;
      padding: 0 16px 10px;
      border-bottom: 1px solid var(--sf-stage-line);
    }
    .name {
      color: #fff;
      font: 700 16px/22px var(--sf-font-display);
    }
    .role {
      color: var(--sf-on-stage-faint);
    }
    dl {
      display: grid;
      grid-template-columns: auto 1fr;
      gap: 6px 12px;
      margin: 0;
    }
    dt {
      color: var(--sf-on-stage-faint);
      white-space: nowrap;
    }
    dd {
      display: flex;
      flex-wrap: wrap;
      gap: 4px;
      margin: 0;
      min-width: 0;
      overflow-wrap: anywhere;
    }
    .code,
    .tag {
      font-family: var(--sf-font-code);
      font-size: 12px;
    }
    .tag {
      padding: 0 8px;
      border-radius: 10px;
      background: var(--sf-stage);
      box-shadow: inset 0 0 0 1px var(--sf-stage-line);
    }
    .none,
    .from {
      color: var(--sf-on-stage-faint);
    }
    .from {
      flex-basis: 100%;
      font-size: 12px;
    }
    .note {
      margin: 0;
      color: var(--sf-on-stage-muted);
    }
    @keyframes sf-pop {
      from {
        opacity: 0;
        scale: 0.96;
      }
    }
    @media (prefers-reduced-motion: reduce) {
      :host {
        animation: none;
      }
    }
  `,
})
export class AgentProfileCard {
  readonly name = input.required<string>();
  /** Its part in the pipeline, as under its name on the stage. */
  readonly part = input.required<string>();
  readonly profile = input<AgentProfile | null>(null);
  readonly phase = input<Phase>('idle');

  protected readonly direct = DIRECT;
  protected readonly permissions = PERMISSIONS;

  protected readonly runtime = computed(() => {
    const id = this.profile()?.runtime ?? '';
    return RUNTIMES[id] ?? id;
  });

  /** The skills' repository, without its host when that is GitHub. */
  protected readonly skillsFrom = computed(() => {
    const from = this.profile()?.skillsFrom;
    return from ? from.replace(/^https:\/\/github\.com\//, '') : null;
  });
}
