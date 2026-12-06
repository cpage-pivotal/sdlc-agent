import { Finding, RunActivity, RunEvent } from '../runs/run.models';
import { initialState, reduce, reduceAll } from './run-state';
import { edgeState } from './stage';

const sec021: Finding = {
  kind: 'SECURITY', severity: 'HIGH', rule: 'SEC-021', file: 'RateLimitFilter.java', line: 41,
  title: 'Rate-limit key read from X-Forwarded-For', detail: '',
};
const std014: Finding = {
  kind: 'STANDARDS', severity: 'MEDIUM', rule: 'STD-014', file: null, line: null,
  title: 'Default capacity is a magic number', detail: '',
};

/** A log: each activity gets the next seq, a second apart. */
function log(...activities: RunActivity[]): RunEvent[] {
  return activities.map((activity, i) => ({ ...activity, seq: i + 1, at: new Date(Date.UTC(2026, 11, 4, 12, 0, i)).toISOString() }) as RunEvent);
}

const triage: RunActivity[] = [
  { type: 'status', data: { status: 'RUNNING', iteration: 0 } },
  { type: 'stage.started', data: { stage: 'triage', actor: 'triage', iteration: 0 } },
  { type: 'alert', data: { alert: 'started', actor: 'triage', message: 'Reading the ticket: #42', details: {} } },
  { type: 'stage.completed', data: { stage: 'triage', actor: 'triage', summary: 'Rate-limit', details: { steps: ['a', 'b', 'c', 'd'] } } },
];

const round0: RunActivity[] = [
  { type: 'stage.started', data: { stage: 'implement', actor: 'coder', iteration: 0 } },
  { type: 'stage.completed', data: { stage: 'implement', actor: 'coder', summary: 'First cut', details: { headSha: '5b07d13aaaa', files: ['A.java', 'B.java'] } } },
  { type: 'alert', data: { alert: 'change_ready', actor: 'coder', message: 'Pushed 5b07d13', details: {} } },
  { type: 'stage.started', data: { stage: 'reviews', actor: 'pipeline', iteration: 0 } },
  { type: 'stage.started', data: { stage: 'reviews', actor: 'security', iteration: 0 } },
  { type: 'stage.started', data: { stage: 'reviews', actor: 'standards', iteration: 0 } },
  { type: 'stage.completed', data: { stage: 'reviews', actor: 'standards', summary: '1 finding', details: { headSha: '5b07d13aaaa', findings: [std014] } } },
  { type: 'alert', data: { alert: 'all_clear', actor: 'standards', message: 'Nothing blocking', details: {} } },
  { type: 'stage.completed', data: { stage: 'reviews', actor: 'security', summary: '1 finding, 1 blocking', details: { headSha: '5b07d13aaaa', findings: [sec021] } } },
  { type: 'alert', data: { alert: 'finding_raised', actor: 'security', message: '1 finding', details: {} } },
];

describe('run state', () => {
  it('casts the hand-offs of a round: plan, commit, a clear review and a finding sent back', () => {
    const state = reduceAll(log(...triage, ...round0));

    expect(state.handoffs.map((h) => [h.kind, h.from, h.to])).toEqual([
      ['ticket', 'triage', ['triage']],
      ['plan', 'triage', ['coder']],
      ['commit', 'coder', ['security', 'standards']],
      ['clear', 'standards', ['triage']],
      ['finding', 'security', ['coder']],
    ]);
    expect(state.handoffs.every((h) => h.kind === 'plan' || h.alert !== null)).toBe(true);
    expect(state.edges['triage-coder']?.label).toBe('plan · 4 steps');
    expect(state.edges['coder-security']?.label).toBe('5b07d13 · round 1');
    expect(state.edges['security-coder']).toEqual(expect.objectContaining({ label: 'r1 · SEC-021 · HIGH', tone: 'finding' }));
    expect(state.edges['standards-deployer']?.label).toBe('clear · 1 note');
    expect(state.actors.security).toEqual(expect.objectContaining({ phase: 'done', note: 'sent findings back' }));
    expect(state.stage).toEqual({ name: 'reviews', iteration: 0 });
  });

  it('marks the edges that led to whoever is working as active', () => {
    let state = reduceAll(log(...triage, ...round0.slice(0, 6)));
    expect(edgeState(state, 'coder-security')).toBe('active');
    expect(edgeState(state, 'triage-coder')).toBe('done');
    expect(edgeState(state, 'deployer-approver')).toBe('idle');

    state = reduceAll(log(...triage, ...round0, { type: 'stage.started', data: { stage: 'implement', actor: 'coder', iteration: 1 } }));
    expect(state.incoming.coder).toEqual(['security-coder']);
    expect(edgeState(state, 'security-coder')).toBe('active');
    expect(state.actors.coder.note).toBe('fixing');
  });

  it('sends the approver’s changes along their own edge', () => {
    const state = reduceAll(
      log(
        ...triage,
        ...round0,
        { type: 'status', data: { status: 'AWAITING_APPROVAL', stage: 'approve', iteration: 1 } },
        { type: 'decision', data: { kind: 'CHANGES_REQUESTED', comment: 'Log it' } },
        { type: 'alert', data: { alert: 'changes_requested', actor: 'pipeline', message: 'Changes requested: Log it', details: {} } },
        { type: 'stage.started', data: { stage: 'implement', actor: 'coder', iteration: 1 } },
      ),
    );

    const changes = state.handoffs.at(-1)!;
    expect(changes).toEqual(expect.objectContaining({ kind: 'changes', from: 'approver', to: ['coder'], text: 'Log it' }));
    expect(changes.alert?.kind).toBe('changes_requested');
    expect(state.incoming.coder).toEqual(['approver-coder']);
    expect(state.actors.coder.note).toBe('making your changes');
    expect(state.actors.approver.phase).toBe('idle');
  });

  it('merges a tool call’s updates and counts each call once', () => {
    const state = reduceAll(
      log(
        { type: 'stage.started', data: { stage: 'implement', actor: 'coder', iteration: 0 } },
        { type: 'tool-call', data: { actor: 'coder', id: 't1', title: 'read_file A.java', kind: 'read', status: 'pending' } },
        { type: 'tool-call', data: { actor: 'coder', id: 't1', status: 'in_progress' } },
        { type: 'tool-call', data: { actor: 'coder', id: 't1', status: 'completed' } },
        { type: 'tool-call', data: { actor: 'coder', id: 't2', title: './mvnw test', status: 'in_progress' } },
      ),
    );

    expect(state.toolCalls).toBe(2);
    expect(state.actors.coder.toolCalls).toEqual([
      { id: 't1', title: 'read_file A.java', kind: 'read', status: 'completed' },
      { id: 't2', title: './mvnw test', kind: null, status: 'in_progress' },
    ]);
  });

  it('keeps the latest context usage per agent, and shows a drop as a compaction', () => {
    const usage = (contextUsed: number): RunActivity => ({ type: 'usage', data: { actor: 'coder', contextUsed, contextSize: 1000 } });
    let state = reduceAll(log(usage(500), usage(740)));
    expect(state.actors.coder.usage).toEqual({ used: 740, size: 1000, percent: 74, compacted: false });

    state = reduceAll(log(usage(500), usage(740), usage(210)));
    expect(state.actors.coder.usage).toEqual({ used: 210, size: 1000, percent: 21, compacted: true, previousPercent: 74 });
    expect(state.actors.security.usage).toBeNull();
  });

  it('runs an agent’s text on, and starts over when it turns to reasoning', () => {
    const state = reduceAll(
      log(
        { type: 'text', data: { actor: 'coder', text: 'Hello ', reasoning: false } },
        { type: 'text', data: { actor: 'coder', text: 'there', reasoning: false } },
      ),
    );
    expect(state.actors.coder.text).toBe('Hello there');
    const thinking = reduce(state, { type: 'text', seq: 3, at: state.lastAt!, data: { actor: 'coder', text: 'Hmm', reasoning: true } });
    expect(thinking.actors.coder).toEqual(expect.objectContaining({ text: 'Hmm', reasoning: true }));
  });

  it('keeps what each agent runs with, as of its latest stage', () => {
    const reviewer = { runtime: 'goose', model: 'Qwen/Qwen3.8-27B-FP8', mode: 'smart_approve', permissions: 'DENY' as const, skills: ['org-standards'], mcpServers: [] };
    const state = reduceAll(
      log(
        { type: 'agent.profile', data: { actor: 'coder', profile: { runtime: 'goose', skills: [], mcpServers: [] } } },
        ...round0.slice(0, 5),
        { type: 'agent.profile', data: { actor: 'security', profile: reviewer } },
        { type: 'agent.profile', data: { actor: 'coder', profile: { runtime: 'opencode', model: 'm2', skills: [], mcpServers: [] } } },
        ...round0.slice(5),
      ),
    );
    expect(state.actors.security.profile).toEqual(reviewer);
    expect(state.actors.coder.profile?.runtime).toBe('opencode');
    expect(state.actors.standards.profile).toBeNull();
  });

  it('ignores an event it has seen, as a reconnecting stream may send', () => {
    const events = log(...triage);
    const state = reduceAll(events);
    expect(reduce(state, events[1])).toBe(state);
  });

  it('stops whoever was working when the run is cancelled, and blocks a stage that failed', () => {
    let state = reduceAll(
      log(
        { type: 'stage.started', data: { stage: 'deploy', actor: 'deployer', iteration: 0 } },
        { type: 'status', data: { status: 'CANCELLED', stage: 'deploy', iteration: 0 } },
      ),
    );
    expect(state.actors.deployer).toEqual(expect.objectContaining({ phase: 'idle', note: 'cancelled' }));

    state = reduceAll(
      log(
        { type: 'stage.started', data: { stage: 'implement', actor: 'coder', iteration: 0 } },
        { type: 'stage.failed', data: { stage: 'implement', actor: 'coder', reason: { code: 'host_unavailable', message: 'sdlc-coder did not answer' } } },
        { type: 'alert', data: { alert: 'failed', actor: 'coder', message: 'sdlc-coder did not answer', details: { code: 'host_unavailable' } } },
      ),
    );
    expect(state.actors.coder).toEqual(expect.objectContaining({ phase: 'blocked', note: 'host_unavailable' }));
    expect(state.handoffs).toHaveLength(1);
    expect(state.handoffs[0]).toEqual(expect.objectContaining({ kind: 'failed', alert: expect.objectContaining({ kind: 'failed' }) }));
  });

  it('starts empty', () => {
    const state = initialState();
    expect(state.lastSeq).toBe(0);
    expect(Object.values(state.actors).every((actor) => actor.phase === 'idle')).toBe(true);
  });
});
