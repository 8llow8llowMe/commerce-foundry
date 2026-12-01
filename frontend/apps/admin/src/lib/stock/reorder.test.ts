import { ApiError } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import { SAVE_FAILED, SESSION_EXPIRED_ON_SAVE } from '@/lib/api-errors';
import {
  calculationState,
  emptyReorderSetting,
  parseReorderQuery,
  reorderApiPath,
  reorderHref,
  reorderOptionLabel,
  reorderSettingFailure,
  reorderSettingForm,
  reorderSettingPath,
  reorderSettingRequest,
  type ReorderSuggestionList,
} from './reorder';

const list = (patch: Partial<ReorderSuggestionList>): ReorderSuggestionList => ({
  calculatedAt: '2026-11-29T10:00:00Z',
  stale: false,
  salesWindowDays: 28,
  defaultLeadTimeDays: null,
  safetyDays: 7,
  coverDays: 14,
  suggestions: { contents: [], page: 0, size: 20, totalElements: 0, totalPages: 0 },
  ...patch,
});

describe('조건 · 주소', () => {
  it('허용한 상태 · 페이지만 읽고 나머지는 전체 · 첫 페이지다', () => {
    expect(parseReorderQuery({ status: 'REORDER_NOW', page: '2' })).toEqual({
      status: 'REORDER_NOW',
      page: 2,
    });
    expect(parseReorderQuery({ status: 'reorder_now', page: '-1' })).toEqual({
      status: null,
      page: 0,
    });
    expect(parseReorderQuery({ status: ['SUFFICIENT', 'X'], page: '9999999' })).toEqual({
      status: 'SUFFICIENT',
      page: 0,
    });
  });

  it('화면 주소는 기본값을 빼고, API 주소는 페이지 · 크기를 늘 싣는다', () => {
    expect(reorderHref({ status: null, page: 0 })).toBe('/stocks/reorder-suggestions');
    expect(reorderHref({ status: 'LEAD_TIME_MISSING', page: 1 })).toBe(
      '/stocks/reorder-suggestions?status=LEAD_TIME_MISSING&page=1',
    );
    expect(reorderApiPath({ status: null, page: 0 })).toBe(
      '/api/v1/admin/stocks/reorder-suggestions?page=0&size=20',
    );
    expect(reorderApiPath({ status: 'REORDER_NOW', page: 3 })).toBe(
      '/api/v1/admin/stocks/reorder-suggestions?status=REORDER_NOW&page=3&size=20',
    );
    expect(reorderSettingPath('4611686018427387904')).toBe(
      '/api/v1/admin/stocks/4611686018427387904/reorder-setting',
    );
  });
});

describe('계산 상태', () => {
  it('계산 전 · 오래됨 · 최신을 가른다', () => {
    expect(calculationState(list({ calculatedAt: null, stale: true }))).toBe('notCalculated');
    expect(calculationState(list({ stale: true }))).toBe('stale');
    expect(calculationState(list({}))).toBe('fresh');
  });
});

describe('추천 옵션명', () => {
  it('명시적인 null은 옵션 없는 SKU의 기본 이름이다', () => {
    expect(reorderOptionLabel(null)).toBe('기본');
  });

  it.each([undefined, '', '  ', 123, {}])(
    '누락되거나 잘못된 옵션명 %j에는 안내를 표시한다',
    (name) => {
      expect(reorderOptionLabel(name)).toBe('옵션 이름을 확인할 수 없습니다');
    },
  );

  it('은퇴한 이름과 알 수 없는 옵션이 섞인 서버 문구를 그대로 쓴다', () => {
    const name = '색상: 군청(은퇴) · 알 수 없는 옵션';
    expect(reorderOptionLabel(name)).toBe(name);
  });
});

describe('재주문 설정 폼', () => {
  it('서버 설정을 폼 값으로 옮긴다(없는 값은 빈 칸)', () => {
    expect(
      reorderSettingForm({
        ...emptyReorderSetting('1'),
        configured: true,
        leadTimeDays: 14,
        incomingQuantity: 0,
      }),
    ).toEqual({ leadTimeDays: '14', incomingQuantity: '0' });
    expect(reorderSettingForm(emptyReorderSetting('1'))).toEqual({
      leadTimeDays: '',
      incomingQuantity: '',
    });
  });

  it('둘 다 비우면 저장이 아니라 지우기다(PUT 은 STOCK_REORDER_003)', () => {
    expect(reorderSettingRequest({ leadTimeDays: ' ', incomingQuantity: '' })).toEqual({
      ok: true,
      kind: 'delete',
    });
  });

  it('한쪽만 넣으면 다른 쪽은 null(기본 납기 · 모름)로 보낸다', () => {
    expect(reorderSettingRequest({ leadTimeDays: '14', incomingQuantity: '' })).toEqual({
      ok: true,
      kind: 'save',
      request: { leadTimeDays: 14, incomingQuantity: null },
    });
    expect(reorderSettingRequest({ leadTimeDays: '', incomingQuantity: '0' })).toEqual({
      ok: true,
      kind: 'save',
      request: { leadTimeDays: null, incomingQuantity: 0 },
    });
  });

  it('납기 1~365 정수, 입고 예정 0 이상 정수가 아니면 칸 오류다', () => {
    for (const leadTimeDays of ['0', '366', '1.5', '-3', 'abc']) {
      const result = reorderSettingRequest({ leadTimeDays, incomingQuantity: '' });
      expect(result.ok).toBe(false);
      if (!result.ok) expect(result.errors.leadTimeDays).toHaveLength(1);
    }
    for (const incomingQuantity of ['-1', '2.5', '열개']) {
      const result = reorderSettingRequest({ leadTimeDays: '7', incomingQuantity });
      expect(result.ok).toBe(false);
      if (!result.ok) expect(result.errors.incomingQuantity).toHaveLength(1);
    }
    expect(reorderSettingRequest({ leadTimeDays: '365', incomingQuantity: '1' }).ok).toBe(true);
  });
});

describe('재주문 설정 저장 실패', () => {
  it('세션 만료 · 권한 · 충돌 · 없는 옵션을 나눈다', () => {
    expect(reorderSettingFailure(new ApiError('unauthorized', 401, 'GATEWAY_001', null))).toEqual({
      kind: 'errors',
      errors: { form: [SESSION_EXPIRED_ON_SAVE] },
    });
    expect(reorderSettingFailure(new ApiError('forbidden', 403, 'GATEWAY_002', null))).toEqual({
      kind: 'access',
      denied: 'forbidden',
    });
    expect(reorderSettingFailure(new ApiError('conflict', 409, 'STOCK_REORDER_002', null))).toEqual(
      { kind: 'conflict' },
    );
    expect(reorderSettingFailure(new ApiError('notFound', 404, 'STOCK_REORDER_001', null))).toEqual(
      { kind: 'notFound' },
    );
  });

  it('검증 오류(003 · 102 · 103)는 서버 칸 이름 대신 운영자 문구로 보인다', () => {
    const both = reorderSettingFailure(
      new ApiError('validation', 400, 'STOCK_REORDER_003', 'leadTimeDays and incomingQuantity'),
    );
    expect(both.kind).toBe('errors');
    if (both.kind === 'errors') expect(both.errors.form?.[0]).toContain('설정 지우기');

    const lead = reorderSettingFailure(
      new ApiError('validation', 400, 'STOCK_REORDER_102', 'leadTimeDays는 1~365이어야 합니다.'),
    );
    if (lead.kind === 'errors') {
      expect(lead.errors.leadTimeDays?.[0]).toContain('납기');
      expect(lead.errors.leadTimeDays?.[0]).not.toContain('leadTimeDays');
    }

    const field = reorderSettingFailure(
      new ApiError('validation', 400, 'COMMON_400', null, [
        {
          code: 'STOCK_REORDER_103',
          field: 'incomingQuantity',
          message: 'incomingQuantity는 0 이상이어야 합니다.',
        },
      ]),
    );
    if (field.kind === 'errors') {
      expect(field.errors.incomingQuantity?.[0]).toContain('입고 예정 수량');
    }
  });

  it('그 밖은 저장 실패 안내다', () => {
    expect(reorderSettingFailure(new ApiError('server', 500, null, null))).toEqual({
      kind: 'errors',
      errors: { form: [SAVE_FAILED] },
    });
    expect(reorderSettingFailure(new Error('boom'))).toEqual({
      kind: 'errors',
      errors: { form: [SAVE_FAILED] },
    });
  });
});
