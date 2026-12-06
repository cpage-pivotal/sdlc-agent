// The orchestrator's API as the UI reads it (sdlc-orchestrator: run.Run, run.RunActivity,
// run.ApprovalView, github.Comparison, ...). Field names are the Java records'.

export type RunStatus =
  | 'RUNNING'
  | 'AWAITING_APPROVAL'
  | 'SUCCEEDED'
  | 'REJECTED'
  | 'FAILED'
  | 'CANCELLED'
  | 'DISCARDED';

export const FINAL_STATUSES: readonly RunStatus[] = ['SUCCEEDED', 'REJECTED', 'DISCARDED'];

export type Actor = 'triage' | 'coder' | 'security' | 'standards' | 'deployer' | 'approver' | 'pipeline';

export type DecisionKind = 'APPROVED' | 'CHANGES_REQUESTED' | 'REJECTED';

export type Severity = 'INFO' | 'LOW' | 'MEDIUM' | 'HIGH' | 'CRITICAL';

export type ReviewKind = 'SECURITY' | 'STANDARDS';

export interface Repo {
  fullName: string;
  cloneUrl: string;
  baseBranch: string;
}

export interface Ticket {
  repo: Repo;
  title: string;
  text: string;
  issueUrl: string | null;
}

export interface FailureReason {
  code: string;
  message: string;
}

export interface ApprovalDecision {
  kind: DecisionKind;
  comment: string | null;
}

export interface Run {
  id: string;
  owner: string;
  repository: string;
  branch: string;
  ticket: Ticket;
  status: RunStatus;
  stage: string | null;
  iteration: number;
  decision: ApprovalDecision | null;
  pullRequest: string | null;
  deployUrl: string | null;
  failure: FailureReason | null;
  createdAt: string;
  updatedAt: string;
  title: string;
}

export interface NewRun {
  repository: string;
  baseBranch?: string | null;
  issue?: number | null;
  text?: string | null;
}

export interface Finding {
  kind: ReviewKind;
  severity: Severity;
  rule: string | null;
  file: string | null;
  line: number | null;
  title: string;
  detail: string;
}

export interface SkillVersion {
  name: string;
  commit: string | null;
}

export interface ReviewReport {
  kind: ReviewKind;
  headSha: string;
  findings: Finding[];
  summary: string;
  skills: SkillVersion[];
}

export interface Plan {
  repo: Repo;
  title: string;
  summary: string;
  steps: string[];
  issueUrl: string | null;
}

export interface ChangeSummary {
  branch: string;
  headSha: string;
  files: string[];
  summary: string;
}

export interface DeployResult {
  deployed: boolean;
  appName: string;
  url: string | null;
  reason: string;
}

export interface ApprovalPacket {
  plan: Plan;
  change: ChangeSummary;
  iteration: number;
  verdict: { headSha: string; reports: ReviewReport[] };
  deploy: DeployResult | null;
  deployFailure: FailureReason | null;
}

export interface ApprovalView {
  packet: ApprovalPacket;
  unresolved: boolean;
  blockingFindings: Finding[];
  standards: string[];
}

export interface ChangedFile {
  filename: string;
  previousFilename: string | null;
  status: string;
  additions: number;
  deletions: number;
  patch: string | null;
}

export interface Comparison {
  base: string;
  head: string;
  status: string;
  aheadBy: number;
  behindBy: number;
  totalCommits: number;
  htmlUrl: string;
  files: ChangedFile[];
}

export interface Repository {
  fullName: string;
  defaultBranch: string;
  cloneUrl: string;
  htmlUrl: string;
  visibility: string;
  canPush: boolean;
}

export interface Issue {
  repository: string;
  number: number;
  title: string;
  body: string;
  htmlUrl: string;
  author: string;
  labels: string[];
  updatedAt: string | null;
}

export interface Grants {
  brokerConfigured: boolean;
  systems: Record<string, boolean>;
  grantUrl: string | null;
  ready: boolean;
}

/** What an agent runs with (contract.AgentProfile), as its host's card, or triage, says. */
export interface AgentProfile {
  /** `goose`, `opencode`; for triage `chat-client` (a chat model) or `direct` (no model). */
  runtime: string;
  model?: string | null;
  mode?: string | null;
  permissions?: 'APPROVE' | 'READ_ONLY' | 'DENY' | null;
  skills: string[];
  /** The skills' repository, and `@ref` when one is set. */
  skillsFrom?: string | null;
  mcpServers: string[];
}

// The run's event log, as streamed: {seq, type, at, data}

export interface PlanEntry {
  content: string;
  priority?: string;
  status?: string;
}

export type RunActivity =
  | {
      type: 'status';
      data: {
        status: RunStatus;
        stage?: string;
        iteration: number;
        failure?: FailureReason;
        pullRequest?: string;
        deployUrl?: string;
      };
    }
  | { type: 'stage.started'; data: { stage: string; actor: Actor; iteration: number } }
  | {
      type: 'stage.completed';
      data: { stage: string; actor: Actor; summary: string; details: Record<string, unknown> };
    }
  | { type: 'stage.failed'; data: { stage: string; actor: Actor; reason: FailureReason } }
  | { type: 'decision'; data: { kind: DecisionKind; comment?: string } }
  | { type: 'text'; data: { actor: Actor; text: string; reasoning: boolean } }
  | {
      type: 'tool-call';
      data: { actor: Actor; id: string; title?: string; kind?: string; status?: string };
    }
  | { type: 'plan'; data: { actor: Actor; entries: PlanEntry[] } }
  | { type: 'agent.profile'; data: { actor: Actor; profile: AgentProfile } }
  | {
      type: 'usage';
      data: {
        actor: Actor;
        contextUsed: number;
        contextSize: number;
        costAmount?: number;
        costCurrency?: string;
      };
    }
  | {
      type: 'alert';
      data: { alert: AlertKind; actor: Actor; message: string; details: Record<string, unknown> };
    };

export type AlertKind =
  | 'started'
  | 'change_ready'
  | 'finding_raised'
  | 'all_clear'
  | 'fix_applied'
  | 'deploy_succeeded'
  | 'deploy_skipped'
  | 'awaiting_approval'
  | 'changes_requested'
  | 'rejected'
  | 'pr_opened'
  | 'failed';

export type RunEvent = RunActivity & { seq: number; at: string };

export function isBlocking(finding: Pick<Finding, 'severity'>): boolean {
  return finding.severity === 'HIGH' || finding.severity === 'CRITICAL';
}

/** The issue number of a ticket, from its page's URL. */
export function issueNumber(ticket: Ticket): number | null {
  const match = ticket.issueUrl?.match(/\/issues\/(\d+)/);
  return match ? Number(match[1]) : null;
}

export function shortSha(sha: string | null | undefined): string {
  return sha ? sha.slice(0, 7) : '';
}
