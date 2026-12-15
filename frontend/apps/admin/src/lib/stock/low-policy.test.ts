import { ApiError } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import { SAVE_FAILED, SESSION_EXPIRED_ON_SAVE } from '@/lib/api-errors';
import {
  emptyLowStockPolicy,
  lowStockPolicyFailure,
  lowStockPolicyForm,
  lowStockPolicyPath,
  lowStockPolicyRequest,
  parseLowStockPolicy,
  POLICY_SAVED,
  POLICY_SAVED_WITH_VELOCITY,
  policySavedNotice,
  THRESHOLD_INVALID,
  THRESHOLD_REQUIRED,
  thresholdText,
  velocityText,
  type LowStockPolicy,
} from './low-policy';

const policy = (patch: Partial<LowStockPolicy> = {}): LowStockPolicy => ({
  skuId: '11',
  enabled: true,
  thresholdQuantity: 5,
  velocityThresholdEnabled: true,
  updatedAt: '2026-12-01T00:00:00Z',
  ...patch,
});

const apiError = (
  kind: ConstructorParameters<typeof ApiError>[0],
  status: number | null,
  code: string | null,
  fieldErrors: { code: string; field: string; message: string }[] = [],
) => new ApiError(kind, status, code, '서버 원문 message', fieldErrors);

describe('품절 임박 기준 경로 · 응답', () => {
  it('SKU 아이디를 경로에 넣는다', () => {
    expect(lowStockPolicyPath('11')).toBe('/api/v1/admin/stocks/11/low-stock-policy');
  });

  it('정상 응답과 미설정 응답을 받는다', () => {
    expect(parseLowStockPolicy(policy(), '11')).toEqual(policy());
    expect(parseLowStockPolicy(emptyLowStockPolicy('11'), '11')).toEqual(emptyLowStockPolicy('11'));
  });

  it('판매 속도 칸이 없거나 null 인 이전 응답은 꺼짐으로 본다', () => {
    const legacy: Record<string, unknown> = { ...policy() };
    delete legacy.velocityThresholdEnabled;
    expect(parseLowStockPolicy(legacy, '11')?.velocityThresholdEnabled).toBe(false);
    expect(
      parseLowStockPolicy({ ...policy(), velocityThresholdEnabled: null }, '11')
        ?.velocityThresholdEnabled,
    ).toBe(false);
  });

  it('요청한 옵션이 아닌 응답은 받지 않는다', () => {
    expect(parseLowStockPolicy(policy({ skuId: '12' }), '11')).toBeNull();
  });

  it.each([
    ['null', null],
    ['아이디 숫자', { ...policy(), skuId: 11 }],
    ['기준 음수', { ...policy(), thresholdQuantity: -1 }],
    ['기준 문자열', { ...policy(), thresholdQuantity: '5' }],
    ['사용 여부 누락', { ...policy(), enabled: undefined }],
    ['판매 속도 문자열', { ...policy(), velocityThresholdEnabled: 'true' }],
    ['수정 시각 숫자', { ...policy(), updatedAt: 1 }],
    ['사용 중인데 기준 없음', { ...policy(), enabled: true, thresholdQuantity: null }],
    ['미사용인데 기준 있음', { ...policy(), enabled: false, thresholdQuantity: 5 }],
  ])('모양이 다르거나 앞뒤가 맞지 않으면 null (%s)', (_name, value) => {
    expect(parseLowStockPolicy(value, '11')).toBeNull();
  });
});

describe('품절 임박 기준 폼', () => {
  it('정책 응답의 고정 기준과 판매 속도 여부로 채운다', () => {
    expect(lowStockPolicyForm(policy())).toEqual({
      thresholdQuantity: '5',
      velocityThresholdEnabled: true,
    });
    expect(lowStockPolicyForm(emptyLowStockPolicy('11'))).toEqual({
      thresholdQuantity: '',
      velocityThresholdEnabled: false,
    });
  });

  it('저장 요청에 판매 속도 여부를 늘 명시한다', () => {
    expect(
      lowStockPolicyRequest({ thresholdQuantity: ' 0 ', velocityThresholdEnabled: false }),
    ).toEqual({ ok: true, request: { thresholdQuantity: 0, velocityThresholdEnabled: false } });
    expect(
      lowStockPolicyRequest({ thresholdQuantity: '12', velocityThresholdEnabled: true }),
    ).toEqual({ ok: true, request: { thresholdQuantity: 12, velocityThresholdEnabled: true } });
  });

  it('비었거나 0 이상 정수가 아니면 칸 오류다', () => {
    expect(
      lowStockPolicyRequest({ thresholdQuantity: ' ', velocityThresholdEnabled: true }),
    ).toEqual({ ok: false, errors: { thresholdQuantity: [THRESHOLD_REQUIRED] } });
    for (const bad of ['-1', '1.5', 'x', '1e3', '1234567890123456']) {
      expect(
        lowStockPolicyRequest({ thresholdQuantity: bad, velocityThresholdEnabled: false }),
      ).toEqual({ ok: false, errors: { thresholdQuantity: [THRESHOLD_INVALID] } });
    }
  });

  it('판매 속도를 이번에 새로 켤 때만 반영까지 시간이 걸린다고 알린다', () => {
    const on = { thresholdQuantity: 1, velocityThresholdEnabled: true };
    const off = { thresholdQuantity: 1, velocityThresholdEnabled: false };
    expect(policySavedNotice(on, { velocityThresholdEnabled: false })).toBe(
      POLICY_SAVED_WITH_VELOCITY,
    );
    expect(policySavedNotice(on, { velocityThresholdEnabled: true })).toBe(POLICY_SAVED);
    expect(policySavedNotice(off, { velocityThresholdEnabled: true })).toBe(POLICY_SAVED);
    expect(policySavedNotice(off, { velocityThresholdEnabled: false })).toBe(POLICY_SAVED);
  });

  it('읽기 전용 표시', () => {
    expect(thresholdText(policy({ thresholdQuantity: 1200 }))).toBe('1,200개');
    expect(thresholdText(emptyLowStockPolicy('1'))).toBe('정하지 않음');
    expect(velocityText(policy())).toBe('켜짐');
    expect(velocityText(policy({ velocityThresholdEnabled: false }))).toBe('꺼짐');
  });
});

describe('품절 임박 기준 저장 실패', () => {
  it('409 는 다시 읽기, 404 는 찾을 수 없음, 403 은 권한 안내다', () => {
    expect(lowStockPolicyFailure(apiError('conflict', 409, 'STOCK_ALERT_002'))).toEqual({
      kind: 'conflict',
    });
    expect(lowStockPolicyFailure(apiError('notFound', 404, 'STOCK_ALERT_001'))).toEqual({
      kind: 'notFound',
    });
    expect(lowStockPolicyFailure(apiError('forbidden', 403, 'SECURITY_005'))).toEqual({
      kind: 'access',
      denied: 'forbidden',
    });
  });

  it('502 · 504 · 연결 실패는 실패로 단정하지 않고 결과 모름으로 본다', () => {
    for (const cause of [
      apiError('unknownOutcome', 502, null),
      apiError('unknownOutcome', 504, 'GATEWAY_002'),
      apiError('network', null, null),
    ]) {
      expect(lowStockPolicyFailure(cause)).toEqual({ kind: 'unknownOutcome' });
    }
    // 503(게이트웨이 연결 실패 · 일시 장애)은 처리 전이라 저장 실패다
    expect(lowStockPolicyFailure(apiError('unavailable', 503, 'BFF_002'))).toEqual({
      kind: 'errors',
      errors: { form: [SAVE_FAILED] },
    });
  });

  it('저장 중 401 은 폼을 지키고 다시 로그인하라고 알린다', () => {
    expect(lowStockPolicyFailure(apiError('unauthorized', 401, null))).toEqual({
      kind: 'errors',
      errors: { form: [SESSION_EXPIRED_ON_SAVE] },
    });
  });

  it('필드 검증은 서버 문구 대신 고정 문구로 칸에 붙인다', () => {
    expect(lowStockPolicyFailure(apiError('server', 400, 'STOCK_ALERT_101'))).toEqual({
      kind: 'errors',
      errors: { thresholdQuantity: [THRESHOLD_REQUIRED] },
    });
    expect(lowStockPolicyFailure(apiError('server', 400, 'STOCK_ALERT_102'))).toEqual({
      kind: 'errors',
      errors: { thresholdQuantity: [THRESHOLD_INVALID] },
    });
    const failure = lowStockPolicyFailure(
      apiError('validation', 400, 'PRODUCT_100', [
        { code: 'Min', field: 'thresholdQuantity', message: '서버 원문 must be >= 0' },
        { code: 'NotNull', field: 'thresholdQuantity', message: '서버 원문 other' },
        { code: 'Type', field: 'velocityThresholdEnabled', message: '서버 원문 type' },
      ]),
    );
    expect(failure).toEqual({
      kind: 'errors',
      errors: { thresholdQuantity: [THRESHOLD_INVALID], form: [SAVE_FAILED] },
    });
    expect(JSON.stringify(failure)).not.toContain('서버 원문');
  });

  it('그 밖의 실패는 폼 전체 저장 실패다', () => {
    expect(lowStockPolicyFailure(new Error('boom'))).toEqual({
      kind: 'errors',
      errors: { form: [SAVE_FAILED] },
    });
    expect(lowStockPolicyFailure(apiError('server', 500, 'PRODUCT_198'))).toEqual({
      kind: 'errors',
      errors: { form: [SAVE_FAILED] },
    });
  });
});
