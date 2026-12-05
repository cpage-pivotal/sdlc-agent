import { HttpErrorResponse } from '@angular/common/http';

/**
 * An API refusal (RFC 9457 problem), with the orchestrator's `code` and the advice that
 * comes with it: where to sign in, or where to grant the broker what a run needs.
 */
export interface Problem {
  status: number;
  code: string;
  detail: string;
  loginUrl?: string;
  grantUrl?: string;
  systems?: string[];
}

export function problemOf(error: unknown): Problem {
  if (error instanceof HttpErrorResponse) {
    const body = (typeof error.error === 'object' && error.error) || {};
    return {
      status: error.status,
      code: body.code ?? (error.status === 0 ? 'unreachable' : `http_${error.status}`),
      detail:
        body.detail ??
        (error.status === 0 ? 'The orchestrator did not answer.' : error.statusText || 'Request failed'),
      loginUrl: body.loginUrl,
      grantUrl: body.grantUrl,
      systems: body.systems,
    };
  }
  return { status: 0, code: 'internal', detail: String(error) };
}

/** What a failure code means, for people. */
export function describeCode(code: string): string {
  switch (code) {
    case 'sign_in_required':
      return 'Your sign-in expired. Sign in again, then retry.';
    case 'user_delegation_required':
      return 'Grant the credential broker access to the systems a run needs, then retry.';
    case 'broker_unavailable':
      return 'The credential broker did not answer.';
    case 'host_unavailable':
      return 'An agent host did not answer.';
    case 'capacity':
      return 'The agent host is at capacity.';
    case 'timeout':
      return 'An agent took too long.';
    case 'interrupted':
      return 'The orchestrator restarted during the run.';
    case 'push_required':
      return 'You need push access to the repository.';
    case 'review_rules_not_loaded':
      return "A reviewer couldn't load the organization's rules, so its review doesn't count. Retry; if it fails again, the reviewer's log says why.";
    default:
      return '';
  }
}
