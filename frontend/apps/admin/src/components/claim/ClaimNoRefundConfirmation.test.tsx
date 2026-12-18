// @vitest-environment jsdom
import { ApiError, apiFetch } from '@cf/api-client';
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  NO_REFUND_ACK_REQUIRED,
  NO_REFUND_CHECK_UNAVAILABLE,
  NO_REFUND_DISABLED,
  NO_REFUND_DONE,
  NO_REFUND_MEMO_CHANGED,
  NO_REFUND_MEMO_REQUIRED,
  NO_REFUND_RETRY_SAME_MEMO,
  NO_REFUND_UNKNOWN,
  readSentNoRefundMemo,
} from '@/lib/claim/no-refund';
import type { ClaimDetail } from '@/lib/claim/types';
import { ClaimDetailScreen } from './ClaimDetailScreen';

vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch: vi.fn(),
}));
vi.mock('next/link', () => ({
  default: ({ children, ...props }: ComponentProps<'a'>) => <a {...props}>{children}</a>,
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));

const metadata = (code: string, name: string) => ({ code, name, description: '' });
const candidate: ClaimDetail = {
  claimId: '7',
  orderId: '2',
  requestedAt: '2026-11-01T00:00:00Z',
  type: metadata('CANCELLATION', '결제 후 취소'),
  status: metadata('REFUND_FAILED', '환불 실패'),
  expectedRefund: { amount: 12400, currency: 'KRW' },
  items: [],
  recovery: {
    situation: metadata('REFUND_REJECTED', '환불 거절'),
    nextAutomaticAttemptAt: null,
    retryable: false,
    refundConfirmable: false,
    completable: false,
    cancellationRejectable: true,
    lastDecision: null,
    version: 4,
  },
  returnApproval: null,
  returnDecision: null,
};
/** 앞뒤 공백까지 그대로 보내야 한다 */
const memo = ' 합성 결제사 관리자 화면에서 이 취소의 환불 내역 없음 확인 ';
const lastDecision = { reason: memo, decidedAt: '2026-11-01T00:02:00Z' };
const rejected: ClaimDetail = {
  ...candidate,
  status: metadata('REJECTED', '거절'),
  recovery: {
    ...candidate.recovery,
    situation: metadata('NO_ACTION', '처리할 일 없음'),
    cancellationRejectable: false,
    lastDecision,
    version: 5,
  },
  decisionHistory: [{ ...lastDecision, kind: 'CANCELLATION_REJECTION' }],
};
const detail = '/api/v1/admin/claims/7';
const noRefundPath = `${detail}/no-refund-confirmation`;
const unverifiable = '합성 안내: 환불 없음 수동 확정으로 거절해 주세요.';
const order078 = () => new ApiError('conflict', 409, 'ORDER_078', unverifiable);
const body = (expectedVersion: number, reason = memo) => ({
  method: 'POST',
  json: { expectedVersion, reason, evidenceSource: 'PG_CONSOLE', irreversibleAcknowledged: true },
});

describe("'환불 없음' 수동 확정", () => {
  let container: HTMLDivElement;
  let root: Root;
  const mockFetch = vi.mocked(apiFetch);
  const button = (label: string) =>
    [...container.querySelectorAll('button')].find((item) => item.textContent === label);
  const click = (label: string) => act(async () => button(label)!.click());
  const memoField = () =>
    container.querySelector<HTMLTextAreaElement>('[data-focus="no-refund-memo"]');
  const ack = () => container.querySelector<HTMLInputElement>('[data-focus="no-refund-ack"]')!;
  const notice = () => container.querySelector('[data-focus="decision-notice"]');
  const formError = () => container.querySelector('[data-focus="no-refund-form-error"]');
  const noRefundCalls = () => mockFetch.mock.calls.filter(([path]) => path === noRefundPath);

  async function type(field: HTMLTextAreaElement | HTMLInputElement, value: string) {
    await act(async () => {
      const prototype = Object.getPrototypeOf(field) as object;
      Object.getOwnPropertyDescriptor(prototype, 'value')?.set?.call(field, value);
      field.dispatchEvent(new Event('input', { bubbles: true }));
    });
  }

  async function render(canSettle: boolean | null = true) {
    await act(async () =>
      root.render(<ClaimDetailScreen claimId="7" canSettle={canSettle} canManageOrders />),
    );
  }

  /** 일반 취소 거절 → 409 ORDER_078 → 폼이 열린다 */
  async function unlock() {
    mockFetch.mockRejectedValueOnce(order078());
    await render();
    await click('취소 거절');
    await type(
      container.querySelector<HTMLInputElement>('[data-focus="decision-reason"]')!,
      '합성 사유',
    );
    await click('취소 거절 확인');
  }

  async function fillAndConfirm(value = memo) {
    await type(memoField()!, value);
    if (!ack().checked) await act(async () => ack().click());
    await click("'환불 없음'으로 확정");
    await click("'환불 없음'으로 확정 확인");
  }

  beforeEach(() => {
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    window.sessionStorage.clear();
    mockFetch.mockReset().mockResolvedValueOnce(candidate);
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
  });

  afterEach(async () => {
    await act(async () => root.unmount());
    container.remove();
    vi.unstubAllGlobals();
  });

  it('078 을 받기 전에는 폼이 없다', async () => {
    await render();
    expect(memoField()).toBeNull();
    expect(container.textContent).not.toContain("'환불 없음'으로 확정");
  });

  it('078 이면 서버 안내를 보이고 폼을 열어 메모 칸으로 옮긴다 — 메모를 다듬지 않고 보낸다', async () => {
    await unlock();
    expect(notice()?.textContent).toBe(unverifiable);
    expect(notice()?.getAttribute('role')).toBe('status');
    expect(document.activeElement).toBe(memoField());
    expect(container.textContent).toContain('결제사 관리자 화면');
    expect(container.textContent).toContain('고객 개인정보 · 계좌번호 · 결제키는 적지 마세요');
    expect(container.textContent).toContain('결제사 관리자 화면에서 환불하지 않는다');

    mockFetch.mockResolvedValueOnce(rejected);
    await fillAndConfirm();

    expect(noRefundCalls()).toEqual([[noRefundPath, body(4)]]);
    expect(notice()?.textContent).toBe(NO_REFUND_DONE);
    expect(document.activeElement).toBe(notice());
    expect(memoField()).toBeNull();
    expect(readSentNoRefundMemo('7')).toBeNull();
  });

  it('메모 · 되돌릴 수 없음 확인이 없으면 확인 단계를 열지 않는다', async () => {
    await unlock();
    await click("'환불 없음'으로 확정");
    expect(container.textContent).toContain(NO_REFUND_MEMO_REQUIRED);
    expect(document.activeElement).toBe(memoField());

    await type(memoField()!, memo);
    await click("'환불 없음'으로 확정");
    expect(container.textContent).toContain(NO_REFUND_ACK_REQUIRED);
    expect(document.activeElement).toBe(ack());
    expect(button("'환불 없음'으로 확정 확인")).toBeUndefined();
    expect(noRefundCalls()).toEqual([]);
  });

  it('080 이면 메모를 남기고 같은 메모로만 다시 보내게 한다 — 새로고침 뒤에도 다시 채운다', async () => {
    await unlock();
    mockFetch.mockRejectedValueOnce(new ApiError('unavailable', 503, 'ORDER_080', '서버 원문'));
    await fillAndConfirm();

    expect(formError()?.textContent).toBe(NO_REFUND_CHECK_UNAVAILABLE);
    expect(document.activeElement).toBe(formError());
    expect(memoField()?.value).toBe(memo);
    expect(container.textContent).toContain(NO_REFUND_RETRY_SAME_MEMO);
    expect(readSentNoRefundMemo('7')).toBe(memo);
    // 다시 읽지 않는다 — 서버는 거절하지 않았다
    expect(mockFetch).toHaveBeenCalledTimes(3);

    await type(memoField()!, `${memo}수정`);
    expect(container.textContent).toContain(NO_REFUND_MEMO_CHANGED);
    await click('보낸 메모로 되돌리기');
    expect(memoField()?.value).toBe(memo);

    // 새로고침 — 078 없이도 남은 메모로 폼이 열린다
    await act(async () => root.unmount());
    root = createRoot(container);
    mockFetch.mockResolvedValueOnce(candidate).mockResolvedValueOnce(rejected);
    await render();
    expect(memoField()?.value).toBe(memo);
    await act(async () => ack().click());
    await click("'환불 없음'으로 확정");
    await click("'환불 없음'으로 확정 확인");
    expect(noRefundCalls()).toEqual([
      [noRefundPath, body(4)],
      [noRefundPath, body(4)],
    ]);
    expect(readSentNoRefundMemo('7')).toBeNull();
  });

  it.each([
    { name: '버전 충돌', error: () => new ApiError('conflict', 409, 'ORDER_037', '서버') },
    { name: '서버 오류', error: () => new ApiError('server', 500, 'COMMON_500', '서버') },
  ])('$name 이면 상세를 다시 읽고 같은 메모를 새 버전으로 다시 보낼 수 있다', async ({ error }) => {
    await unlock();
    const reread = { ...candidate, recovery: { ...candidate.recovery, version: 5 } };
    mockFetch.mockRejectedValueOnce(error()).mockResolvedValueOnce(reread);
    await fillAndConfirm();

    expect(mockFetch.mock.calls.at(-1)).toEqual([detail, { cache: 'no-store' }]);
    expect(notice()?.textContent).toBe(NO_REFUND_UNKNOWN);
    expect(memoField()?.value).toBe(memo);
    expect(readSentNoRefundMemo('7')).toBe(memo);

    mockFetch.mockResolvedValueOnce(rejected);
    await click("'환불 없음'으로 확정");
    await click("'환불 없음'으로 확정 확인");
    expect(noRefundCalls().at(-1)).toEqual([noRefundPath, body(5)]);
    expect(notice()?.textContent).toBe(NO_REFUND_DONE);
  });

  it('다시 읽은 상세에 거절이 기록돼 있으면 더 보내지 않고 메모를 지운다', async () => {
    await unlock();
    mockFetch
      .mockRejectedValueOnce(new ApiError('unknownOutcome', 504, null, null))
      .mockResolvedValueOnce(rejected);
    await fillAndConfirm();

    expect(notice()?.textContent).toBe('취소 거절이 이미 기록됐습니다.');
    expect(memoField()).toBeNull();
    expect(readSentNoRefundMemo('7')).toBeNull();
    expect(noRefundCalls()).toHaveLength(1);
  });

  it.each([
    [
      'ORDER_079',
      409,
      'conflict',
      '합성 079 안내 — 같은 메모로 다시',
      '합성 079 안내 — 같은 메모로 다시',
    ],
    ['ORDER_081', 503, 'unavailable', '서버 원문', NO_REFUND_DISABLED],
  ] as const)('%s 는 폼에 안내를 두고 다시 읽지 않는다', async (code, status, kind, raw, shown) => {
    await unlock();
    mockFetch.mockRejectedValueOnce(new ApiError(kind, status, code, raw));
    await fillAndConfirm();

    expect(formError()?.textContent).toBe(shown);
    expect(memoField()?.value).toBe(memo);
    expect(mockFetch).toHaveBeenCalledTimes(3);
    expect(readSentNoRefundMemo('7')).toBeNull();
  });

  it('이미 환불된 건(052)은 기존 안내를 두고 폼을 닫는다', async () => {
    await unlock();
    mockFetch.mockRejectedValueOnce(new ApiError('conflict', 409, 'ORDER_052', '서버'));
    await fillAndConfirm();

    expect(notice()?.textContent).toContain('이미 환불된 건이라 취소를 거절할 수 없습니다.');
    expect(memoField()).toBeNull();
  });

  it('메모 검증 거절은 메모 칸에, 403 은 권한 안내로 보인다', async () => {
    await unlock();
    mockFetch
      .mockRejectedValueOnce(new ApiError('validation', 400, 'ORDER_151', '서버 금지 문자'))
      .mockRejectedValueOnce(new ApiError('forbidden', 403, 'SECURITY_005', null));
    await fillAndConfirm();
    expect(memoField()?.getAttribute('aria-invalid')).toBe('true');
    expect(container.textContent).toContain('서버 금지 문자');

    await click("'환불 없음'으로 확정");
    await click("'환불 없음'으로 확정 확인");
    expect(container.textContent).toContain('이 기능을 사용할 권한이 없습니다.');
    expect(readSentNoRefundMemo('7')).toBeNull();
  });
});
