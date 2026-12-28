import { describeCode } from './problem';

describe('describeCode', () => {
  it.each([
    'user_delegation_required',
    'broker_unavailable',
    'capacity',
    'session_busy',
    'toolchain_unavailable',
    'repository_unavailable',
    'repository_not_allowed',
    'push_rejected',
    'review_rules_not_loaded',
    'run_owned_by_another_user',
  ])('says what to do about %s, which a host fails a run with', (code) => {
    expect(describeCode(code)).not.toBe('');
  });

  it('says nothing of a code it does not know', () => {
    expect(describeCode('something_else')).toBe('');
  });
});
