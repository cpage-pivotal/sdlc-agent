import { AvatarState, ContextMeter } from '../cast/agent-avatar';
import { Actor } from '../runs/run.models';
import { ActorState, EdgeId, RunState, ToolCallState } from './run-state';

/** The actors as nodes of the stage: the host (triage, and the pipeline's own steps) plays both. */
export type StageNode = 'triage' | 'coder' | 'security' | 'standards' | 'deployer' | 'approver';

export const STAGE_NODES: StageNode[] = ['triage', 'coder', 'security', 'standards', 'deployer', 'approver'];

/** Whose node an actor appears on. */
export function nodeOf(actor: Actor): StageNode {
  return actor === 'pipeline' ? 'triage' : actor;
}

/** The state shown on a node: the host's is the pipeline's while that does something. */
export function nodeActor(state: RunState, node: StageNode): ActorState {
  if (node === 'triage' && state.actors.pipeline.phase !== 'idle') {
    return state.actors.pipeline;
  }
  return state.actors[node];
}

/** The tool call an actor is making now, if any. */
export function currentToolCall(actor: ActorState): ToolCallState | null {
  if (actor.phase !== 'working') {
    return null;
  }
  const last = actor.toolCalls.at(-1);
  return last && (last.status === 'pending' || last.status === 'in_progress') ? last : null;
}

export function avatarState(state: RunState, node: StageNode, speaking: boolean): AvatarState {
  if (speaking) {
    return 'speaking';
  }
  const actor = nodeActor(state, node);
  switch (actor.phase) {
    case 'blocked':
      return 'blocked';
    case 'working':
      return currentToolCall(actor) ? 'acting' : 'thinking';
    case 'done':
      return 'done';
    default:
      return 'idle';
  }
}

/**
 * The context meter of an ACP agent: empty until its first usage. Triage runs on the
 * orchestrator's chat model and sends none, and the approver is a person: no meter.
 */
export function meterOf(state: RunState, node: StageNode): ContextMeter | null | undefined {
  if (node === 'triage' || node === 'approver') {
    return undefined;
  }
  const usage = state.actors[node].usage;
  return usage
    ? { percent: usage.percent, compacted: usage.compacted, previousPercent: usage.previousPercent }
    : null;
}

export type EdgeState = 'idle' | 'done' | 'active';

export function edgeTarget(edge: EdgeId): Actor {
  return edge.slice(edge.indexOf('-') + 1) as Actor;
}

export function edgeState(state: RunState, edge: EdgeId): EdgeState {
  const target = edgeTarget(edge);
  if (state.actors[target].phase === 'working' && state.incoming[target]?.includes(edge)) {
    return 'active';
  }
  return state.edges[edge] ? 'done' : 'idle';
}
