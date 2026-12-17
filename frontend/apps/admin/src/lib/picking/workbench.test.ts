import { ApiError } from '@cf/api-client';
import { describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_INLINE, SESSION_EXPIRED_ON_SAVE } from '@/lib/api-errors';
import { orderDetail } from '@/lib/order/test-fixtures';
import { pickingBatch } from './test-fixtures';
import { pickingClosurePath, pickingHoldingsPath } from './types';
import {
  ALL_EXCLUDED_NOTICE,
  ALL_HELD_ELSEWHERE_NOTICE,
  BATCH_CLOSED_NOTICE,
  buildCheck,
  BULK_CLOSED_NOTICE,
  displacedNotice,
  CLOSE_CONFLICT_NOTICE,
  CLOSE_UNKNOWN_NOTICE,
  closeFailure,
  CREATE_RACE_NOTICE,
  holdingsByOrder,
  holdingsSessionExpired,
  holdingTargetsOf,
  isClosed,
  isDisplaced,
  NOT_HOLDING_NOTICE,
  CHECK_CONFLICT_NOTICE,
  CHECK_UNKNOWN_NOTICE,
  checkFailure,
  checkSummary,
  COUNT_INVALID,
  CREATE_UNKNOWN_NOTICE,
  DOWNLOAD_FAILED,
  DOWNLOAD_SESSION_EXPIRED,
  downloadFailure,
  RATE_LIMITED_NOTICE,
  createFailure,
  fetchPickingList,
  latestCheckOf,
  loadFailure,
  NOTHING_COUNTED,
  orderCheckState,
  parseCount,
  pickingListFilename,
  retryableOrderIds,
  skuLabelsFrom,
} from './workbench';

const reason = (code: string) => ({ code, name: code, description: '' });

describe('parseCount · buildCheck', () => {
  it('빈 칸 · 0 은 넣지 않고, 양의 정수만 받는다', () => {
    expect(parseCount('')).toEqual({ ok: true, value: null });
    expect(parseCount(' 0 ')).toEqual({ ok: true, value: null });
    expect(parseCount('3')).toEqual({ ok: true, value: 3 });
    expect(parseCount('-1')).toEqual({ ok: false });
    expect(parseCount('1.5')).toEqual({ ok: false });
    expect(parseCount('10000')).toEqual({ ok: false });
  });

  it('센 옵션만 본문에 담고, 칸 오류는 옵션 ID 로 · 아무것도 안 셌으면 폼 오류로 돌려준다', () => {
    expect(buildCheck({ '10': '2', '11': '', '12': '0' })).toEqual({
      ok: true,
      request: { quantities: { '10': 2 } },
    });
    expect(buildCheck({ '10': 'x', '11': '1' })).toEqual({
      ok: false,
      errors: { '10': COUNT_INVALID },
    });
    expect(buildCheck({ '10': '' })).toEqual({ ok: false, errors: { form: NOTHING_COUNTED } });
  });
});

describe('주문 검수 상태', () => {
  it('서버 checked 가 정본이고, 성공 뒤 실패 기록이 와도 완료로 본다', () => {
    const batch = pickingBatch({
      orders: [
        {
          orderId: '1',
          status: 'PREPARING',
          countryCode: 'KR',
          holding: true,
          checked: true,
          quantities: [],
        },
        {
          orderId: '2',
          status: 'PREPARING',
          countryCode: 'KR',
          holding: true,
          checked: false,
          quantities: [],
        },
        {
          orderId: '3',
          status: 'PREPARING',
          countryCode: 'KR',
          holding: true,
          checked: false,
          quantities: [],
        },
      ],
      checks: [
        { orderId: '1', successful: true, reason: reason('NONE'), quantities: [] },
        { orderId: '2', successful: false, reason: reason('EXCESS'), quantities: [] },
        { orderId: '1', successful: false, reason: reason('SHORTAGE'), quantities: [] },
        { orderId: '2', successful: false, reason: reason('SHORTAGE'), quantities: [] },
      ],
    });
    expect(orderCheckState(batch, '1')).toBe('checked');
    expect(orderCheckState(batch, '2')).toBe('failed');
    expect(orderCheckState(batch, '3')).toBe('pending');
    expect(latestCheckOf(batch, '2')?.reason.code).toBe('SHORTAGE');
    expect(latestCheckOf(batch, '3')).toBeNull();
    expect(checkSummary(batch)).toEqual({ checked: 1, failed: 1, pending: 1 });
  });

  it('일괄 결과에서 저장 충돌(retryable)인 실패만 다시 보낸다', () => {
    expect(
      retryableOrderIds({
        batchId: '9',
        results: [
          { orderId: '1', successful: true, reason: reason('NONE'), retryable: false },
          { orderId: '2', successful: false, reason: reason('DELIVERY_037'), retryable: true },
          { orderId: '3', successful: false, reason: reason('SHORTAGE'), retryable: false },
        ],
      }),
    ).toEqual(['2']);
  });
});

describe('닫힘 · 점유(#742)', () => {
  const order = (orderId: string, holding: boolean) => ({
    orderId,
    status: 'PREPARING',
    countryCode: 'KR',
    holding,
    checked: false,
    quantities: [],
  });
  const exclusion = (orderId: string, code: string) => ({ orderId, reason: reason(code) });

  it('열린 묶음에서 점유하지 않는 주문과 다른 묶음에 있어 빠진 주문을 한 목록(중복 없이)으로 모은다', () => {
    const batch = pickingBatch({
      orders: [order('1', true), order('2', false)],
      exclusions: [
        exclusion('3', 'IN_ANOTHER_BATCH'),
        exclusion('4', 'NOT_PREPARING'),
        exclusion('2', 'IN_ANOTHER_BATCH'),
      ],
    });
    expect(isClosed(batch)).toBe(false);
    expect(isDisplaced(batch, '1')).toBe(false);
    expect(isDisplaced(batch, '2')).toBe(true);
    expect(holdingTargetsOf(batch)).toEqual(['2', '3']);
    // 점유 주문만 있고 다른 묶음 사유가 없으면 조회하지 않는다
    expect(holdingTargetsOf(pickingBatch())).toEqual([]);
  });

  it('닫힌 묶음은 모두 holding=false 지만 밀린 주문으로 보지 않는다 — 다른 묶음에 있어 빠진 주문만 찾는다', () => {
    const batch = pickingBatch({
      closedAt: '2026-11-01T03:00:00Z',
      orders: [order('1', false), order('2', false)],
      exclusions: [exclusion('3', 'IN_ANOTHER_BATCH')],
    });
    expect(isClosed(batch)).toBe(true);
    expect(isDisplaced(batch, '1')).toBe(false);
    expect(holdingTargetsOf(batch)).toEqual(['3']);
  });

  it('열린 묶음에 밀린 주문이 있으면 그 건수로 한 줄 안내, 없거나 닫힌 묶음이면 null', () => {
    const open = pickingBatch({ orders: [order('1', false), order('2', false), order('3', true)] });
    expect(displacedNotice(open)).toContain('이 묶음에서 검수할 수 없는 주문 2건의 수량이 포함돼');
    expect(displacedNotice(pickingBatch())).toBeNull();
    expect(
      displacedNotice(
        pickingBatch({ closedAt: '2026-11-01T03:00:00Z', orders: [order('1', false)] }),
      ),
    ).toBeNull();
  });

  it('담긴 묶음 조회 결과를 주문별로 — 점유가 없으면 null', () => {
    expect(
      holdingsByOrder({
        holdings: [
          { orderId: '2', batchId: '7' },
          { orderId: '3', batchId: null },
        ],
      }),
    ).toEqual({ '2': '7', '3': null });
  });

  it('같은 주문이 또 오면 처음 항목이 이긴다 — 처음이 null 이어도 덮어쓰지 않는다', () => {
    expect(
      holdingsByOrder({
        holdings: [
          { orderId: '3', batchId: null },
          { orderId: '3', batchId: '8' },
          { orderId: '2', batchId: '7' },
          { orderId: '2', batchId: '9' },
        ],
      }),
    ).toEqual({ '2': '7', '3': null });
  });

  it('담긴 묶음 조회 실패가 401 이면 세션 만료로 가른다', () => {
    expect(holdingsSessionExpired(new ApiError('unauthorized', 401, null, null))).toBe(true);
    expect(holdingsSessionExpired(new ApiError('forbidden', 403, null, null))).toBe(false);
    expect(holdingsSessionExpired(new ApiError('unavailable', 503, null, null))).toBe(false);
    expect(holdingsSessionExpired(new Error('network'))).toBe(false);
  });

  it('경로 — 담긴 묶음은 쉼표로 잇고, 닫기는 묶음 아래 closure', () => {
    expect(pickingHoldingsPath(['1', '2'])).toBe(
      '/api/v1/admin/deliveries/picking-batches/holdings?orderIds=1,2',
    );
    expect(pickingClosurePath('9')).toBe('/api/v1/admin/deliveries/picking-batches/9/closure');
  });
});

describe('skuLabelsFrom', () => {
  it('주문 상세 항목에서 "상품 · 옵션" 이름을 모으고 먼저 본 이름을 쓴다', () => {
    const base = orderDetail();
    const item = base.items[0]!;
    const labels = skuLabelsFrom([
      {
        ...base,
        items: [{ ...item, skuId: '10', productName: '저고리', optionName: '아이보리 / M' }],
      },
      { ...base, items: [{ ...item, skuId: '10', productName: '다른 이름', optionName: '' }] },
      { ...base, items: [{ ...item, skuId: '11', productName: '치마', optionName: '' }] },
    ]);
    expect(labels).toEqual({ '10': '저고리 · 아이보리 / M', '11': '치마' });
  });
});

describe('실패 처리', () => {
  it('생성 — 전부 제외 · 결과 모름 · 세션 만료 · 권한을 가른다', () => {
    expect(createFailure(new ApiError('conflict', 409, 'DELIVERY_033', '제외'))).toEqual({
      kind: 'message',
      message: ALL_EXCLUDED_NOTICE,
    });
    expect(createFailure(new ApiError('network', null, null, null))).toEqual({
      kind: 'message',
      message: CREATE_UNKNOWN_NOTICE,
    });
    expect(createFailure(new ApiError('unauthorized', 401, null, null))).toEqual({
      kind: 'message',
      message: SESSION_EXPIRED_ON_SAVE,
    });
    expect(createFailure(new ApiError('forbidden', 403, null, null))).toEqual({
      kind: 'access',
      denied: 'forbidden',
    });
    expect(createFailure(new ApiError('server', 400, 'DELIVERY_155', '중복된 주문'))).toEqual({
      kind: 'message',
      message: '중복된 주문',
    });
  });

  it('생성 — 모두 다른 묶음(041)은 담긴 묶음 조회로, 동시 생성(042)은 잠시 뒤 다시 안내', () => {
    expect(createFailure(new ApiError('conflict', 409, 'DELIVERY_041', '모두 담김'))).toEqual({
      kind: 'heldElsewhere',
      message: ALL_HELD_ELSEWHERE_NOTICE,
    });
    expect(createFailure(new ApiError('conflict', 409, 'DELIVERY_042', '경합'))).toEqual({
      kind: 'message',
      message: CREATE_RACE_NOTICE,
    });
    // 결과 모름 안내는 더 이상 "새 묶음이 생긴다" 고 하지 않는다
    expect(CREATE_UNKNOWN_NOTICE).not.toContain('새 묶음이 생기');
    expect(CREATE_UNKNOWN_NOTICE).toContain('다른 출고 묶음에 있음');
    // 041 은 상태를 통과한(담을 수 있는) 주문이 모두 다른 묶음이라는 뜻이다 — 고른 주문 전부가 아니다
    expect(ALL_HELD_ELSEWHERE_NOTICE).toContain('담을 수 있는 주문이 모두');
  });

  it('검수 — 닫힌 묶음(043) · 점유 아님(044)은 확정 거절이라 안내하고 상세를 다시 읽는다', () => {
    expect(checkFailure(new ApiError('conflict', 409, 'DELIVERY_043', '닫힘'))).toEqual({
      kind: 'reload',
      message: BATCH_CLOSED_NOTICE,
    });
    expect(checkFailure(new ApiError('conflict', 409, 'DELIVERY_044', '점유 아님'))).toEqual({
      kind: 'reload',
      message: NOT_HOLDING_NOTICE,
    });
  });

  it('일괄 검수 043 은 앞서 커밋된 기록이 남을 수 있어 일괄 전용 문구다(단건 문구는 그대로)', () => {
    const closed = new ApiError('conflict', 409, 'DELIVERY_043', '닫힘');
    expect(checkFailure(closed, 'bulk')).toEqual({ kind: 'reload', message: BULK_CLOSED_NOTICE });
    expect(checkFailure(closed, 'single')).toEqual({
      kind: 'reload',
      message: BATCH_CLOSED_NOTICE,
    });
    expect(BULK_CLOSED_NOTICE).toContain('주문별 결과를 확인');
    // 044 · 037 은 경로와 무관하다
    expect(checkFailure(new ApiError('conflict', 409, 'DELIVERY_037', '충돌'), 'bulk')).toEqual({
      kind: 'reload',
      message: CHECK_CONFLICT_NOTICE,
    });
  });

  it('닫기 — 없는 묶음 · 저장 충돌 · 권한 · 결과 모름을 가르고 결과 모름은 다시 읽기만 한다', () => {
    expect(closeFailure(new ApiError('notFound', 404, 'DELIVERY_034', '없음'))).toEqual({
      kind: 'notFound',
    });
    expect(closeFailure(new ApiError('conflict', 409, 'DELIVERY_037', '충돌'))).toEqual({
      kind: 'reload',
      message: CLOSE_CONFLICT_NOTICE,
    });
    expect(closeFailure(new ApiError('forbidden', 403, 'SECURITY_005', '권한'))).toEqual({
      kind: 'message',
      message: FORBIDDEN_INLINE,
    });
    expect(closeFailure(new ApiError('unauthorized', 401, null, null))).toEqual({
      kind: 'message',
      message: SESSION_EXPIRED_ON_SAVE,
    });
    for (const cause of [
      new ApiError('unknownOutcome', 504, null, null),
      new ApiError('network', null, null, null),
      new ApiError('server', 500, null, null),
      new Error('끊김'),
    ]) {
      expect(closeFailure(cause)).toEqual({ kind: 'reload', message: CLOSE_UNKNOWN_NOTICE });
    }
    expect(closeFailure(new ApiError('server', 400, 'DELIVERY_198', '경로'))).toEqual({
      kind: 'message',
      message: '경로',
    });
  });

  it('검수 — 충돌 · 결과 모름은 다시 읽고, 없는 묶음은 안내로, 400 은 서버 문구로', () => {
    expect(checkFailure(new ApiError('conflict', 409, 'DELIVERY_037', '충돌'))).toEqual({
      kind: 'reload',
      message: CHECK_CONFLICT_NOTICE,
    });
    expect(checkFailure(new ApiError('unknownOutcome', 504, null, null))).toEqual({
      kind: 'reload',
      message: CHECK_UNKNOWN_NOTICE,
    });
    expect(checkFailure(new ApiError('notFound', 404, 'DELIVERY_034', '없음'))).toEqual({
      kind: 'notFound',
    });
    expect(checkFailure(new ApiError('server', 400, 'DELIVERY_154', '수량'))).toEqual({
      kind: 'message',
      message: '수량',
    });
  });

  it('fieldErrors 없는 업무 400 · 429 는 처리 전 거절이라 결과 모름 · 다시 읽기로 가지 않는다', () => {
    expect(createFailure(new ApiError('server', 400, 'DELIVERY_032', '형식'))).toEqual({
      kind: 'message',
      message: '형식',
    });
    expect(checkFailure(new ApiError('server', 400, 'DELIVERY_038', '중복 주문'))).toEqual({
      kind: 'message',
      message: '중복 주문',
    });
    expect(checkFailure(new ApiError('rateLimited', 429, null, null))).toEqual({
      kind: 'message',
      message: RATE_LIMITED_NOTICE,
    });
    // 5xx 는 여전히 결과 모름
    expect(createFailure(new ApiError('server', 500, null, null))).toEqual({
      kind: 'message',
      message: CREATE_UNKNOWN_NOTICE,
    });
  });

  it('다운로드 — 401 은 화면을 그대로 두고 문구로, 없는 묶음은 안내로', () => {
    expect(downloadFailure(new ApiError('unauthorized', 401, null, null))).toEqual({
      kind: 'message',
      message: DOWNLOAD_SESSION_EXPIRED,
    });
    expect(downloadFailure(new ApiError('notFound', 404, 'DELIVERY_034', '없음')).kind).toBe(
      'notFound',
    );
    expect(downloadFailure(new ApiError('network', null, null, null))).toEqual({
      kind: 'message',
      message: DOWNLOAD_FAILED,
    });
  });

  it('조회 — 404 는 없는 묶음, 403 은 권한 안내', () => {
    expect(loadFailure(new ApiError('notFound', 404, 'DELIVERY_034', '없음')).kind).toBe(
      'notFound',
    );
    expect(loadFailure(new ApiError('forbidden', 403, null, null))).toEqual({
      kind: 'access',
      denied: 'forbidden',
    });
  });
});

describe('피킹 리스트 CSV', () => {
  it('파일 이름은 Content-Disposition 에서, 없으면 묶음 ID 로', () => {
    expect(pickingListFilename('attachment; filename="picking-list-9.csv"', '9')).toBe(
      'picking-list-9.csv',
    );
    expect(pickingListFilename(null, '9')).toBe('picking-list-9.csv');
  });

  it('200 CSV 는 파일로, 오류는 봉투를 풀어 ApiError 로 던진다', async () => {
    const csv = vi.fn<typeof fetch>().mockResolvedValue(
      new Response('﻿구분,출고 묶음\r\n', {
        status: 200,
        headers: {
          'content-type': 'text/csv;charset=UTF-8',
          'content-disposition': 'attachment; filename="picking-list-9.csv"',
        },
      }),
    );
    const file = await fetchPickingList('9', csv);
    expect(file.filename).toBe('picking-list-9.csv');
    expect(csv).toHaveBeenCalledWith(
      '/api/v1/admin/deliveries/picking-batches/9/picking-list',
      expect.objectContaining({ headers: { accept: 'text/csv, application/json' } }),
    );

    const missing = vi.fn<typeof fetch>().mockResolvedValue(
      Response.json(
        {
          dataHeader: { success: false, resultCode: 'DELIVERY_034', resultMessage: '없음' },
          dataBody: null,
        },
        { status: 404 },
      ),
    );
    await expect(fetchPickingList('9', missing)).rejects.toMatchObject({ code: 'DELIVERY_034' });
  });
});
