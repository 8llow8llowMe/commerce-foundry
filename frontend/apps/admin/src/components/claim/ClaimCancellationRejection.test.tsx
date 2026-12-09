// @vitest-environment jsdom
import { ApiError, apiFetch } from '@cf/api-client';
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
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
    refundConfirmable: true,
    completable: false,
    cancellationRejectable: true,
    lastDecision: null,
    version: 4,
  },
  returnApproval: null,
  returnDecision: null,
};
const detail = '/api/v1/admin/claims/7';
const reason = '합성 결제 내역에서 환불 없음 확인';
const lastDecision = { reason, decidedAt: '2026-11-01T00:02:00Z' };
const rejected: ClaimDetail = {
  ...candidate,
  status: metadata('REJECTED', '거절'),
  recovery: {
    ...candidate.recovery,
    situation: metadata('NO_ACTION', '처리할 일 없음'),
    refundConfirmable: false,
    cancellationRejectable: false,
    lastDecision,
    version: 5,
  },
  decisionHistory: [{ ...lastDecision, kind: 'CANCELLATION_REJECTION' }],
};
const unavailable = () => new ApiError('unavailable', 503, 'ORDER_054', null);

function deferredDetail() {
  let resolve!: (claim: ClaimDetail) => void;
  const promise = new Promise<ClaimDetail>((complete) => {
    resolve = complete;
  });
  return { promise, resolve };
}

describe('취소 거절의 상세 결과 확인', () => {
  let container: HTMLDivElement;
  let root: Root;
  const mockFetch = vi.mocked(apiFetch);
  const button = (label: string) =>
    [...container.querySelectorAll('button')].find((item) => item.textContent === label);
  const click = (label: string) => act(async () => button(label)!.click());
  const input = () => container.querySelector<HTMLInputElement>('[data-focus="decision-reason"]')!;
  const alert = () => container.querySelector('[data-focus="decision-notice"]');

  async function open() {
    await act(async () => root.render(<ClaimDetailScreen claimId="7" canSettle canManageOrders />));
    await click('취소 거절');
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(
        input(),
        reason,
      );
      input().dispatchEvent(new Event('input', { bubbles: true }));
    });
  }

  beforeEach(() => {
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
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

  it.each([
    { name: '응답 유실', error: new ApiError('unknownOutcome', 504, null, null), result: rejected },
    {
      name: '버전 충돌과 과거 결정',
      error: new ApiError('conflict', 409, 'ORDER_037', null),
      result: { ...rejected, decisionHistory: [] },
    },
  ])(
    '$name 뒤 서버 상세에서 거절 기록을 확인하면 추가 쓰기를 하지 않는다',
    async ({ error, result }) => {
      const reload = deferredDetail();
      mockFetch.mockRejectedValueOnce(error).mockReturnValueOnce(reload.promise);

      await open();
      expect(container.textContent).toContain(
        '결제사 조회가 지원되지 않거나 조회 전에 요청이 차단될 수 있습니다.',
      );
      expect(container.textContent).toContain('전체 주문 취소를 거절하면');
      button('취소 거절 확인')?.focus();
      await click('취소 거절 확인');

      expect(mockFetch.mock.calls).toEqual([
        [detail, { cache: 'no-store' }],
        [
          `${detail}/cancellation-rejection`,
          { method: 'POST', json: { expectedVersion: 4, reason } },
        ],
        [detail, { cache: 'no-store' }],
      ]);
      expect(alert()?.textContent).toContain('클레임 상세의 처리 상태와 마지막 운영자 결정');
      expect(document.activeElement).toBe(alert());
      expect(button('취소 거절')?.getAttribute('aria-disabled')).toBe('true');
      await click('취소 거절');
      await click('환불 완료로 확정');
      expect(button('취소 거절 확인')).toBeUndefined();
      expect(button('환불 완료로 확정 확인')).toBeUndefined();
      expect(mockFetch).toHaveBeenCalledTimes(3);

      await act(async () => reload.resolve(result));
      expect(alert()?.getAttribute('role')).toBe('status');
      expect(alert()?.textContent).toBe('취소 거절이 이미 기록됐습니다.');
      expect(document.activeElement).toBe(alert());
      expect(container.textContent).toContain(reason);
      expect(button('취소 거절')).toBeUndefined();
      expect(mockFetch).toHaveBeenCalledTimes(3);
    },
  );

  it('결제 확인 장애 뒤 같은 후보를 재조회하고 사유를 보존해 명시적 재시도만 보낸다', async () => {
    const reload = deferredDetail();
    mockFetch
      .mockRejectedValueOnce(unavailable())
      .mockReturnValueOnce(reload.promise)
      .mockResolvedValueOnce(rejected);

    await open();
    await click('취소 거절 확인');
    expect(mockFetch.mock.calls[2]).toEqual([detail, { cache: 'no-store' }]);
    expect(alert()?.textContent).toContain('다시 시도하기 전에 클레임 상세');
    await click('취소 거절');
    expect(mockFetch).toHaveBeenCalledTimes(3);

    await act(async () => reload.resolve(candidate));
    expect(alert()?.textContent).toContain('같은 사유로 취소 거절을 다시 요청할 수 있습니다.');
    expect(mockFetch).toHaveBeenCalledTimes(3);
    await click('취소 거절');
    expect(input().value).toBe(reason);
    await click('취소 거절 확인');
    expect(mockFetch.mock.calls[3]).toEqual(mockFetch.mock.calls[1]);
  });

  it('버전이 바뀐 상세에는 같은 요청 안내 없이 새 버전으로 확인한다', async () => {
    mockFetch
      .mockRejectedValueOnce(unavailable())
      .mockResolvedValueOnce({
        ...candidate,
        recovery: { ...candidate.recovery, version: 5 },
      })
      .mockResolvedValueOnce(rejected);

    await open();
    await click('취소 거절 확인');
    expect(alert()?.textContent).not.toContain('같은 사유로 취소 거절');
    expect(mockFetch).toHaveBeenCalledTimes(3);

    await click('취소 거절');
    await click('취소 거절 확인');
    expect(mockFetch.mock.calls[3]).toEqual([
      `${detail}/cancellation-rejection`,
      { method: 'POST', json: { expectedVersion: 5, reason } },
    ]);
  });

  it('상세에 다른 종류의 결정만 있을 때 취소 거절을 기록했다고 안내하지 않는다', async () => {
    mockFetch.mockRejectedValueOnce(unavailable()).mockResolvedValueOnce({
      ...rejected,
      decisionHistory: [{ ...lastDecision, kind: 'REFUND_CONFIRMATION' }],
    });

    await open();
    await click('취소 거절 확인');

    expect(alert()?.getAttribute('role')).toBe('alert');
    expect(alert()?.textContent).not.toContain('이미 기록됐습니다');
    expect(alert()?.textContent).not.toContain('같은 사유로 취소 거절');
    expect(button('취소 거절')).toBeUndefined();
    expect(mockFetch).toHaveBeenCalledTimes(3);
  });

  it('상세의 재조회가 실패하면 기존 조회 복구 화면에서 다시 불러온다', async () => {
    mockFetch
      .mockRejectedValueOnce(new ApiError('network', null, null, null))
      .mockRejectedValueOnce(new ApiError('network', null, null, null))
      .mockResolvedValueOnce(rejected);

    await open();
    await click('취소 거절 확인');
    expect(button('취소 거절')).toBeUndefined();
    expect(document.activeElement).toBe(container.querySelector('[role="alert"]'));
    await click('다시 불러오기');
    expect(mockFetch.mock.calls[3]).toEqual([detail, { cache: 'no-store' }]);
    expect(button('취소 거절')).toBeUndefined();
    expect(container.textContent).toContain(reason);
  });
});
