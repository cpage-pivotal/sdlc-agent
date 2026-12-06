import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  afterNextRender,
  computed,
  inject,
  input,
  signal,
} from '@angular/core';

import { AgentAvatar } from '../cast/agent-avatar';
import { AgentProfileCard } from './agent-profile-card';
import { Cast, ROLE_LABELS } from '../cast/cast';
import { Speech } from '../cast/voice-alerts';
import { Run, issueNumber } from '../runs/run.models';
import { EdgeId, RunState } from './run-state';
import {
  STAGE_NODES,
  StageNode,
  avatarState,
  currentToolCall,
  edgeState,
  meterOf,
  nodeActor,
  nodeOf,
} from './stage';

const WIDTH = 1240;
const HEIGHT = 500;
const MAX_SCALE = 1.2;

interface Point {
  x: number;
  y: number;
}

/** Where each node stands: the pipeline's graph, left to right, the reviews side by side. */
const NODE_AT: Record<StageNode, Point> = {
  triage: { x: 210, y: 230 },
  coder: { x: 450, y: 230 },
  security: { x: 720, y: 110 },
  standards: { x: 720, y: 340 },
  deployer: { x: 960, y: 230 },
  approver: { x: 1150, y: 230 },
};

/** Names above the node (security, at the top) or below it. */
const LABEL_ABOVE: Partial<Record<StageNode, boolean>> = { security: true };

interface EdgeShape {
  path: string;
  pill: Point;
  /** Drawn only once something passed along it. */
  loop?: boolean;
}

const EDGES: Record<EdgeId, EdgeShape> = {
  'triage-coder': { path: 'M258 230H402', pill: { x: 330, y: 230 } },
  'coder-security': { path: 'M496 212C590 212 600 110 672 110', pill: { x: 584, y: 162 } },
  'coder-standards': { path: 'M496 248C590 248 600 340 672 340', pill: { x: 584, y: 299 } },
  'security-coder': { path: 'M680 86C620 30 470 30 452 184', pill: { x: 568, y: 26 }, loop: true },
  'standards-coder': { path: 'M680 364C620 440 470 440 452 276', pill: { x: 568, y: 428 }, loop: true },
  'security-deployer': { path: 'M768 110C850 110 870 230 912 230', pill: { x: 846, y: 156 } },
  'standards-deployer': { path: 'M768 340C850 340 870 230 912 230', pill: { x: 846, y: 304 } },
  'deployer-approver': { path: 'M1008 230H1104', pill: { x: 1056, y: 230 } },
  'approver-coder': { path: 'M1150 338C1150 520 450 520 450 338', pill: { x: 800, y: 474 }, loop: true },
};

/** Where an actor's tool call shows, and its speech bubble. */
const CHIP_AT: Record<StageNode, Point & { align: 'center' | 'left' }> = {
  triage: { x: 210, y: 150, align: 'center' },
  coder: { x: 450, y: 148, align: 'center' },
  security: { x: 800, y: 41, align: 'left' },
  standards: { x: 800, y: 392, align: 'left' },
  deployer: { x: 960, y: 150, align: 'center' },
  approver: { x: 1150, y: 150, align: 'center' },
};

/** `start`: the bubble's left edge is at x, with its caret over the node (`caret` px in). */
const BUBBLE_AT: Record<StageNode, Point & { side: 'below' | 'right' | 'start'; caret?: number }> = {
  triage: { x: 120, y: 340, side: 'start', caret: 90 },
  coder: { x: 420, y: 340, side: 'below' },
  security: { x: 790, y: 100, side: 'right' },
  standards: { x: 790, y: 352, side: 'right' },
  deployer: { x: 960, y: 340, side: 'below' },
  approver: { x: 1150, y: 340, side: 'below' },
};

/**
 * Where each agent's profile card shows when it is hovered or focused: beside the avatar
 * (`right`: its left edge at x; `left`: its right edge at x), centred on y, or with its
 * top or bottom there, so that it stays on the stage. The approver is a person: no card.
 */
const CARD_AT: Partial<Record<StageNode, Point & { side: 'left' | 'right'; anchor: 'center' | 'top' | 'bottom' }>> = {
  triage: { x: 276, y: 230, side: 'right', anchor: 'center' },
  coder: { x: 516, y: 230, side: 'right', anchor: 'center' },
  security: { x: 786, y: 40, side: 'right', anchor: 'top' },
  standards: { x: 786, y: 470, side: 'right', anchor: 'bottom' },
  deployer: { x: 894, y: 230, side: 'left', anchor: 'center' },
};

/** How long a card stays once the pointer leaves, so that it can move onto the card. */
const CARD_GRACE_MS = 150;

/**
 * The run on the stage: the cast as the pipeline's graph, each edge labeled with the last
 * hand-off along it, the round-1 loop-backs included; each ACP agent with its context
 * meter, its current tool call, and a speech bubble while it speaks. Hovering or focusing
 * an agent shows what it runs with ({@link AgentProfileCard}); Escape closes it.
 *
 * The edges are SVG; avatars, labels, pills and bubbles are HTML placed over it, so that
 * their text sets their size. The whole stage is laid out at 1240×560 and scaled to fit.
 */
@Component({
  selector: 'app-pipeline-stage-map',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [AgentAvatar, AgentProfileCard],
  host: { '(document:keydown.escape)': 'hide()' },
  templateUrl: './pipeline-stage-map.html',
  styleUrl: './pipeline-stage-map.scss',
})
export class PipelineStageMap {
  private readonly cast = inject(Cast);

  readonly run = input.required<Run>();
  readonly state = input.required<RunState>();
  readonly speaking = input<Speech | null>(null);
  readonly approverAvatar = input<string | null>(null);
  readonly approverInitials = input('YOU');

  protected readonly width = WIDTH;
  protected readonly height = HEIGHT;
  protected readonly scale = signal(1);
  /** The agent whose profile card is open. */
  protected readonly open = signal<StageNode | null>(null);
  private closing: ReturnType<typeof setTimeout> | undefined;

  protected readonly ticketLabel = computed(() => {
    const number = issueNumber(this.run().ticket);
    return number ? `#${number}` : 'ticket';
  });

  protected readonly speakingNode = computed(() => {
    const speech = this.speaking();
    return speech ? nodeOf(speech.actor) : null;
  });

  protected readonly nodes = computed(() => {
    const state = this.state();
    const speaking = this.speakingNode();
    return STAGE_NODES.map((node) => {
      const actor = nodeActor(state, node);
      const at = NODE_AT[node];
      const isApprover = node === 'approver';
      return {
        node,
        at,
        above: !!LABEL_ABOVE[node],
        name: this.cast.name(node),
        src: isApprover ? this.approverAvatar() : this.cast.avatar(node),
        role: ROLE_LABELS[node],
        note: actor.note || (actor.phase === 'idle' ? 'up next' : ''),
        state: avatarState(state, node, speaking === node),
        meter: meterOf(state, node),
        working: actor.phase === 'working',
        profiled: !!CARD_AT[node],
      };
    });
  });

  protected readonly edges = computed(() => {
    const state = this.state();
    return (Object.keys(EDGES) as EdgeId[])
      .map((id) => ({ id, shape: EDGES[id], state: edgeState(state, id), pill: state.edges[id] ?? null }))
      .filter((edge) => !edge.shape.loop || edge.pill);
  });

  protected readonly chips = computed(() => {
    const state = this.state();
    const speaking = this.speakingNode();
    return STAGE_NODES.flatMap((node) => {
      const call = currentToolCall(nodeActor(state, node));
      return call && node !== speaking ? [{ node, at: CHIP_AT[node], title: call.title }] : [];
    });
  });

  protected readonly bubble = computed(() => {
    const speech = this.speaking();
    const node = this.speakingNode();
    return speech && node ? { at: BUBBLE_AT[node], text: speech.text, caret: BUBBLE_AT[node].caret ?? 0 } : null;
  });

  protected readonly card = computed(() => {
    const node = this.open();
    const at = node && CARD_AT[node];
    if (!node || !at) {
      return null;
    }
    // The pipeline's own steps play on triage's node, but the profile is triage's
    const actor = this.state().actors[node];
    return { at, name: this.cast.name(node), role: ROLE_LABELS[node], profile: actor.profile, phase: actor.phase };
  });

  protected readonly spotlights = computed(() => this.nodes().filter((node) => node.working && node.node !== 'approver'));

  protected readonly summary = computed(() =>
    this.nodes()
      .map((node) => `${node.name}, ${node.role}: ${node.note || node.state}.`)
      .join(' '),
  );

  /** Opens an agent's card, or keeps it open as the pointer moves onto it. */
  protected show(node: StageNode): void {
    clearTimeout(this.closing);
    this.open.set(node);
  }

  /** Keeps the card open: the pointer moved onto it. */
  protected keep(): void {
    clearTimeout(this.closing);
  }

  /** Closes the card once the pointer has been gone a moment. */
  protected hideSoon(): void {
    clearTimeout(this.closing);
    this.closing = setTimeout(() => this.open.set(null), CARD_GRACE_MS);
  }

  protected hide(): void {
    clearTimeout(this.closing);
    this.open.set(null);
  }

  /** A click opens the card, for touch screens, which have no hover; a second closes it. */
  protected toggle(node: StageNode): void {
    if (this.open() === node) {
      this.hide();
    } else {
      this.show(node);
    }
  }

  constructor() {
    const host = inject(ElementRef<HTMLElement>).nativeElement as HTMLElement;
    const destroyRef = inject(DestroyRef);
    destroyRef.onDestroy(() => clearTimeout(this.closing));
    afterNextRender(() => {
      const observer = new ResizeObserver(([entry]) =>
        this.scale.set(Math.min(MAX_SCALE, entry.contentRect.width / WIDTH)),
      );
      observer.observe(host);
      destroyRef.onDestroy(() => observer.disconnect());
    });
  }
}
