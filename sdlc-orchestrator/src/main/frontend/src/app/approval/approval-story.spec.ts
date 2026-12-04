import { ApprovalView, Finding } from '../runs/run.models';
import { RunState, initialState } from '../theater/run-state';
import { chain, findingRows, loops } from './approval-story';

const sec021: Finding = { kind: 'SECURITY', severity: 'HIGH', rule: 'SEC-021', file: null, line: null, title: 'Key from a header', detail: '' };
const std014: Finding = { kind: 'STANDARDS', severity: 'MEDIUM', rule: 'STD-014', file: null, line: null, title: 'Magic number', detail: '' };

function view(securityFindings: Finding[], unresolved = false): ApprovalView {
  const report = (kind: 'SECURITY' | 'STANDARDS', findings: Finding[]) => ({ kind, headSha: '9c41e2a', findings, summary: '', skills: [] });
  return {
    packet: {
      plan: { repo: { fullName: 'acme/shop', cloneUrl: '', baseBranch: 'main' }, title: 'Rate-limit', summary: '', steps: [], issueUrl: null },
      change: { branch: 'sdlc/x', headSha: '9c41e2a7b3', files: [], summary: '' },
      iteration: 1,
      verdict: { headSha: '9c41e2a', reports: [report('SECURITY', securityFindings), report('STANDARDS', [std014])] },
      deploy: { deployed: true, appName: 'dev-shop-x', url: 'https://dev', reason: '' },
      deployFailure: null,
    },
    unresolved,
    blockingFindings: securityFindings.filter((f) => f.severity === 'HIGH'),
    standards: [],
  };
}

const history: RunState = {
  ...initialState(),
  commits: [
    { round: 0, sha: '5b07d13', files: [], summary: '' },
    { round: 1, sha: '9c41e2a', files: [], summary: '' },
  ],
  reviews: [
    { seq: 5, round: 0, actor: 'standards', headSha: '5b07d13', findings: [std014] },
    { seq: 6, round: 0, actor: 'security', headSha: '5b07d13', findings: [sec021] },
    { seq: 9, round: 1, actor: 'security', headSha: '9c41e2a', findings: [] },
  ],
};

const names = (actor: string) => ({ coder: 'DaShaun', security: 'David', standards: 'Kirti', deployer: 'Nick', triage: 'S.A.N.T.A.' })[actor] ?? actor;

describe('approval story', () => {
  it('tells the loop a finding went through, and that a later round fixed it', () => {
    expect(loops(view([]), history, names)).toBe('One loop: David sent SEC-021 back to DaShaun in round 1, and round 2 fixed it.');
    expect(loops(view([sec021], true), history, names)).toBe('One loop: David sent SEC-021 back to DaShaun in round 1, and it is still open.');
    expect(loops(view([]), initialState(), names)).toBeNull();
  });

  it('lists the open findings and those fixed on the way, blocking first', () => {
    expect(findingRows(view([]), history).map((row) => [row.finding.rule, row.status, row.fixedIn])).toEqual([
      ['SEC-021', 'fixed', 2],
      ['STD-014', 'open', undefined],
    ]);
    expect(findingRows(view([sec021], true), history).map((row) => [row.finding.rule, row.status])).toEqual([
      ['SEC-021', 'open-blocking'],
      ['STD-014', 'open'],
    ]);
  });

  it('chains the hand-offs that led to the approver', () => {
    expect(chain(view([]), history, 42, names).map((link) => [link.name, link.did, link.handoff])).toEqual([
      ['S.A.N.T.A.', 'triaged #42', 'plan'],
      ['DaShaun', '2 commits, 1 fix', '9c41e2a'],
      ['David · Kirti', 'both clear in round 2', 'clear'],
      ['Nick', 'deployed to dev', 'dev URL'],
    ]);
  });
});
