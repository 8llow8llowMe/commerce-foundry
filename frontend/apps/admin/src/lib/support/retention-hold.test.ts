import { ApiError, type ApiErrorKind } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import {
  CONVERSATION_SESSION_CHANGED,
  isConversationDetailRead,
  isConversationMutation,
} from './conversations';
import {
  confirmsHoldWrite,
  holdReadFailure,
  holdWritePath,
  parseRetentionHolds,
  retentionHoldFailure,
  retentionHoldsPath,
} from './retention-hold';

const ID = '1234567890123456789';
const reason = (code: string, name = '서버 이름') => ({ code, name, description: '서버 설명' });
const active = {
  holdId: '92',
  reason: reason('CUSTOMER_DISPUTE'),
  placedByMemberId: '100',
  placedAt: '2026-12-30T03:00:00Z',
  release: null,
};
const released = {
  ...active,
  holdId: '90',
  release: {
    reason: reason('PLACED_BY_MISTAKE'),
    releasedByMemberId: '200',
    releasedAt: '2026-12-29T03:00:00.123456Z',
  },
};
const body = {
  conversationId: ID,
  contentErased: false,
  activeHold: active,
  holds: [active, released],
};
const error = (
  kind: ApiErrorKind,
  status: number | null,
  code: string | null = null,
  retryAfterSec: number | null = null,
) => new ApiError(kind, status, code, '서버 문구', [], retryAfterSec);

describe('보류 경로', () => {
  it('상담 · 보류 아이디로 조회 · 걸기 · 풀기 경로를 만들고 BFF 가 계정 대조 대상으로 고른다', () => {
    const base = `/api/v1/admin/support/conversations/${ID}/retention-holds`;
    const place = holdWritePath(ID, { action: 'place', reason: 'CUSTOMER_DISPUTE' });
    const release = holdWritePath(ID, {
      action: 'release',
      holdId: '92',
      reason: 'REASON_ENDED',
    });
    expect(retentionHoldsPath(ID)).toBe(base);
    expect(place).toBe(base);
    expect(release).toBe(`${base}/92/release`);
    expect(isConversationMutation('POST', place)).toBe(true);
    expect(isConversationMutation('POST', release)).toBe(true);
    expect(isConversationDetailRead('GET', base)).toBe(true);
  });
});

describe('보류 응답', () => {
  it('걸린 보류와 전체 이력을 순서대로 읽는다', () => {
    expect(parseRetentionHolds(body, ID)).toEqual({
      contentErased: false,
      activeHold: active,
      holds: [active, released],
    });
    expect(
      parseRetentionHolds({ ...body, contentErased: true, activeHold: null, holds: [] }, ID),
    ).toEqual({ contentErased: true, activeHold: null, holds: [] });
  });

  it('모르는 사유 코드도 서버 이름과 함께 받는다', () => {
    const unknown = { ...active, reason: reason('NEW_REASON', '새 사유') };
    expect(
      parseRetentionHolds({ ...body, activeHold: unknown, holds: [unknown] }, ID)?.activeHold
        ?.reason.name,
    ).toBe('새 사유');
  });

  it.each([
    ['빈 응답', null],
    ['다른 상담', { ...body, conversationId: '1' }],
    ['삭제 여부 없음', { ...body, contentErased: undefined }],
    ['걸린 보류 칸 없음', { ...body, activeHold: undefined }],
    ['이력 없음', { ...body, holds: undefined }],
    ['숫자 아이디', { ...body, activeHold: null, holds: [{ ...released, holdId: 90 }] }],
    [
      '사유 이름 없음',
      { ...body, activeHold: null, holds: [{ ...released, reason: reason('A', ' ') }] },
    ],
    [
      'UTC 가 아닌 시각',
      { ...body, activeHold: null, holds: [{ ...released, placedAt: '2026-12-30' }] },
    ],
    ['해제 칸 없음', { ...body, activeHold: null, holds: [{ ...released, release: undefined }] }],
    [
      '해제한 사람 없음',
      {
        ...body,
        activeHold: null,
        holds: [{ ...released, release: { ...released.release, releasedByMemberId: null } }],
      },
    ],
    ['이력에는 걸려 있는데 걸린 보류가 null', { ...body, activeHold: null }],
    ['걸린 보류가 이력에 없음', { ...body, holds: [released] }],
    ['걸린 보류와 이력의 아이디가 다름', { ...body, activeHold: { ...active, holdId: '93' } }],
    ['걸린 보류가 이미 풀림', { ...body, activeHold: released, holds: [released] }],
  ])('%s 이면 버린다', (_, value) => {
    expect(parseRetentionHolds(value, ID)).toBeNull();
  });

  it('응답이 보낸 사유 · 보류의 결과일 때만 성공으로 본다', () => {
    const holds = parseRetentionHolds(body, ID)!;
    expect(confirmsHoldWrite(holds, { action: 'place', reason: 'CUSTOMER_DISPUTE' })).toBe(true);
    expect(confirmsHoldWrite(holds, { action: 'place', reason: 'LEGAL_REQUEST' })).toBe(false);
    const release = { action: 'release', reason: 'PLACED_BY_MISTAKE' } as const;
    expect(confirmsHoldWrite(holds, { ...release, holdId: '90' })).toBe(true);
    expect(confirmsHoldWrite(holds, { ...release, holdId: '92' })).toBe(false);
    expect(confirmsHoldWrite(holds, { ...release, holdId: '90', reason: 'REASON_ENDED' })).toBe(
      false,
    );
  });
});

describe('보류 조회 실패', () => {
  it.each([
    [
      '계정 전환',
      error('unauthorized', 401, CONVERSATION_SESSION_CHANGED),
      { kind: 'unauthorized', sessionChanged: true },
    ],
    [
      '세션 만료',
      error('unauthorized', 401, 'SECURITY_001'),
      { kind: 'unauthorized', sessionChanged: false },
    ],
    ['상담 없음', error('notFound', 404, 'SUPPORT_010'), { kind: 'missing' }],
    ['경로 없음', error('notFound', 404, 'COMMON_001'), { kind: 'failed' }],
    ['권한 없음', error('forbidden', 403, 'SECURITY_005'), { kind: 'forbidden' }],
    [
      '요청 제한',
      error('rateLimited', 429, 'GATEWAY_006', 7),
      { kind: 'rateLimited', retryAfterSec: 7 },
    ],
    ['DDL 적용 전', error('server', 500, 'COMMON_000'), { kind: 'failed' }],
    ['연결 끊김', error('network', null), { kind: 'failed' }],
    ['그 밖의 예외', new TypeError('fixture'), { kind: 'failed' }],
  ])('%s', (_, cause, expected) => {
    expect(holdReadFailure(cause)).toEqual(expected);
  });
});

describe('보류 걸기 · 풀기 실패', () => {
  it('409 SUPPORT_032 는 동작마다 다른 문구로 다시 읽게 한다', () => {
    const cause = error('conflict', 409, 'SUPPORT_032');
    expect(retentionHoldFailure('place', cause)).toMatchObject({
      kind: 'stale',
      message: expect.stringContaining('이미 다른 사유로 보류되어 있습니다'),
    });
    expect(retentionHoldFailure('release', cause)).toMatchObject({
      kind: 'stale',
      message: expect.stringContaining('이미 다른 사유로 풀린 보류입니다'),
    });
  });

  it.each([
    ['겹친 처리', error('conflict', 409, 'SUPPORT_012'), 'rejected', '다른 처리와 겹쳐'],
    ['낙관 충돌', error('conflict', 409, 'SUPPORT_013'), 'stale', '그사이 상담이 바뀌어'],
    [
      '다른 상담의 보류',
      error('notFound', 404, 'SUPPORT_033'),
      'stale',
      '이 상담의 보류가 아닙니다',
    ],
    ['보류 사유 오류', error('validation', 400, 'SUPPORT_135'), 'field', '사유를 다시 선택'],
    ['해제 사유 오류', error('server', 400, 'SUPPORT_136'), 'field', '사유를 다시 선택'],
    ['그 밖의 400', error('validation', 400, 'SUPPORT_116'), 'rejected', '서버 문구'],
    ['그 밖의 404', error('notFound', 404, 'COMMON_001'), 'rejected', '서버 문구'],
    ['요청 제한', error('rateLimited', 429, 'GATEWAY_006', 7), 'rateLimited', '요청이 많습니다'],
    ['DDL 적용 전', error('server', 500, 'COMMON_000'), 'unknown', '결과를 확인하지 못했습니다'],
    [
      '응답 시간 초과',
      error('unknownOutcome', 504, 'GATEWAY_004'),
      'unknown',
      '결과를 확인하지 못했습니다',
    ],
    ['연결 끊김', error('network', null), 'unknown', '결과를 확인하지 못했습니다'],
    ['봉투가 아닌 4xx', error('invalidResponse', 413), 'unknown', '결과를 확인하지 못했습니다'],
    ['그 밖의 예외', new TypeError('fixture'), 'unknown', '결과를 확인하지 못했습니다'],
  ])('%s', (_, cause, kind, message) => {
    expect(retentionHoldFailure('place', cause)).toMatchObject({
      kind,
      message: expect.stringContaining(message),
    });
  });

  it('권한 · 세션 · 상담 없음은 화면이 정한 처리로 넘긴다', () => {
    expect(retentionHoldFailure('place', error('forbidden', 403))).toEqual({ kind: 'forbidden' });
    expect(retentionHoldFailure('place', error('notFound', 404, 'SUPPORT_010'))).toEqual({
      kind: 'missing',
    });
    expect(
      retentionHoldFailure('place', error('unauthorized', 401, CONVERSATION_SESSION_CHANGED)),
    ).toEqual({ kind: 'unauthorized', sessionChanged: true });
    expect(retentionHoldFailure('place', error('unauthorized', 401))).toEqual({
      kind: 'unauthorized',
      sessionChanged: false,
    });
  });
});
