import {
  Actor,
  AgentProfile,
  AlertKind,
  DecisionKind,
  FailureReason,
  Finding,
  PlanEntry,
  RunEvent,
  RunStatus,
  isBlocking,
  shortSha,
} from '../runs/run.models';

/**
 * What the run theater shows, worked out from the run's event log one event at a time
 * ({@link reduce}): each actor's state, the hand-offs between them ("who told whom"), the
 * last hand-off along each edge of the stage, and the context meters.
 */
export interface RunState {
  lastSeq: number;
  firstAt: string | null;
  lastAt: string | null;
  status: StatusState | null;
  /** The pipeline's node the run is at, and the round of changes it works on. */
  stage: { name: string; iteration: number } | null;
  actors: Record<Actor, ActorState>;
  /** Who told whom, in order. */
  handoffs: Handoff[];
  /** The last hand-off along each edge of the stage. */
  edges: Partial<Record<EdgeId, EdgePill>>;
  /** For each actor, the edges that led to its current stage. */
  incoming: Partial<Record<Actor, EdgeId[]>>;
  toolCalls: number;
  plan: { title: string; steps: string[] } | null;
  commits: Commit[];
  reviews: ReviewRound[];
  decisions: { seq: number; kind: DecisionKind; comment: string | null }[];
  deploy: { deployed: boolean; url: string | null; appName: string | null; reason: string } | null;
  alerts: AlertEntry[];
}

export interface StatusState {
  status: RunStatus;
  stage: string | null;
  iteration: number;
  failure: FailureReason | null;
  pullRequest: string | null;
  deployUrl: string | null;
}

export type Phase = 'idle' | 'working' | 'done' | 'blocked';

export interface ActorState {
  phase: Phase;
  /** The round of changes its latest stage worked on, 0 for the first. */
  round: number;
  /** Its state in a few words, under its name. */
  note: string;
  /** When its current or last stage started. */
  since: string | null;
  toolCalls: ToolCallState[];
  plan: PlanEntry[];
  usage: UsageState | null;
  text: string;
  reasoning: boolean;
  /** What it runs with, as of its latest stage; null in runs from before it was recorded. */
  profile: AgentProfile | null;
}

export interface ToolCallState {
  id: string;
  title: string;
  kind: string | null;
  status: string;
}

export interface UsageState {
  used: number;
  size: number;
  percent: number;
  compacted: boolean;
  previousPercent?: number;
}

export type HandoffKind =
  | 'ticket'
  | 'plan'
  | 'commit'
  | 'finding'
  | 'clear'
  | 'deploy'
  | 'skipped'
  | 'waiting'
  | 'changes'
  | 'approved'
  | 'rejected'
  | 'pr'
  | 'failed'
  | 'note';

export interface Handoff {
  seq: number;
  at: string;
  from: Actor;
  to: Actor[];
  kind: HandoffKind;
  text: string;
  link: string | null;
  /** The alert its sender voiced with it, if any. */
  alert: { seq: number; kind: AlertKind; actor: Actor } | null;
  /** The alerts that go with it. */
  expects: AlertKind[];
}

export type EdgeId =
  | 'triage-coder'
  | 'coder-security'
  | 'coder-standards'
  | 'security-coder'
  | 'standards-coder'
  | 'security-deployer'
  | 'standards-deployer'
  | 'deployer-approver'
  | 'approver-coder';

export type PillTone = 'plain' | 'commit' | 'finding' | 'clear' | 'muted';

export interface EdgePill {
  label: string;
  tone: PillTone;
  seq: number;
}

export interface Commit {
  round: number;
  sha: string;
  files: string[];
  summary: string;
}

export interface ReviewRound {
  seq: number;
  round: number;
  actor: 'security' | 'standards';
  headSha: string;
  findings: Finding[];
}

export interface AlertEntry {
  seq: number;
  at: string;
  alert: AlertKind;
  actor: Actor;
  message: string;
  details: Record<string, unknown>;
}

const ACTORS: Actor[] = ['triage', 'coder', 'security', 'standards', 'deployer', 'approver', 'pipeline'];
const MAX_TOOL_CALLS = 30;
const MAX_TEXT = 600;
/** Alerts that have no hand-off of their own to go with: they make one. */
const STANDALONE: AlertKind[] = ['started', 'awaiting_approval', 'pr_opened', 'changes_requested', 'rejected', 'failed'];

export function initialState(): RunState {
  return {
    lastSeq: 0,
    firstAt: null,
    lastAt: null,
    status: null,
    stage: null,
    actors: Object.fromEntries(ACTORS.map((actor) => [actor, idleActor()])) as Record<Actor, ActorState>,
    handoffs: [],
    edges: {},
    incoming: {},
    toolCalls: 0,
    plan: null,
    commits: [],
    reviews: [],
    decisions: [],
    deploy: null,
    alerts: [],
  };
}

function idleActor(): ActorState {
  return {
    phase: 'idle',
    round: 0,
    note: '',
    since: null,
    toolCalls: [],
    plan: [],
    usage: null,
    text: '',
    reasoning: false,
    profile: null,
  };
}

/** The state after one more event of the run's log. Events already applied are ignored. */
export function reduce(state: RunState, event: RunEvent): RunState {
  if (event.seq <= state.lastSeq) {
    return state;
  }
  const next: RunState = {
    ...state,
    lastSeq: event.seq,
    firstAt: state.firstAt ?? event.at,
    lastAt: event.at,
  };
  switch (event.type) {
    case 'status':
      return status(next, event);
    case 'stage.started':
      return stageStarted(next, event);
    case 'stage.completed':
      return stageCompleted(next, event);
    case 'stage.failed': {
      const { actor, reason, stage } = event.data;
      const who = actor === 'pipeline' && stage === 'reviews' ? 'pipeline' : actor;
      return addHandoff(
        withActor(next, who, { phase: 'blocked', note: reason.code }),
        handoff(event, who === 'pipeline' ? 'triage' : who, [], 'failed', `${reason.code}: ${reason.message}`, [
          'failed',
        ]),
      );
    }
    case 'decision':
      return decision(next, event);
    case 'text': {
      const { actor, text, reasoning } = event.data;
      const current = next.actors[actor];
      const joined = current.reasoning === reasoning ? current.text + text : text;
      return withActor(next, actor, { text: joined.slice(-MAX_TEXT), reasoning });
    }
    case 'tool-call':
      return toolCall(next, event);
    case 'plan':
      return withActor(next, event.data.actor, { plan: event.data.entries });
    case 'agent.profile':
      return withActor(next, event.data.actor, { profile: event.data.profile });
    case 'usage':
      return usage(next, event);
    case 'alert':
      return alert(next, event);
  }
}

/** Every event of a log, in order. */
export function reduceAll(events: RunEvent[], state = initialState()): RunState {
  return events.reduce(reduce, state);
}

/** The round of changes the run got to, 0 for the first: the coder's last. */
export function lastRound(state: RunState): number {
  return state.actors.coder.round;
}

type Of<T extends RunEvent['type']> = Extract<RunEvent, { type: T }>;

function status(state: RunState, event: Of<'status'>): RunState {
  const data = event.data;
  let next: RunState = {
    ...state,
    stage: data.stage ? { name: data.stage, iteration: data.iteration } : state.stage,
    status: {
      status: data.status,
      stage: data.stage ?? null,
      iteration: data.iteration,
      failure: data.failure ?? null,
      pullRequest: data.pullRequest ?? null,
      deployUrl: data.deployUrl ?? null,
    },
  };
  switch (data.status) {
    case 'AWAITING_APPROVAL':
      next = withActor(next, 'approver', { phase: 'working', note: 'your call', since: event.at });
      next = { ...next, incoming: { ...next.incoming, approver: ['deployer-approver'] } };
      break;
    case 'CANCELLED':
    case 'DISCARDED':
      next = settle(next, 'idle', data.status === 'CANCELLED' ? 'cancelled' : 'discarded');
      break;
    case 'SUCCEEDED':
    case 'REJECTED':
      next = settle(next, 'done', null);
      break;
  }
  return next;
}

/** Whoever is still working stops. */
function settle(state: RunState, phase: Phase, note: string | null): RunState {
  let next = state;
  for (const actor of ACTORS) {
    if (state.actors[actor].phase === 'working') {
      next = withActor(next, actor, { phase, note: note ?? state.actors[actor].note });
    }
  }
  return next;
}

function stageStarted(current: RunState, event: Of<'stage.started'>): RunState {
  const { stage, actor, iteration } = event.data;
  // the reviews' own branches start within the reviews stage
  const state =
    actor === 'security' || actor === 'standards' ? current : { ...current, stage: { name: stage, iteration } };
  const base = { phase: 'working' as Phase, round: iteration, since: event.at };
  switch (stage) {
    case 'triage':
      return withIncoming(withActor(state, 'triage', { ...base, note: 'reading the ticket' }), 'triage', []);
    case 'implement': {
      const lastDecision = state.decisions.at(-1);
      const lastReview = state.reviews.at(-1);
      const changesRequested =
        lastDecision?.kind === 'CHANGES_REQUESTED' && (!lastReview || lastDecision.seq > lastReview.seq);
      const incoming: EdgeId[] = changesRequested
        ? ['approver-coder']
        : iteration > 0
          ? (['security', 'standards'] as const)
              .filter((reviewer) => latestReview(state, reviewer)?.findings.some(isBlocking))
              .map((reviewer): EdgeId => `${reviewer}-coder`)
          : ['triage-coder'];
      let next = withActor(state, 'coder', {
        ...base,
        note: changesRequested ? 'making your changes' : iteration > 0 ? 'fixing' : 'coding',
        plan: [],
        text: '',
      });
      if (state.actors.approver.phase !== 'idle') {
        next = withActor(next, 'approver', { phase: 'idle', note: '' });
      }
      return withIncoming(next, 'coder', incoming);
    }
    case 'reviews':
      if (actor !== 'security' && actor !== 'standards') {
        return state;
      }
      return withIncoming(
        withActor(state, actor, { ...base, note: 'reviewing', plan: [], text: '' }),
        actor,
        [`coder-${actor}`],
      );
    case 'deploy':
      return withIncoming(
        withActor(state, 'deployer', { ...base, note: 'deploying', plan: [], text: '' }),
        'deployer',
        ['security-deployer', 'standards-deployer'],
      );
    case 'approve':
      return withIncoming(
        withActor(state, 'approver', { ...base, note: 'your call' }),
        'approver',
        ['deployer-approver'],
      );
    case 'openPullRequest':
      return withActor(state, 'pipeline', { ...base, note: 'opening the pull request' });
    case 'cleanup':
      return withActor(state, 'pipeline', { ...base, note: 'cleaning up' });
    default:
      return state;
  }
}

function stageCompleted(state: RunState, event: Of<'stage.completed'>): RunState {
  const { stage, actor, summary, details } = event.data;
  switch (stage) {
    case 'triage': {
      const steps = stringList(details['steps']);
      const next = withActor(state, 'triage', { phase: 'done', note: 'plan made' });
      return addHandoff(
        {
          ...next,
          plan: { title: summary, steps },
          edges: { ...next.edges, 'triage-coder': pill(stepsLabel(steps.length, 'plan'), 'plain', event) },
        },
        handoff(event, 'triage', ['coder'], 'plan', planText(summary, steps)),
      );
    }
    case 'implement': {
      const coder = state.actors.coder;
      const sha = String(details['headSha'] ?? '');
      const files = stringList(details['files']);
      const round = coder.round;
      const label = `${shortSha(sha)} · round ${round + 1}`;
      const next = withActor(state, 'coder', {
        phase: 'done',
        note: round > 0 || state.commits.length > 0 ? 'fix pushed' : 'change pushed',
      });
      return addHandoff(
        {
          ...next,
          commits: [...next.commits, { round, sha, files, summary }],
          edges: {
            ...next.edges,
            'coder-security': pill(label, 'commit', event),
            'coder-standards': pill(label, 'commit', event),
          },
        },
        handoff(
          event,
          'coder',
          ['security', 'standards'],
          'commit',
          `${shortSha(sha)} · ${files.length} ${files.length === 1 ? 'file' : 'files'}${summary ? ` · ${summary}` : ''}`,
          ['change_ready', 'fix_applied'],
        ),
      );
    }
    case 'reviews': {
      if (actor !== 'security' && actor !== 'standards') {
        return state;
      }
      const findings = (Array.isArray(details['findings']) ? details['findings'] : []) as Finding[];
      const blocking = findings.filter(isBlocking);
      const round = state.actors[actor].round;
      const review: ReviewRound = {
        seq: event.seq,
        round,
        actor,
        headSha: String(details['headSha'] ?? ''),
        findings,
      };
      const next: RunState = { ...state, reviews: [...state.reviews, review] };
      if (blocking.length > 0) {
        const first = blocking[0];
        const label = `r${round + 1} · ${first.rule ?? first.title} · ${first.severity}${blocking.length > 1 ? ` +${blocking.length - 1}` : ''}`;
        return addHandoff(
          {
            ...withActor(next, actor, { phase: 'done', note: 'sent findings back' }),
            edges: { ...next.edges, [`${actor}-coder`]: pill(label, 'finding', event) },
          },
          handoff(
            event,
            actor,
            ['coder'],
            'finding',
            blocking.map(describeFinding).join('; ') + '. Only blocking findings go back.',
            ['finding_raised', 'all_clear'],
          ),
        );
      }
      const notes = findings.length;
      const rules = [...new Set(findings.map((f) => f.rule).filter((rule): rule is string => !!rule))];
      return addHandoff(
        {
          ...withActor(next, actor, { phase: 'done', note: 'clear' }),
          edges: {
            ...next.edges,
            [`${actor}-deployer`]: pill(notes ? `clear · ${notes} ${notes === 1 ? 'note' : 'notes'}` : 'clear', 'clear', event),
          },
        },
        handoff(
          event,
          actor,
          ['triage'],
          'clear',
          `Round ${round + 1} clear${notes ? ` · ${notes} ${notes === 1 ? 'note' : 'notes'}${rules.length ? `, ${rules.join(', ')}` : ''} (not blocking)` : ''}`,
          ['finding_raised', 'all_clear'],
        ),
      );
    }
    case 'deploy': {
      const url = typeof details['url'] === 'string' ? details['url'] : null;
      const appName = typeof details['appName'] === 'string' ? details['appName'] : null;
      const deploy = { deployed: url !== null, url, appName, reason: summary };
      const next = withActor({ ...state, deploy }, 'deployer', {
        phase: 'done',
        note: url ? 'deployed to dev' : 'no deployment',
      });
      return addHandoff(
        {
          ...next,
          edges: {
            ...next.edges,
            'deployer-approver': url ? pill('dev URL', 'plain', event) : pill('no dev app', 'muted', event),
          },
        },
        {
          ...handoff(
            event,
            'deployer',
            ['approver'],
            url ? 'deploy' : 'skipped',
            url ? `Running at ${url}` : summary || 'Not deployed',
            ['deploy_succeeded', 'deploy_skipped'],
          ),
          link: url,
        },
      );
    }
    case 'approve': {
      const note =
        summary === 'APPROVED' ? 'approved' : summary === 'REJECTED' ? 'rejected' : 'asked for changes';
      return withActor(state, 'approver', { phase: 'done', note });
    }
    case 'openPullRequest':
      return withActor(state, 'pipeline', {
        phase: 'done',
        note: details['pullRequest'] ? 'pull request open' : summary.toLowerCase(),
      });
    case 'cleanup':
      return withActor(state, 'pipeline', { phase: 'done', note: 'cleaned up' });
    default:
      return state;
  }
}

function decision(state: RunState, event: Of<'decision'>): RunState {
  const { kind } = event.data;
  const comment = event.data.comment ?? null;
  const next: RunState = {
    ...withActor(state, 'approver', {
      phase: 'done',
      note: kind === 'APPROVED' ? 'approved' : kind === 'REJECTED' ? 'rejected' : 'asked for changes',
    }),
    decisions: [...state.decisions, { seq: event.seq, kind, comment }],
  };
  switch (kind) {
    case 'CHANGES_REQUESTED':
      return addHandoff(
        { ...next, edges: { ...next.edges, 'approver-coder': pill('changes requested', 'finding', event) } },
        handoff(event, 'approver', ['coder'], 'changes', comment ?? 'Changes requested', ['changes_requested']),
      );
    case 'REJECTED':
      return addHandoff(
        next,
        handoff(event, 'approver', ['pipeline'], 'rejected', comment ? `Rejected: ${comment}` : 'Rejected', [
          'rejected',
        ]),
      );
    case 'APPROVED':
      return addHandoff(
        next,
        handoff(event, 'approver', ['pipeline'], 'approved', comment ? `Approved: ${comment}` : 'Approved'),
      );
  }
}

function toolCall(state: RunState, event: Of<'tool-call'>): RunState {
  const { actor, id, title, kind } = event.data;
  const calls = state.actors[actor].toolCalls;
  const index = calls.findIndex((call) => call.id === id);
  if (index >= 0) {
    const updated = [...calls];
    updated[index] = {
      ...calls[index],
      title: title ?? calls[index].title,
      kind: kind ?? calls[index].kind,
      status: event.data.status ?? calls[index].status,
    };
    return withActor(state, actor, { toolCalls: updated });
  }
  const call: ToolCallState = { id, title: title ?? id, kind: kind ?? null, status: event.data.status ?? 'pending' };
  return withActor(
    { ...state, toolCalls: state.toolCalls + 1 },
    actor,
    { toolCalls: [...calls, call].slice(-MAX_TOOL_CALLS) },
  );
}

function usage(state: RunState, event: Of<'usage'>): RunState {
  const { actor, contextUsed, contextSize } = event.data;
  const previous = state.actors[actor].usage;
  const percent = contextSize > 0 ? Math.min(100, Math.round((contextUsed / contextSize) * 100)) : 0;
  const compacted = previous !== null && contextUsed < previous.used;
  return withActor(state, actor, {
    usage: {
      used: contextUsed,
      size: contextSize,
      percent,
      compacted,
      ...(compacted ? { previousPercent: previous.percent } : {}),
    },
  });
}

function alert(state: RunState, event: Of<'alert'>): RunState {
  const { alert: kind, actor, message, details } = event.data;
  const next: RunState = {
    ...state,
    alerts: [...state.alerts, { seq: event.seq, at: event.at, alert: kind, actor, message, details }],
  };
  const voiced = { seq: event.seq, kind, actor };
  // The hand-off the alert goes with: the latest of its sender's that expects it
  for (let i = next.handoffs.length - 1; i >= Math.max(0, next.handoffs.length - 6); i--) {
    const row = next.handoffs[i];
    if (row.alert === null && row.expects.includes(kind) && (sameVoice(row.from, actor) || kind === 'failed')) {
      const handoffs = [...next.handoffs];
      handoffs[i] = { ...row, alert: voiced };
      return { ...next, handoffs };
    }
  }
  if (!STANDALONE.includes(kind)) {
    return next;
  }
  const url = typeof details['url'] === 'string' ? details['url'] : null;
  switch (kind) {
    case 'started':
      return addHandoff(next, { ...handoff(event, 'triage', ['triage'], 'ticket', message), alert: voiced });
    case 'awaiting_approval':
      return addHandoff(next, { ...handoff(event, 'pipeline', ['approver'], 'waiting', message), alert: voiced });
    case 'pr_opened':
      return addHandoff(next, {
        ...handoff(event, 'pipeline', ['approver'], 'pr', message),
        alert: voiced,
        link: url,
      });
    default:
      return addHandoff(next, {
        ...handoff(event, actor, [], kind === 'failed' ? 'failed' : 'note', message),
        alert: voiced,
      });
  }
}

/** Triage and the pipeline are one character, the host, who also voices the approver's decisions. */
function sameVoice(from: Actor, speaker: Actor): boolean {
  const host = (actor: Actor) => (actor === 'pipeline' || actor === 'approver' ? 'triage' : actor);
  return host(from) === host(speaker);
}

function latestReview(state: RunState, actor: 'security' | 'standards'): ReviewRound | undefined {
  return state.reviews.filter((review) => review.actor === actor).at(-1);
}

function withActor(state: RunState, actor: Actor, changes: Partial<ActorState>): RunState {
  return { ...state, actors: { ...state.actors, [actor]: { ...state.actors[actor], ...changes } } };
}

function withIncoming(state: RunState, actor: Actor, edges: EdgeId[]): RunState {
  return { ...state, incoming: { ...state.incoming, [actor]: edges } };
}

function addHandoff(state: RunState, row: Handoff): RunState {
  return { ...state, handoffs: [...state.handoffs, row] };
}

function handoff(
  event: RunEvent,
  from: Actor,
  to: Actor[],
  kind: HandoffKind,
  text: string,
  expects: AlertKind[] = [],
): Handoff {
  return { seq: event.seq, at: event.at, from, to, kind, text, link: null, alert: null, expects };
}

function pill(label: string, tone: PillTone, event: RunEvent): EdgePill {
  return { label, tone, seq: event.seq };
}

function stringList(value: unknown): string[] {
  return Array.isArray(value) ? value.map(String) : [];
}

function stepsLabel(count: number, prefix: string): string {
  return count > 0 ? `${prefix} · ${count} ${count === 1 ? 'step' : 'steps'}` : prefix;
}

function planText(title: string, steps: string[]): string {
  if (steps.length === 0) {
    return title;
  }
  return `${steps.length} ${steps.length === 1 ? 'step' : 'steps'}: ${steps.join('; ')}`;
}

export function describeFinding(finding: Finding): string {
  return [finding.severity, finding.rule, '·', finding.title].filter(Boolean).join(' ');
}
