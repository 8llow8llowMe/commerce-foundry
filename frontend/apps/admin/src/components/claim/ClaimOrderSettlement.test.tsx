// @vitest-environment jsdom
import { ApiError, apiFetch } from '@cf/api-client';
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { DECISION_SESSION_EXPIRED, REASON_REQUIRED } from '@/lib/claim/decision';
import {
  ORDER_SETTLEMENT_DONE,
  ORDER_SETTLEMENT_DONE_RESTOCK,
  ORDER_SETTLEMENT_MATCH_UNCONFIRMED,
  ORDER_SETTLEMENT_NO_PG_REFUND,
  ORDER_SETTLEMENT_OWNER_ONLY,
  ORDER_SETTLEMENT_PARTIAL_RETURN_CAP,
  ORDER_SETTLEMENT_RECORDED,
  ORDER_SETTLEMENT_RESTOCK_UNDECIDED,
  ORDER_SETTLEMENT_UNKNOWN,
} from '@/lib/claim/order-settlement';
import type { ClaimDetail, ClaimOrderSettlementPreview } from '@/lib/claim/types';
import { ClaimDetailScreen } from './ClaimDetailScreen';

vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch: vi.fn(),
}));
vi.mock('next/link', () => ({
  default: ({ children, ...props }: ComponentProps<'a'>) => <a {...props}>{children}</a>,
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));

const metadata = (code: string, name: string, description = '') => ({ code, name, description });

const stuck: ClaimDetail = {
  claimId: '7',
  orderId: '2',
  requestedAt: '2026-11-01T00:00:00Z',
  type: metadata('CANCELLATION', '결제 후 취소'),
  status: metadata('RESTORATION_FAILED', '재고 복원 실패'),
  expectedRefund: { amount: 30000, currency: 'KRW' },
  items: [],
  recovery: {
    situation: metadata('ORDER_STATUS_MISMATCH', '주문 상태 불일치'),
    nextAutomaticAttemptAt: null,
    retryable: false,
    refundConfirmable: false,
    completable: false,
    cancellationRejectable: false,
    lastDecision: null,
    version: 4,
  },
  decisionHistory: [],
  returnApproval: null,
  returnDecision: null,
};

const reason = '합성 결제 기록에서 환불 확인';
const settledDecision = { kind: 'ORDER_SETTLEMENT', reason, decidedAt: '2026-11-01T00:05:00Z' };
const settled: ClaimDetail = {
  ...stuck,
  status: metadata('COMPLETED', '완료'),
  recovery: {
    ...stuck.recovery,
    situation: metadata('NO_ACTION', '처리할 일 없음'),
    lastDecision: { reason, decidedAt: settledDecision.decidedAt },
    version: 5,
  },
  decisionHistory: [settledDecision],
};

const preview: ClaimOrderSettlementPreview = {
  claimId: '7',
  orderId: '2',
  version: 4,
  action: metadata('CANCEL_ORDER', '주문 취소 완료', '주문을 취소 완료로 바꿉니다'),
  blocker: null,
  settleable: true,
  orderStatus: metadata('CANCEL_REQUESTED', '취소 요청'),
  nextOrderStatus: metadata('CANCELED', '취소 완료'),
  restoresStock: true,
  refundCheck: {
    paid: { amount: 30000, currency: 'KRW' },
    settledRefund: { amount: 30000, currency: 'KRW' },
    expectedSettledRefund: null,
    matched: false,
  },
  notices: [metadata('RETRIEVE_SHIPPED_GOODS', '출고 상품 회수 확인', '합성 안내 설명')],
};

const mismatchPreview: ClaimOrderSettlementPreview = {
  ...preview,
  action: null,
  settleable: false,
  blocker: metadata('REFUND_TOTAL_MISMATCH', '환불 합계 불일치', '합성 불일치 설명'),
};

/** 승인된 반품이 주문 정리 대상으로 멈춤(#695 PR-4) — 승인 때 재고 복원을 골랐다 */
const stuckReturn: ClaimDetail = {
  ...stuck,
  type: metadata('RETURN', '반품'),
  returnApproval: {
    fault: metadata('CUSTOMER', '고객 귀책'),
    restock: true,
    deduction: { amount: 3000, currency: 'KRW' },
    approvedAt: '2026-11-01T00:01:00Z',
  },
};

const returnPreview: ClaimOrderSettlementPreview = {
  ...preview,
  action: metadata('COMPLETE_RETURN', '반품 완료 처리', '주문을 반품 완료로 바꿉니다'),
  orderStatus: metadata('RETURN_REQUESTED', '반품 요청'),
  nextOrderStatus: metadata('RETURNED', '반품 완료'),
  restoresStock: true,
  refundCheck: {
    paid: { amount: 30000, currency: 'KRW' },
    settledRefund: { amount: 27000, currency: 'KRW' },
    returnDeduction: { amount: 3000, currency: 'KRW' },
    expectedSettledRefund: { amount: 27000, currency: 'KRW' },
    matched: true,
  },
  notices: [metadata('MANUAL_RESTOCK_CHECK', '수동 재고 조정 확인', '합성 수동 재고 설명')],
};

const detailPath = '/api/v1/admin/claims/7';
const settlementPath = `${detailPath}/order-settlement`;
const read = [detailPath, { cache: 'no-store' }];
const readPreview = [settlementPath, { cache: 'no-store' }];
const post = (version = 4) => [
  settlementPath,
  {
    method: 'POST',
    json: {
      expectedVersion: version,
      expectedOrderStatus: 'CANCEL_REQUESTED',
      expectedAction: 'CANCEL_ORDER',
      reason,
    },
  },
];

describe('어드민 클레임 주문 정리', () => {
  let container: HTMLDivElement;
  let root: Root;
  const mockFetch = vi.mocked(apiFetch);
  const button = (label: string) =>
    [...container.querySelectorAll('button')].find((item) => item.textContent === label);
  const click = (label: string) => act(async () => button(label)!.click());
  const input = () => container.querySelector<HTMLInputElement>('[data-focus="settlement-reason"]');
  const notice = () => container.querySelector('[data-focus="settlement-notice"]');
  const panel = () => container.querySelector('[data-tour="claim-order-settlement"]');

  async function render(canSettle: boolean | null = true) {
    await act(async () =>
      root.render(<ClaimDetailScreen claimId="7" canSettle={canSettle} canManageOrders />),
    );
  }

  async function type(value: string) {
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(
        input(),
        value,
      );
      input()!.dispatchEvent(new Event('input', { bubbles: true }));
    });
  }

  async function openAndConfirm() {
    await render();
    await click('주문 정리 미리보기');
    await type(reason);
    await click('주문 정리');
  }

  beforeEach(() => {
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    mockFetch.mockReset().mockResolvedValueOnce(stuck);
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
  });

  afterEach(async () => {
    await act(async () => root.unmount());
    container.remove();
    vi.unstubAllGlobals();
  });

  it('주문 상태 불일치가 아니면 칸을 그리지 않는다', async () => {
    mockFetch.mockReset().mockResolvedValueOnce(settled);
    await render();
    expect(panel()).toBeNull();
  });

  it('대표가 아니면 미리보기 없이 안내만 둔다', async () => {
    await render(false);
    expect(panel()?.textContent).toContain(ORDER_SETTLEMENT_OWNER_ONLY);
    expect(button('주문 정리 미리보기')).toBeUndefined();
    expect(mockFetch.mock.calls).toEqual([read]);
  });

  it('열기 전에는 미리보기를 부르지 않고, 열면 판정 · 돈 대조 · 안내를 보인다', async () => {
    mockFetch.mockResolvedValueOnce(preview);
    await render();
    expect(mockFetch.mock.calls).toEqual([read]);
    expect(panel()?.textContent).toContain(ORDER_SETTLEMENT_NO_PG_REFUND);
    expect(panel()?.textContent).toContain('멈춘 취소를 정리합니다');

    await click('주문 정리 미리보기');
    expect(mockFetch.mock.calls).toEqual([read, readPreview]);
    const text = panel()?.textContent ?? '';
    expect(text).toContain('주문 취소 완료');
    expect(text).toContain('취소 요청');
    expect(text).toContain('취소 완료');
    expect(text).toContain('이 취소의 수량을 재고로 되돌립니다');
    expect(text).toContain('30,000');
    expect(text).toContain('미산정');
    expect(text).toContain('출고 상품 회수 확인');
    expect(document.activeElement?.getAttribute('data-focus')).toBe('settlement-preview');
    // 돈 대조가 false 여도 막힌 이유가 없으면 실행할 수 있다 — 보조 문구로 금액 확인을 권한다
    expect(button('주문 정리')).toBeDefined();
    expect(text).toContain(ORDER_SETTLEMENT_MATCH_UNCONFIRMED);
  });

  it('막힌 이유가 있으면 이름 · 설명을 보이고 실행 버튼과 사유 칸을 두지 않는다', async () => {
    mockFetch.mockResolvedValueOnce({
      ...preview,
      settleable: false,
      blocker: metadata('FEATURE_OFF', '기능 꺼짐', '합성 꺼짐 설명'),
    });
    await render();
    await click('주문 정리 미리보기');

    expect(panel()?.textContent).toContain('지금 정리할 수 없습니다 — 기능 꺼짐');
    expect(panel()?.textContent).toContain('합성 꺼짐 설명');
    expect(button('주문 정리')).toBeUndefined();
    expect(input()).toBeNull();
  });

  it('사유가 비면 확인 단계로 넘기지 않고, 같은 오류가 되풀이돼도 매번 사유 칸으로 포커스를 옮긴다', async () => {
    mockFetch.mockResolvedValueOnce(preview);
    await render();
    await click('주문 정리 미리보기');
    await click('주문 정리');

    expect(panel()?.textContent).toContain(REASON_REQUIRED);
    expect(button('주문 정리 확인')).toBeUndefined();
    expect(document.activeElement).toBe(input());

    button('주문 정리')!.focus();
    expect(document.activeElement).toBe(button('주문 정리'));
    await click('주문 정리');
    expect(document.activeElement).toBe(input());
    expect(mockFetch).toHaveBeenCalledTimes(2);
  });

  it('한 번 더 확인한 뒤 미리보기 값을 그대로 보내고 응답 상세로 바꾼다', async () => {
    mockFetch.mockResolvedValueOnce(preview).mockResolvedValueOnce(settled);
    await openAndConfirm();

    const group = container.querySelector('[role="group"]');
    expect(group?.textContent).toContain('취소 요청 → 취소 완료');
    expect(group?.textContent).toContain('재고로 되돌립니다');
    expect(group?.textContent).toContain(ORDER_SETTLEMENT_NO_PG_REFUND);
    expect(mockFetch).toHaveBeenCalledTimes(2);

    await click('주문 정리 확인');
    expect(mockFetch.mock.calls).toEqual([read, readPreview, post()]);
    expect(notice()?.textContent).toBe(ORDER_SETTLEMENT_DONE_RESTOCK);
    expect(document.activeElement).toBe(notice());
    expect(button('주문 정리')).toBeUndefined();
    expect(button('주문 정리 미리보기')).toBeUndefined();
    expect(container.textContent).toContain('처리할 일 없음');
  });

  it('미리보기와 판정이 달라지면(076) 상세와 미리보기를 다시 읽고 사유를 지킨다', async () => {
    mockFetch
      .mockResolvedValueOnce(preview)
      .mockRejectedValueOnce(
        new ApiError('conflict', 409, 'ORDER_076', '미리보기와 판정이 달라졌습니다.'),
      )
      .mockResolvedValueOnce({ ...stuck, recovery: { ...stuck.recovery, version: 6 } })
      .mockResolvedValueOnce({ ...preview, version: 6 })
      .mockResolvedValueOnce(settled);
    await openAndConfirm();
    await click('주문 정리 확인');

    expect(mockFetch.mock.calls).toEqual([read, readPreview, post(), read, readPreview]);
    expect(notice()?.textContent).toBe('미리보기와 판정이 달라졌습니다.');
    expect(notice()?.getAttribute('role')).toBe('alert');
    expect(input()?.value).toBe(reason);

    await click('주문 정리');
    await click('주문 정리 확인');
    expect(mockFetch.mock.calls[5]).toEqual(post(6));
  });

  it('환불 합계 불일치(075)는 서버 문구를 두고 미리보기만 다시 읽어 실제 막힌 이유를 보인다', async () => {
    mockFetch
      .mockResolvedValueOnce(preview)
      .mockRejectedValueOnce(
        new ApiError('conflict', 409, 'ORDER_075', '환불 합계가 맞지 않습니다.'),
      )
      .mockResolvedValueOnce(mismatchPreview)
      .mockResolvedValueOnce(preview);
    await openAndConfirm();
    await click('주문 정리 확인');

    expect(mockFetch.mock.calls).toEqual([read, readPreview, post(), readPreview]);
    expect(notice()?.textContent).toBe('환불 합계가 맞지 않습니다.');
    expect(document.activeElement).toBe(notice());
    expect(panel()?.textContent).toContain('지금 정리할 수 없습니다 — 환불 합계 불일치');
    // 정리 방법이 없는 막힌 판정은 restoresStock 을 따르지 않는다(의도한 변경 — 이전에는 "이 취소의 수량을 재고로 되돌립니다")
    expect(panel()?.textContent).toContain(ORDER_SETTLEMENT_RESTOCK_UNDECIDED);
    expect(panel()?.textContent).not.toContain('수량을 재고로 되돌립니다');
    expect(panel()?.textContent).not.toContain(ORDER_SETTLEMENT_MATCH_UNCONFIRMED);
    expect(button('주문 정리')).toBeUndefined();
    expect(button('주문 정리 확인')).toBeUndefined();

    // 다시 불러온 미리보기에 막힌 이유가 없으면 실행 버튼이 돌아온다(버전이 같아 상세는 다시 읽지 않는다)
    await click('미리보기 다시 불러오기');
    expect(mockFetch.mock.calls[4]).toEqual(readPreview);
    expect(button('주문 정리')).toBeDefined();
    expect(input()?.value).toBe(reason);
  });

  it('결과를 모를 때 다시 읽은 상세에 주문 정리가 늘었으면 이미 기록됐다고 알린다', async () => {
    mockFetch
      .mockResolvedValueOnce(preview)
      .mockRejectedValueOnce(new ApiError('unknownOutcome', 504, null, null))
      .mockResolvedValueOnce(settled);
    await openAndConfirm();
    await click('주문 정리 확인');

    expect(mockFetch.mock.calls).toEqual([read, readPreview, post(), read]);
    expect(notice()?.textContent).toBe(ORDER_SETTLEMENT_RECORDED);
    expect(notice()?.getAttribute('role')).toBe('status');
  });

  it('쓰기 401 은 확인 단계와 사유를 그대로 두고 다시 로그인하라고 안내한다', async () => {
    mockFetch
      .mockResolvedValueOnce(preview)
      .mockRejectedValueOnce(new ApiError('unauthorized', 401, null, null));
    await openAndConfirm();
    await click('주문 정리 확인');

    expect(container.querySelector('[data-focus="settlement-form-error"]')?.textContent).toBe(
      DECISION_SESSION_EXPIRED,
    );
    expect(button('주문 정리 확인')).toBeDefined();
    expect(input()?.value).toBe(reason);
    expect(mockFetch).toHaveBeenCalledTimes(3);
  });

  it('사유 거절(170)은 칸 아래에 보이고 다시 읽지 않는다', async () => {
    mockFetch
      .mockResolvedValueOnce(preview)
      .mockRejectedValueOnce(new ApiError('server', 400, 'ORDER_170', '처리 사유를 적어 주세요.'));
    await openAndConfirm();
    await click('주문 정리 확인');

    expect(input()?.getAttribute('aria-invalid')).toBe('true');
    expect(panel()?.textContent).toContain('처리 사유를 적어 주세요.');
    expect(document.activeElement).toBe(input());
    expect(mockFetch).toHaveBeenCalledTimes(3);
  });

  it('미리보기 403 은 공통 권한 안내다', async () => {
    mockFetch.mockRejectedValueOnce(new ApiError('forbidden', 403, 'SECURITY_005', null));
    await render(null);
    await click('주문 정리 미리보기');

    expect(panel()?.textContent).toContain('이 기능을 사용할 권한이 없습니다.');
    expect(button('주문 정리')).toBeUndefined();
  });

  it('역할을 모르면(canSettle null) 칸과 미리보기 버튼을 두고 서버 판단에 맡긴다', async () => {
    await render(null);
    expect(button('주문 정리 미리보기')).toBeDefined();
    expect(panel()?.textContent).not.toContain(ORDER_SETTLEMENT_OWNER_ONLY);
    expect(mockFetch.mock.calls).toEqual([read]);
  });

  it('다른 칸의 쓰기로 상세 버전이 바뀌면 실행 버튼을 거두고, 다시 불러오면 상세 → 미리보기 순서로 읽는다', async () => {
    const retryable = { ...stuck, recovery: { ...stuck.recovery, retryable: true } };
    const bumped = { ...retryable, recovery: { ...retryable.recovery, version: 5 } };
    mockFetch
      .mockReset()
      .mockResolvedValueOnce(retryable)
      .mockResolvedValueOnce(preview)
      .mockResolvedValueOnce(bumped)
      .mockResolvedValueOnce({ ...bumped, recovery: { ...bumped.recovery, retryable: false } })
      .mockResolvedValueOnce({ ...preview, version: 5 });
    await render();
    await click('주문 정리 미리보기');
    expect(button('주문 정리')).toBeDefined();

    await click('다시 시도');
    await click('다시 시도 확인');
    expect(mockFetch.mock.calls[2]?.[0]).toBe(`${detailPath}/retries`);
    expect(panel()?.textContent).toContain('처리 상황이 바뀌었습니다');
    expect(button('주문 정리')).toBeUndefined();
    expect(input()).toBeNull();

    await click('미리보기 다시 불러오기');
    expect(mockFetch.mock.calls.slice(3)).toEqual([read, readPreview]);
    expect(panel()?.textContent).not.toContain('처리 상황이 바뀌었습니다');
    expect(button('주문 정리')).toBeDefined();
  });

  it('미리보기가 상세보다 새로우면 다시 불러오기가 상세를 먼저 읽어 실행 버튼을 되살린다', async () => {
    mockFetch
      .mockResolvedValueOnce({ ...preview, version: 5 })
      .mockResolvedValueOnce({ ...stuck, recovery: { ...stuck.recovery, version: 5 } })
      .mockResolvedValueOnce({ ...preview, version: 5 })
      .mockResolvedValueOnce(settled);
    await render();
    await click('주문 정리 미리보기');
    expect(panel()?.textContent).toContain('처리 상황이 바뀌었습니다');
    expect(button('주문 정리')).toBeUndefined();

    await click('미리보기 다시 불러오기');
    expect(mockFetch.mock.calls).toEqual([read, readPreview, read, readPreview]);
    expect(button('주문 정리')).toBeDefined();

    await type(reason);
    await click('주문 정리');
    await click('주문 정리 확인');
    expect(mockFetch.mock.calls[4]).toEqual(post(5));
  });

  it('보내는 중 확인을 다시 눌러도 한 번만 보낸다', async () => {
    let resolve!: (claim: ClaimDetail) => void;
    mockFetch.mockResolvedValueOnce(preview).mockReturnValueOnce(
      new Promise<ClaimDetail>((complete) => {
        resolve = complete;
      }),
    );
    await openAndConfirm();
    await click('주문 정리 확인');
    expect(button('보내는 중…')?.getAttribute('aria-disabled')).toBe('true');
    await click('보내는 중…');
    await click('미리보기 다시 불러오기');
    expect(mockFetch.mock.calls).toEqual([read, readPreview, post()]);

    await act(async () => resolve(settled));
    expect(notice()?.textContent).toBe(ORDER_SETTLEMENT_DONE_RESTOCK);
    expect(mockFetch).toHaveBeenCalledTimes(3);
  });

  it('결과를 모르고 기록도 늘지 않았는데 아직 정리 대상이면 미리보기를 다시 읽는다', async () => {
    mockFetch
      .mockResolvedValueOnce(preview)
      .mockRejectedValueOnce(new ApiError('network', null, null, null))
      .mockResolvedValueOnce(stuck)
      .mockResolvedValueOnce(preview);
    await openAndConfirm();
    await click('주문 정리 확인');

    expect(mockFetch.mock.calls).toEqual([read, readPreview, post(), read, readPreview]);
    expect(notice()?.textContent).toBe(ORDER_SETTLEMENT_UNKNOWN);
    expect(notice()?.getAttribute('role')).toBe('alert');
    expect(button('주문 정리')).toBeDefined();
    expect(input()?.value).toBe(reason);
  });

  it('쓰기 403 뒤에는 권한 안내로 포커스를 옮긴다', async () => {
    mockFetch
      .mockResolvedValueOnce(preview)
      .mockRejectedValueOnce(new ApiError('forbidden', 403, 'SECURITY_005', null));
    await openAndConfirm();
    await click('주문 정리 확인');

    const deniedNotice = container.querySelector('[data-focus="settlement-denied"]');
    expect(deniedNotice?.textContent).toContain('이 기능을 사용할 권한이 없습니다.');
    expect(document.activeElement).toBe(deniedNotice);
    expect(mockFetch).toHaveBeenCalledTimes(3);
  });
  it('반품 클레임은 반품 문구 · 반품 차감 · 반품 안내를 보이고 반품 정리 방법을 그대로 보낸다', async () => {
    mockFetch
      .mockReset()
      .mockResolvedValueOnce(stuckReturn)
      .mockResolvedValueOnce(returnPreview)
      .mockResolvedValueOnce({ ...settled, type: stuckReturn.type });
    await render();
    expect(panel()?.textContent).toContain('멈춘 반품을 정리합니다');
    expect(panel()?.textContent).not.toContain('멈춘 취소');

    await click('주문 정리 미리보기');
    const rows = [...panel()!.querySelectorAll('dt')].map((dt) => [
      dt.textContent,
      dt.nextElementSibling?.textContent,
    ]);
    expect(rows).toContainEqual(['정리 방법', '반품 완료 처리주문을 반품 완료로 바꿉니다']);
    expect(rows).toContainEqual(['재고 복원', '이 반품의 수량을 재고로 되돌립니다']);
    expect(rows).toContainEqual(['반품 차감 합', '3,000원']);
    expect(rows).toContainEqual(['있어야 할 환불 합', '27,000원']);
    expect(panel()?.textContent).toContain('수동 재고 조정 확인');
    expect(panel()?.textContent).toContain('합성 수동 재고 설명');
    expect(panel()?.textContent).not.toContain('이 취소의');

    await type(reason);
    await click('주문 정리');
    const group = container.querySelector('[role="group"]');
    expect(group?.textContent).toContain('반품 요청 → 반품 완료');
    expect(group?.textContent).toContain('정리하면 이 반품의 수량을 재고로 되돌립니다');

    await click('주문 정리 확인');
    expect(mockFetch.mock.calls.at(-1)).toEqual([
      settlementPath,
      {
        method: 'POST',
        json: {
          expectedVersion: 4,
          expectedOrderStatus: 'RETURN_REQUESTED',
          expectedAction: 'COMPLETE_RETURN',
          reason,
        },
      },
    ]);
    expect(notice()?.textContent).toBe(ORDER_SETTLEMENT_DONE_RESTOCK);
  });

  it('재고로 되돌리지 않는 반품은 restoresStock 을 따라 재고를 되돌리지 않는다고 보인다', async () => {
    mockFetch
      .mockReset()
      .mockResolvedValueOnce(stuckReturn)
      .mockResolvedValueOnce({
        ...returnPreview,
        restoresStock: false,
        notices: [metadata('RETURN_NOT_RESTOCKED', '재고 미복원 반품', '합성 미복원 설명')],
      })
      .mockResolvedValueOnce({ ...settled, type: stuckReturn.type });
    await render();
    await click('주문 정리 미리보기');
    expect(panel()?.textContent).toContain('재고를 되돌리지 않습니다');
    expect(panel()?.textContent).not.toContain('수량을 재고로 되돌립니다');
    expect(panel()?.textContent).toContain('재고 미복원 반품');

    await type(reason);
    await click('주문 정리');
    expect(container.querySelector('[role="group"]')?.textContent).toContain(
      '재고는 되돌리지 않습니다.',
    );

    await click('주문 정리 확인');
    expect(notice()?.textContent).toBe(ORDER_SETTLEMENT_DONE);
  });

  it('반품 클레임이 막히면(정리 방법 없음) restoresStock 을 따르지 않고 재고 판단을 하지 않았다고 보인다', async () => {
    mockFetch
      .mockReset()
      .mockResolvedValueOnce(stuckReturn)
      .mockResolvedValueOnce({
        ...returnPreview,
        action: null,
        settleable: false,
        blocker: metadata('REFUND_TOTAL_MISMATCH', '환불 합계 불일치', '합성 불일치 설명'),
        refundCheck: { ...returnPreview.refundCheck, expectedSettledRefund: null, matched: false },
      });
    await render();
    await click('주문 정리 미리보기');
    const rows = [...panel()!.querySelectorAll('dt')].map((dt) => [
      dt.textContent,
      dt.nextElementSibling?.textContent,
    ]);
    expect(rows).toContainEqual(['재고 복원', ORDER_SETTLEMENT_RESTOCK_UNDECIDED]);
    expect(panel()?.textContent).toContain('지금 정리할 수 없습니다 — 환불 합계 불일치');
    expect(panel()?.textContent).not.toContain('수량을 재고로 되돌립니다');
    expect(button('주문 정리')).toBeUndefined();
  });

  it('반품 차감 합 행은 이 클레임의 승인 차감이 아니라 refundCheck.returnDeduction 을 보인다', async () => {
    mockFetch
      .mockReset()
      .mockResolvedValueOnce(stuckReturn)
      .mockResolvedValueOnce({
        ...returnPreview,
        refundCheck: {
          ...returnPreview.refundCheck,
          returnDeduction: { amount: 5000, currency: 'KRW' },
        },
      });
    await render();
    await click('주문 정리 미리보기');
    const rows = [...panel()!.querySelectorAll('dt')].map((dt) => [
      dt.textContent,
      dt.nextElementSibling?.textContent,
    ]);
    expect(stuckReturn.returnApproval?.deduction.amount).toBe(3000);
    expect(rows).toContainEqual(['반품 차감 합', '5,000원']);
    expect(rows).not.toContainEqual(['반품 차감 합', '3,000원']);
  });

  it('일부 반품이라 있어야 할 환불 합이 없고 상한 대조가 맞으면 "미산정" 대신 상한 대조로 보인다', async () => {
    mockFetch
      .mockReset()
      .mockResolvedValueOnce(stuckReturn)
      .mockResolvedValueOnce({
        ...returnPreview,
        action: metadata('RESUME_DELIVERED', '배송 완료로 되돌림'),
        nextOrderStatus: metadata('DELIVERED', '배송 완료'),
        refundCheck: {
          ...returnPreview.refundCheck,
          settledRefund: { amount: 10000, currency: 'KRW' },
          expectedSettledRefund: null,
          matched: true,
        },
      });
    await render();
    await click('주문 정리 미리보기');
    const text = panel()?.textContent ?? '';
    expect(text).toContain(ORDER_SETTLEMENT_PARTIAL_RETURN_CAP);
    expect(text).not.toContain('미산정');
    expect(text).toContain('맞습니다');
    expect(text).not.toContain(ORDER_SETTLEMENT_MATCH_UNCONFIRMED);
  });

  it('반품 차감이 있어도 대조가 맞지 않으면 있어야 할 환불 합은 "미산정" 그대로다', async () => {
    mockFetch
      .mockReset()
      .mockResolvedValueOnce(stuckReturn)
      .mockResolvedValueOnce({
        ...returnPreview,
        refundCheck: { ...returnPreview.refundCheck, expectedSettledRefund: null, matched: false },
      });
    await render();
    await click('주문 정리 미리보기');
    const text = panel()?.textContent ?? '';
    expect(text).toContain('미산정');
    expect(text).not.toContain(ORDER_SETTLEMENT_PARTIAL_RETURN_CAP);
  });

  it('반품 차감이 없으면(취소 · 반품 없음) 반품 차감 행을 두지 않는다', async () => {
    mockFetch.mockResolvedValueOnce({
      ...preview,
      refundCheck: { ...preview.refundCheck, returnDeduction: null },
    });
    await render();
    await click('주문 정리 미리보기');
    expect(panel()?.textContent).not.toContain('반품 차감');
    expect(panel()?.textContent).toContain('미산정');
  });
});
