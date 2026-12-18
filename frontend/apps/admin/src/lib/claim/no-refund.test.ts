import { ApiError } from '@cf/api-client';
import { beforeEach, describe, expect, it } from 'vitest';
import { CANCELLATION_REJECT_ALREADY_REFUNDED } from './decision';
import {
  NO_REFUND_CHECK_UNAVAILABLE,
  NO_REFUND_DISABLED,
  NO_REFUND_MEMO_INVALID_CHARACTER,
  NO_REFUND_MEMO_MAX,
  NO_REFUND_MEMO_REQUIRED,
  NO_REFUND_MEMO_TOO_LONG,
  NO_REFUND_SESSION_EXPIRED,
  NO_REFUND_UNKNOWN,
  clearSentNoRefundMemo,
  noRefundBody,
  noRefundFailure,
  noRefundMemoError,
  readSentNoRefundMemo,
  saveSentNoRefundMemo,
  showsNoRefundConfirmation,
} from './no-refund';
import type { ClaimDetail } from './types';

const apiError = (
  kind: ConstructorParameters<typeof ApiError>[0],
  status: number | null,
  code: string | null,
  message: string | null = null,
) => new ApiError(kind, status, code, message, []);

const claim = (overrides: { type?: string; cancellationRejectable?: boolean } = {}) =>
  ({
    claimId: '7',
    orderId: '2',
    type: { code: overrides.type ?? 'CANCELLATION', name: '', description: '' },
    status: { code: 'REFUND_FAILED', name: '환불 실패', description: '' },
    expectedRefund: null,
    requestedAt: '2026-11-01T00:00:00Z',
    items: [],
    recovery: {
      situation: { code: 'REFUND_REJECTED', name: '환불 거절', description: '' },
      nextAutomaticAttemptAt: null,
      retryable: false,
      refundConfirmable: false,
      completable: false,
      cancellationRejectable: overrides.cancellationRejectable ?? true,
      lastDecision: null,
      version: 3,
    },
    returnApproval: null,
    returnDecision: null,
  }) satisfies ClaimDetail;

describe('noRefundMemoError', () => {
  it('공백만 · 200자 초과 · 금지 문자를 미리 막는다', () => {
    expect(noRefundMemoError('')).toBe(NO_REFUND_MEMO_REQUIRED);
    expect(noRefundMemoError(' \u3000 ')).toBe(NO_REFUND_MEMO_REQUIRED);
    expect(noRefundMemoError('가'.repeat(NO_REFUND_MEMO_MAX))).toBeNull();
    expect(noRefundMemoError('가'.repeat(NO_REFUND_MEMO_MAX + 1))).toBe(NO_REFUND_MEMO_TOO_LONG);
    expect(noRefundMemoError('확인\n완료')).toBe(NO_REFUND_MEMO_INVALID_CHARACTER);
    expect(noRefundMemoError('확인\u200b완료')).toBe(NO_REFUND_MEMO_INVALID_CHARACTER);
  });

  it('다듬지 않고 원문으로 본다 — 앞뒤 공백도 길이에 들고 앞뒤 제어 문자도 막는다', () => {
    expect(noRefundMemoError(` ${'가'.repeat(NO_REFUND_MEMO_MAX)}`)).toBe(NO_REFUND_MEMO_TOO_LONG);
    expect(noRefundMemoError('확인 완료\n')).toBe(NO_REFUND_MEMO_INVALID_CHARACTER);
  });
});

describe('noRefundBody', () => {
  it('메모를 그대로 싣고 출처 · 확인은 고정이며 실행자 칸이 없다', () => {
    expect(noRefundBody(3, '  메모  ')).toEqual({
      expectedVersion: 3,
      reason: '  메모  ',
      evidenceSource: 'PG_CONSOLE',
      irreversibleAcknowledged: true,
    });
  });
});

describe('showsNoRefundConfirmation', () => {
  beforeEach(() => clearSentNoRefundMemo('7'));

  it('078 을 받았거나 보낸 메모가 남은 거절 가능 취소에서 대표에게만 보인다', () => {
    expect(showsNoRefundConfirmation(claim(), true, false)).toBe(false);
    expect(showsNoRefundConfirmation(claim(), true, true)).toBe(true);
    expect(showsNoRefundConfirmation(claim(), null, true)).toBe(true);
    expect(showsNoRefundConfirmation(claim(), false, true)).toBe(false);
    expect(showsNoRefundConfirmation(claim({ cancellationRejectable: false }), true, true)).toBe(
      false,
    );
    expect(showsNoRefundConfirmation(claim({ type: 'RETURN' }), true, true)).toBe(false);

    saveSentNoRefundMemo('7', '메모');
    expect(showsNoRefundConfirmation(claim(), true, false)).toBe(true);
  });

  it('저장소가 없어도(서버 · 차단) 메모리에 메모를 남긴다', () => {
    saveSentNoRefundMemo('7', ' 메모 ');
    expect(readSentNoRefundMemo('7')).toBe(' 메모 ');
    clearSentNoRefundMemo('7');
    expect(readSentNoRefundMemo('7')).toBeNull();
  });

  it('남은 메모를 다른 메모로 덮지 않는다 — 처음 결과를 모른 메모가 남는다', () => {
    saveSentNoRefundMemo('7', '처음 메모');
    saveSentNoRefundMemo('7', '다른 메모');
    expect(readSentNoRefundMemo('7')).toBe('처음 메모');
  });
});

describe('noRefundFailure', () => {
  it('401 은 폼 오류(메모 유지), 403 은 권한 안내다', () => {
    expect(noRefundFailure(apiError('unauthorized', 401, null))).toEqual({
      kind: 'form',
      message: NO_REFUND_SESSION_EXPIRED,
      keepMemo: false,
    });
    expect(noRefundFailure(apiError('forbidden', 403, 'SECURITY_005'))).toEqual({
      kind: 'access',
    });
  });

  it.each(['ORDER_170', 'ORDER_148', 'ORDER_151'])('%s 는 메모 칸에 서버 문구로 붙인다', (code) => {
    expect(noRefundFailure(apiError('validation', 400, code, '서버 문구'))).toEqual({
      kind: 'memo',
      message: '서버 문구',
    });
  });

  it('179 는 확인 칸, 178 은 폼 오류다', () => {
    expect(noRefundFailure(apiError('validation', 400, 'ORDER_179', '확인'))).toEqual({
      kind: 'acknowledge',
      message: '확인',
    });
    expect(noRefundFailure(apiError('validation', 400, 'ORDER_178', '출처'))).toEqual({
      kind: 'form',
      message: '출처',
      keepMemo: false,
    });
  });

  it('080 은 같은 메모로 다시 하라고 하고 메모를 남긴다, 081 · 079 는 다시 읽지 않는다', () => {
    expect(noRefundFailure(apiError('unavailable', 503, 'ORDER_080', '원문'))).toEqual({
      kind: 'form',
      message: NO_REFUND_CHECK_UNAVAILABLE,
      keepMemo: true,
    });
    expect(noRefundFailure(apiError('unavailable', 503, 'ORDER_081', '원문'))).toEqual({
      kind: 'form',
      message: NO_REFUND_DISABLED,
      keepMemo: false,
    });
    expect(noRefundFailure(apiError('conflict', 409, 'ORDER_079', '서버 안내 그대로'))).toEqual({
      kind: 'form',
      message: '서버 안내 그대로',
      keepMemo: false,
    });
  });

  it('052 는 기존 이미 환불 안내를 두고 폼을 닫는다', () => {
    expect(noRefundFailure(apiError('conflict', 409, 'ORDER_052', '원문'))).toEqual({
      kind: 'notice',
      message: CANCELLATION_REJECT_ALREADY_REFUNDED,
      reload: false,
      keepMemo: false,
      close: true,
    });
  });

  it.each([
    apiError('conflict', 409, 'ORDER_037', '원문'),
    apiError('server', 500, 'COMMON_500', '원문'),
    apiError('unknownOutcome', 504, null),
    apiError('network', null, null),
    apiError('unavailable', 503, null),
    new Error('boom'),
  ])('결과를 모르는 실패는 다시 읽고 메모를 남긴다', (cause) => {
    expect(noRefundFailure(cause)).toEqual({
      kind: 'notice',
      message: NO_REFUND_UNKNOWN,
      reload: true,
      keepMemo: true,
    });
  });

  it.each([
    ['ORDER_041', 409, 'conflict'],
    ['ORDER_169', 400, 'validation'],
    ['ORDER_166', 400, 'validation'],
    ['ORDER_032', 404, 'notFound'],
  ] as const)('%s 는 서버 문구를 두고 다시 읽는다', (code, status, kind) => {
    expect(noRefundFailure(apiError(kind, status, code, '서버 문구'))).toEqual({
      kind: 'notice',
      message: '서버 문구',
      reload: true,
      keepMemo: false,
    });
  });
});
