import { ApiError, type ApiErrorKind } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import { en } from '@/lib/i18n/dictionaries/en';
import { ko } from '@/lib/i18n/dictionaries/ko';
import {
  isWithdrawn,
  readWithdrawalAccounts,
  readWithdrawalMember,
  readWithdrawalPreview,
  withdrawalFailure,
} from './withdrawal';

const SERVER_TEXT = '서버 국문 문구';
const failure = (kind: ApiErrorKind, status: number | null, code: string | null = null) =>
  new ApiError(kind, status, code, SERVER_TEXT);

describe('readWithdrawalPreview', () => {
  const eligible = { withdrawable: true, blockers: [], socialProviders: [] };

  it('enabled 가 정확히 true 일 때만 탈퇴 실행이 켜진 것으로 본다', () => {
    expect(readWithdrawalPreview({ ...eligible, enabled: true })).toEqual({
      status: 'eligible',
      enabled: true,
    });
    for (const enabled of [undefined, null, false, 'true', 1]) {
      expect(readWithdrawalPreview({ ...eligible, enabled })).toEqual({
        status: 'eligible',
        enabled: false,
      });
    }
    expect(readWithdrawalPreview(eligible)).toMatchObject({ enabled: false });
  });

  it('막는 사유가 있으면 enabled 와 상관없이 막힌 상태다', () => {
    const blockers = [{ reason: { code: 'CLAIM_IN_PROGRESS' }, count: 2 }];
    expect(readWithdrawalPreview({ withdrawable: false, blockers, enabled: true })).toEqual({
      status: 'blocked',
      blockers: [{ code: 'CLAIM_IN_PROGRESS', count: 2 }],
    });
  });
});

it('탈퇴할 계정은 아이디와 이메일을 모두 읽었을 때만 안다', () => {
  const member = { memberId: '1935', email: 'member@example.test' };
  expect(readWithdrawalMember({ ...member, name: '시험 회원' })).toEqual(member);
  for (const value of [
    null,
    [],
    {},
    { ...member, memberId: 1935 },
    { ...member, memberId: '' },
    { ...member, email: null },
    { ...member, email: '' },
  ]) {
    expect(readWithdrawalMember(value)).toBeNull();
  }
});

it('passwordEnabled 가 boolean 이 아니면 계정 종류를 추측하지 않는다', () => {
  expect(readWithdrawalAccounts({ passwordEnabled: false, providers: ['kakao'] })).toEqual({
    passwordEnabled: false,
    providers: ['kakao'],
  });
  for (const passwordEnabled of [undefined, null, 'false', 0]) {
    expect(readWithdrawalAccounts({ passwordEnabled, providers: ['kakao'] })).toBeNull();
  }
  expect(readWithdrawalAccounts({ passwordEnabled: true })).toBeNull();
  expect(readWithdrawalAccounts(null)).toBeNull();
});

it('withdrawnAt 문자열을 받았을 때만 탈퇴한 것이다', () => {
  expect(isWithdrawn({ withdrawnAt: '2026-12-28T00:00:00Z' })).toBe(true);
  for (const value of [null, undefined, 'ok', [], {}, { withdrawnAt: null }, { withdrawnAt: 1 }]) {
    expect(isWithdrawn(value)).toBe(false);
  }
});

describe.each([
  ['ko', ko],
  ['en', en],
] as const)('withdrawalFailure (%s)', (_locale, dict) => {
  const { run } = dict.account.withdrawal;

  it('탈퇴했을 수 있는 실패는 계정 종류와 상관없이 결과를 모른다', () => {
    for (const passwordEnabled of [true, false]) {
      for (const cause of [
        new Error('boom'),
        new DOMException('aborted', 'AbortError'),
        failure('network', null),
        failure('invalidResponse', 200),
        failure('invalidResponse', 400),
        failure('unauthorized', 401, 'AUTH_011'),
        failure('notFound', 404, 'AUTH_003'),
        failure('server', 500, 'AUTH_075'),
        failure('server', 500, 'COMMON_000'),
        failure('unknownOutcome', 504),
        failure('unavailable', 503, 'AUTH_013'),
        failure('unavailable', 503, 'BFF_002'),
        failure('unavailable', 503, 'FUTURE_CODE'),
      ]) {
        expect(withdrawalFailure(cause, passwordEnabled, dict)).toEqual({ kind: 'unknown' });
      }
    }
  });

  it.each([
    [409, 'AUTH_072', 'blocked'],
    [409, 'AUTH_004', 'accountChanged'],
    [503, 'AUTH_071', 'disabled'],
  ] as const)('%i %s 는 %s', (status, code, kind) => {
    expect(withdrawalFailure(failure('conflict', status, code), true, dict)).toEqual({ kind });
  });

  it('비밀번호 오류는 비밀번호 칸에 보이고, 계정 종류와 맞지 않는 거절은 종류를 다시 읽게 한다', () => {
    const wrong = failure('server', 400, 'AUTH_058');
    const long = new ApiError('validation', 400, 'COMMON_004', SERVER_TEXT, [
      { code: 'AUTH_105', field: 'currentPassword', message: SERVER_TEXT },
    ]);
    const old = failure('server', 400, 'AUTH_073');
    expect(withdrawalFailure(wrong, true, dict)).toEqual({
      kind: 'error',
      field: true,
      message: run.errors.AUTH_058,
    });
    expect(withdrawalFailure(long, true, dict)).toEqual({
      kind: 'error',
      field: true,
      message: run.errors.AUTH_105,
    });
    expect(withdrawalFailure(old, false, dict)).toEqual({ kind: 'relogin' });
    expect(withdrawalFailure(wrong, false, dict)).toEqual({ kind: 'accountChanged' });
    expect(withdrawalFailure(old, true, dict)).toEqual({ kind: 'accountChanged' });
  });

  it.each([true, false])(
    'BFF_008 은 계정이 바뀐 것이다 (passwordEnabled %s)',
    (passwordEnabled) => {
      const changed = failure('conflict', 409, 'BFF_008');
      expect(withdrawalFailure(changed, passwordEnabled, dict)).toEqual({ kind: 'sessionChanged' });
    },
  );

  it('바뀐 것이 없는 실패는 코드별 문구로 남고 서버 문구를 쓰지 않는다', () => {
    const messages = (
      [
        ['conflict', 409, 'AUTH_074', run.errors.AUTH_074],
        ['unavailable', 503, 'AUTH_060', run.errors.AUTH_060],
        ['unavailable', 503, 'AUTH_065', run.errors.AUTH_065],
        ['forbidden', 403, 'SECURITY_005', run.failed],
        ['server', 400, 'FUTURE_CODE', run.failed],
      ] as const
    ).map(([kind, status, code, message]) => {
      const result = withdrawalFailure(failure(kind, status, code), true, dict);
      expect(result).toEqual({ kind: 'error', field: false, message });
      return message;
    });
    expect(new Set(messages).size).toBe(4);
  });

  it('요청 제한은 남은 시간을 붙인 공용 문구다', () => {
    const limited = new ApiError('rateLimited', 429, 'AUTH_059', SERVER_TEXT, [], 120);
    const result = withdrawalFailure(limited, true, dict);
    expect(result).toMatchObject({ kind: 'error', field: false });
    expect(JSON.stringify(result)).toContain(dict.auth.rateLimit.reasons.AUTH_059);
    expect(JSON.stringify(result)).not.toContain(SERVER_TEXT);
  });

  it('정해지지 않은 것을 약속하지 않는다', () => {
    const { complete } = dict.account.withdrawal;
    const copy = JSON.stringify([run, complete]);
    expect(copy).not.toMatch(
      /보관|보존|모든 (회원 )?정보|완전히|메일을|메일로|\d+ ?(일|분|시간|년)|연결 기록/,
    );
    expect(copy).not.toMatch(
      /retain|retention|all (of )?your|everything|permanent|confirmation email|we will email|\d+ (day|minute|hour|year)/i,
    );
    // 제공자 쪽 목록에는 남는다고 알린다
    expect(run.providerWarning).toMatch(/지워지지 않습니다|does not remove/);
  });
});
