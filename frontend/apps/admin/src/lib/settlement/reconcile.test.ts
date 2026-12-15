import { ApiError } from '@cf/api-client';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import {
  currentLatestDate,
  expectedJobCount,
  isReconcileReceipt,
  jobsToTrack,
  RECONCILE_DISABLED,
  RECONCILE_ENGINE_FAILED,
  RECONCILE_INVALID_PERIOD,
  RECONCILE_OVERLAPPED,
  RECONCILE_PERIOD_FUTURE,
  RECONCILE_PERIOD_INVERTED,
  RECONCILE_PERIOD_MISSING,
  RECONCILE_RATE_LIMITED,
  RECONCILE_REFRESH,
  RECONCILE_SESSION_EXPIRED,
  RECONCILE_UNKNOWN,
  reconcileBounds,
  reconcileFailure,
  reconcilePeriodError,
  reconcileTooOldText,
  requestSettlementReconcile,
  SETTLEMENT_RECONCILE_PATH,
} from './reconcile';

/** 한국 시간 오늘이 2026-12-15 인 날의 어제 */
const latestDate = '2026-12-14';
/** 한국 시간 2026-12-15 오전 9시 */
const now = new Date('2026-12-15T00:00:00Z');
const period = { from: '2026-12-01', to: '2026-12-14' };
const receipt = {
  jobs: [
    { jobId: '9007199254740993', from: '2026-12-08', to: '2026-12-14' },
    { jobId: '41', from: '2026-12-01', to: '2026-12-07' },
  ],
  dayCount: 14,
};

describe('재대사 기간 확인', () => {
  it('지금 시각의 한국 시간 어제를 구한다', () => {
    expect(currentLatestDate(now)).toBe(latestDate);
    expect(currentLatestDate(new Date('2026-12-15T14:59:59Z'))).toBe(latestDate);
    expect(currentLatestDate(new Date('2026-12-15T15:00:00Z'))).toBe('2026-12-15');
  });

  it('오늘 − 90일부터 어제까지 고를 수 있다', () => {
    expect(reconcileBounds(latestDate)).toEqual({ earliest: '2026-09-16', latest: '2026-12-14' });
    expect(reconcilePeriodError({ from: '2026-09-16', to: '2026-12-14' }, latestDate)).toBeNull();
    expect(reconcilePeriodError({ from: '2026-12-14', to: '2026-12-14' }, latestDate)).toBeNull();
  });

  it.each([
    [{ from: '', to: '2026-12-14' }, RECONCILE_PERIOD_MISSING, ['from']],
    [{ from: '2026-02-30', to: '' }, RECONCILE_PERIOD_MISSING, ['from', 'to']],
    [{ from: '2026-12-10', to: '2026-12-09' }, RECONCILE_PERIOD_INVERTED, ['from', 'to']],
    [{ from: '2026-12-10', to: '2026-12-15' }, RECONCILE_PERIOD_FUTURE, ['to']],
    [{ from: '2026-09-15', to: '2026-12-14' }, reconcileTooOldText('2026-09-16'), ['from']],
  ])('보내지 않을 기간을 미리 막고 오류 칸을 알린다 (%o)', (value, message, fields) => {
    expect(reconcilePeriodError(value, latestDate)).toEqual({ message, fields });
  });

  it('7일 묶음 수를 예상한다', () => {
    expect(expectedJobCount({ from: '2026-12-14', to: '2026-12-14' })).toBe(1);
    expect(expectedJobCount({ from: '2026-12-08', to: '2026-12-14' })).toBe(1);
    expect(expectedJobCount({ from: '2026-12-07', to: '2026-12-14' })).toBe(2);
    expect(expectedJobCount({ from: '2026-09-16', to: '2026-12-14' })).toBe(13);
  });
});

describe('재대사 접수 응답 확인', () => {
  it('요청 기간 안의 작업과 같은 일수를 받는다', () => {
    expect(isReconcileReceipt(receipt, period)).toBe(true);
  });

  it.each([
    ['본문 없음', null],
    ['작업 없음', { ...receipt, jobs: [] }],
    ['작업 목록 아님', { ...receipt, jobs: 'x' }],
    ['숫자 아이디', { ...receipt, jobs: [{ ...receipt.jobs[0], jobId: 41 }] }],
    ['0 아이디', { ...receipt, jobs: [{ ...receipt.jobs[0], jobId: '0' }] }],
    ['Long 범위 밖', { ...receipt, jobs: [{ ...receipt.jobs[0], jobId: '9223372036854775808' }] }],
    ['없는 날짜', { ...receipt, jobs: [{ ...receipt.jobs[0], to: '2026-02-30' }] }],
    ['순서 뒤집힘', { ...receipt, jobs: [{ jobId: '1', from: '2026-12-10', to: '2026-12-09' }] }],
    ['기간 밖', { ...receipt, jobs: [{ jobId: '1', from: '2026-11-30', to: '2026-12-06' }] }],
    ['일수 다름', { ...receipt, dayCount: 13 }],
    ['일수 소수', { ...receipt, dayCount: 14.5 }],
    ['일수 문자열', { ...receipt, dayCount: '14' }],
  ])('모양이 다르면 받지 않는다 (%s)', (_, value) => {
    expect(isReconcileReceipt(value, period)).toBe(false);
  });

  it('상단 바에는 최신 묶음부터 일부만 더한다', () => {
    const many = {
      dayCount: 28,
      jobs: ['4', '3', '2', '1'].map((jobId) => ({ jobId, from: '2026-12-01', to: '2026-12-07' })),
    };
    expect(jobsToTrack(many)).toEqual(['4', '3', '2']);
  });
});

describe('재대사 요청', () => {
  const fetchMock = vi.fn<typeof fetch>();
  afterEach(() => {
    fetchMock.mockReset();
    vi.unstubAllGlobals();
  });
  const envelope = (dataBody: unknown, status: number) =>
    Response.json({ dataHeader: { success: true }, dataBody }, { status });

  it('작업을 종료일 내림차순으로 정렬해 돌려준다', async () => {
    vi.stubGlobal('fetch', fetchMock);
    fetchMock.mockResolvedValueOnce(
      envelope({ ...receipt, jobs: [receipt.jobs[1], receipt.jobs[0]] }, 202),
    );
    await expect(requestSettlementReconcile(period)).resolves.toEqual(receipt);
  });

  it('기간만 실어 POST 하고 202 접수를 돌려준다', async () => {
    vi.stubGlobal('fetch', fetchMock);
    fetchMock.mockResolvedValueOnce(envelope(receipt, 202));
    await expect(requestSettlementReconcile(period)).resolves.toEqual(receipt);
    const [path, init] = fetchMock.mock.calls[0]!;
    expect(path).toBe(SETTLEMENT_RECONCILE_PATH);
    expect(init?.method).toBe('POST');
    expect(init?.body).toBe(JSON.stringify(period));
    expect(new Headers(init?.headers).has('idempotency-key')).toBe(false);
  });

  it.each([
    ['202 가 아닌 성공', envelope(receipt, 200)],
    ['모양이 다른 202', envelope({ ...receipt, dayCount: 1 }, 202)],
  ])('%s 는 접수 여부 불명이다', async (_, response) => {
    vi.stubGlobal('fetch', fetchMock);
    fetchMock.mockResolvedValueOnce(response);
    const cause = await requestSettlementReconcile(period).catch((error: unknown) => error);
    expect(cause).toBeInstanceOf(ApiError);
    expect(reconcileFailure(cause, now)).toEqual({
      kind: 'unknown',
      message: RECONCILE_UNKNOWN,
    });
  });
});

describe('재대사 요청 실패 분류', () => {
  const fail = (kind: ConstructorParameters<typeof ApiError>[0], status: number, code?: string) =>
    new ApiError(kind, status, code ?? null, '합성 서버 문구');

  it.each([
    ['SETTLEMENT_RECONCILE_100', RECONCILE_INVALID_PERIOD],
    ['SETTLEMENT_RECONCILE_101', RECONCILE_PERIOD_MISSING],
    ['SETTLEMENT_RECONCILE_102', RECONCILE_PERIOD_MISSING],
    ['SETTLEMENT_RECONCILE_103', RECONCILE_PERIOD_INVERTED],
    ['SETTLEMENT_RECONCILE_104', RECONCILE_PERIOD_FUTURE],
    ['PAYMENT_100', RECONCILE_INVALID_PERIOD],
  ])('400 %s 는 기간을 두고 고치게 한다', (code, message) => {
    expect(reconcileFailure(fail('validation', 400, code), now)).toEqual({
      kind: 'retry',
      message,
    });
  });

  it('시작일 하한 400 은 실패 시점의 오늘로 날짜를 다시 계산하고 새로 고침을 안내한다', () => {
    const cause = fail('validation', 400, 'SETTLEMENT_RECONCILE_105');
    expect(reconcileFailure(cause, now).message).toBe(
      `${reconcileTooOldText('2026-09-16')} ${RECONCILE_REFRESH}`,
    );
    // 화면을 그린 다음 날 실패했다 — 하한도 하루 뒤다
    expect(reconcileFailure(cause, new Date('2026-12-16T00:00:00Z')).message).toBe(
      `${reconcileTooOldText('2026-09-17')} ${RECONCILE_REFRESH}`,
    );
  });

  it('서버가 등록하지 않은 실패와 다시 눌러도 같은 실패, 결과 모름을 나눈다', () => {
    expect(reconcileFailure(fail('unauthorized', 401), now)).toEqual({
      kind: 'retry',
      message: RECONCILE_SESSION_EXPIRED,
    });
    expect(reconcileFailure(fail('forbidden', 403, 'SECURITY_005'), now)).toEqual({
      kind: 'blocked',
      message: FORBIDDEN_INLINE,
    });
    expect(reconcileFailure(fail('server', 409, 'SETTLEMENT_RECONCILE_001'), now)).toEqual({
      kind: 'blocked',
      message: RECONCILE_DISABLED,
    });
    expect(reconcileFailure(fail('server', 409, 'SETTLEMENT_RECONCILE_002'), now)).toEqual({
      kind: 'retry',
      message: RECONCILE_OVERLAPPED,
    });
    expect(reconcileFailure(fail('unavailable', 503, 'SETTLEMENT_RECONCILE_501'), now)).toEqual({
      kind: 'retry',
      message: RECONCILE_ENGINE_FAILED,
    });
    expect(reconcileFailure(fail('rateLimited', 429, 'GATEWAY_006'), now)).toEqual({
      kind: 'retry',
      message: RECONCILE_RATE_LIMITED,
    });
    for (const cause of [
      fail('unavailable', 503, 'BFF_002'),
      fail('unknownOutcome', 504),
      fail('server', 500, 'COMMON_500'),
      fail('conflict', 409),
      new ApiError('network', null, null, null),
      new TypeError('합성'),
    ])
      expect(reconcileFailure(cause, now)).toEqual({
        kind: 'unknown',
        message: RECONCILE_UNKNOWN,
      });
  });
});
