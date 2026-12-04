import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

export type AvatarState = 'idle' | 'thinking' | 'acting' | 'speaking' | 'done' | 'blocked';

/** How full an agent's context window is, from its latest `usage` event. */
export interface ContextMeter {
  /** 0–100 */
  percent: number;
  /** The last update was a drop: the agent compacted its context. */
  compacted: boolean;
  /** Before the drop. */
  previousPercent?: number;
}

/** From this share of the context window on, the meter turns marigold. */
export const METER_WARN_PERCENT = 70;

/**
 * An actor's face on the stage, in one of its states, with its context meter: an arc
 * around the avatar (undefined: no meter, as for triage, which sends no usage; null: an
 * empty track until the agent's first usage).
 */
@Component({
  selector: 'app-agent-avatar',
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: {
    '[class]': '"state-" + state()',
    '[style.--size.px]': 'size()',
    role: 'img',
    '[attr.aria-label]': 'label()',
  },
  template: `
    <svg class="rings" [attr.viewBox]="viewBox()" aria-hidden="true">
      @if (state() === 'thinking' || state() === 'acting' || state() === 'speaking') {
        <circle class="pulse" [attr.r]="radius() + 18" cx="0" cy="0" />
      }
      @if (meter() !== undefined) {
        <circle class="track" [attr.r]="meterRadius()" cx="0" cy="0" />
        @if (meter(); as m) {
          <circle
            class="meter"
            [class.warn]="m.percent >= warnAt"
            [attr.r]="meterRadius()"
            cx="0"
            cy="0"
            pathLength="100"
            [attr.stroke-dasharray]="m.percent + ' 100'"
            transform="rotate(-90)"
          />
        }
      }
      <circle class="ring" [class.dashed]="!src()" [attr.r]="radius()" cx="0" cy="0" />
    </svg>
    <div class="face">
      @if (src(); as image) {
        <img [src]="image" alt="" draggable="false" />
      } @else {
        <span class="initials">{{ initials() }}</span>
      }
    </div>
    @if (meter(); as m) {
      <span
        class="badge"
        [class.warn]="m.percent >= warnAt"
        [attr.title]="m.compacted ? 'Compacted from ' + m.previousPercent + '%' : 'Context used'"
      >
        @if (m.compacted) {
          <span aria-hidden="true">↓</span>
        }
        {{ m.percent }}%
      </span>
    }
  `,
  styleUrl: './agent-avatar.scss',
})
export class AgentAvatar {
  readonly src = input<string | null>(null);
  readonly name = input.required<string>();
  readonly initials = input('YOU');
  readonly state = input<AvatarState>('idle');
  /** The avatar's diameter, in pixels. */
  readonly size = input(88);
  readonly meter = input<ContextMeter | null | undefined>(undefined);

  protected readonly warnAt = METER_WARN_PERCENT;
  protected readonly radius = computed(() => this.size() / 2);
  protected readonly meterRadius = computed(() => this.size() / 2 + 9);
  protected readonly viewBox = computed(() => {
    const half = this.size() / 2 + 22;
    return `${-half} ${-half} ${half * 2} ${half * 2}`;
  });
  protected readonly label = computed(() => {
    const meter = this.meter();
    const context = meter ? `, context ${meter.percent}% used${meter.compacted ? ' (compacted)' : ''}` : '';
    return `${this.name()}, ${STATE_WORDS[this.state()]}${context}`;
  });
}

const STATE_WORDS: Record<AvatarState, string> = {
  idle: 'waiting',
  thinking: 'thinking',
  acting: 'working',
  speaking: 'speaking',
  done: 'done',
  blocked: 'stopped',
};
