import { ApprovalView, Finding, ReviewKind, isBlocking, shortSha } from '../runs/run.models';
import { RunState } from '../theater/run-state';

/** One link of the chain of hand-offs that led to the approver. */
export interface ChainLink {
  actors: ('triage' | 'coder' | 'security' | 'standards' | 'deployer')[];
  you?: boolean;
  name: string;
  did: string;
  handoff: string;
  tone: 'plain' | 'clear' | 'finding' | 'muted';
}

export interface FindingRow {
  finding: Finding;
  actor: 'security' | 'standards';
  status: 'open-blocking' | 'open' | 'fixed';
  /** The round that fixed it, from 1. */
  fixedIn?: number;
}

const REVIEWER: Record<ReviewKind, 'security' | 'standards'> = { SECURITY: 'security', STANDARDS: 'standards' };

export function chain(view: ApprovalView, state: RunState, issue: number | null, names: (actor: string) => string): ChainLink[] {
  const packet = view.packet;
  const commits = Math.max(1, state.commits.length);
  const fixes = commits - 1;
  const lastRound = packet.iteration + 1;
  const deployed = packet.deploy?.deployed === true;
  return [
    {
      actors: ['triage'],
      name: names('triage'),
      did: issue ? `triaged #${issue}` : 'triaged the ticket',
      handoff: 'plan',
      tone: 'plain',
    },
    {
      actors: ['coder'],
      name: names('coder'),
      did: `${commits} ${commits === 1 ? 'commit' : 'commits'}${fixes ? `, ${fixes} ${fixes === 1 ? 'fix' : 'fixes'}` : ''}`,
      handoff: shortSha(packet.change.headSha),
      tone: 'plain',
    },
    {
      actors: ['security', 'standards'],
      name: `${names('security')} · ${names('standards')}`,
      did: view.unresolved
        ? `${view.blockingFindings.length} blocking still open`
        : `both clear in round ${lastRound}`,
      handoff: view.unresolved ? 'findings open' : 'clear',
      tone: view.unresolved ? 'finding' : 'clear',
    },
    {
      actors: ['deployer'],
      name: names('deployer'),
      did: deployed ? 'deployed to dev' : 'no dev deployment',
      handoff: deployed ? 'dev URL' : 'no dev app',
      tone: deployed ? 'plain' : 'muted',
    },
  ];
}

/**
 * The loops the change went through: what each reviewer sent back, and whether a later
 * round fixed it; and the changes the approver asked for.
 */
export function loops(view: ApprovalView, state: RunState, names: (actor: string) => string): string | null {
  const open = new Set(view.packet.verdict.reports.flatMap((r) => r.findings).map(keyOf));
  const sentences: string[] = [];
  for (const review of state.reviews) {
    const blocking = review.findings.filter(isBlocking);
    if (blocking.length === 0) {
      continue;
    }
    const rules = blocking.map((f) => f.rule ?? f.title).join(', ');
    const fixed = blocking.every((f) => !open.has(keyOf(f)));
    sentences.push(
      `${names(review.actor)} sent ${rules} back to ${names('coder')} in round ${review.round + 1}` +
        (fixed ? `, and round ${review.round + 2} fixed it` : ', and it is still open'),
    );
  }
  const changes = state.decisions.filter((d) => d.kind === 'CHANGES_REQUESTED').length;
  if (changes) {
    sentences.push(`you asked for changes ${changes === 1 ? 'once' : `${changes} times`}`);
  }
  if (sentences.length === 0) {
    return null;
  }
  const count = sentences.length === 1 ? 'One loop' : `${sentences.length} loops`;
  const text = sentences.join('; ');
  return `${count}: ${text.charAt(0).toUpperCase()}${text.slice(1)}.`;
}

/** The findings the approver sees: those open on the commit up for approval, and those fixed on the way. */
export function findingRows(view: ApprovalView, state: RunState): FindingRow[] {
  const open: FindingRow[] = view.packet.verdict.reports.flatMap((report) =>
    report.findings.map((finding) => ({
      finding,
      actor: REVIEWER[report.kind],
      status: isBlocking(finding) ? ('open-blocking' as const) : ('open' as const),
    })),
  );
  const openKeys = new Set(open.map((row) => keyOf(row.finding)));
  const fixed = new Map<string, FindingRow>();
  for (const review of state.reviews) {
    for (const finding of review.findings.filter(isBlocking)) {
      const key = keyOf(finding);
      if (!openKeys.has(key) && !fixed.has(key)) {
        fixed.set(key, { finding, actor: review.actor, status: 'fixed', fixedIn: review.round + 2 });
      }
    }
  }
  const order = { 'open-blocking': 0, fixed: 1, open: 2 };
  return [...open, ...fixed.values()].sort((a, b) => order[a.status] - order[b.status]);
}

function keyOf(finding: Finding): string {
  return `${finding.kind}:${finding.rule ?? finding.title}`;
}
