// @vitest-environment jsdom
import { ApiError, apiFetch } from '@cf/api-client';
import { act, useState, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ClaimDetail } from '@/lib/claim/types';
import { ClaimDecisions } from './ClaimDecisions';
import { ClaimDetailScreen } from './ClaimDetailScreen';
import { ClaimDetailView } from './ClaimDetailView';

vi.mock('@cf/api-client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@cf/api-client')>()),
  apiFetch: vi.fn(),
}));
vi.mock('next/link', () => ({
  default: ({ children, ...props }: ComponentProps<'a'>) => <a {...props}>{children}</a>,
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));

const metadata = (code: string, name: string) => ({ code, name, description: '' });

const initial: ClaimDetail = {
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
    cancellationRejectable: false,
    lastDecision: null,
    version: 4,
  },
  returnApproval: null,
  returnDecision: null,
};

const recorded: ClaimDetail = {
  ...initial,
  status: metadata('REFUNDED', '환불 완료'),
  recovery: { ...initial.recovery, refundConfirmable: false, version: 5 },
  refundConfirmation: {
    outcome: metadata('RECORDED', '기록 완료'),
    channel: metadata('OFF_PG', '계좌 송금으로 확인'),
  },
};

function Detail({ onReload }: { onReload: () => void }) {
  const [claim, setClaim] = useState(initial);
  return (
    <>
      <ClaimDetailView claim={claim} />
      <ClaimDecisions claim={claim} canSettle onUpdated={setClaim} onReload={onReload} />
    </>
  );
}

describe('수동 환불 확정 경로', () => {
  let container: HTMLDivElement;
  let root: Root;
  const onReload = vi.fn();

  const button = (label: string) =>
    [...container.querySelectorAll('button')].find((item) => item.textContent === label)!;
  const radio = (value: string) =>
    container.querySelector<HTMLInputElement>(`input[value="${value}"]`)!;
  const reason = () => container.querySelector<HTMLInputElement>('[data-focus="decision-reason"]')!;
  const click = (target: HTMLElement) => act(async () => target.click());

  async function open() {
    await act(async () => root.render(<Detail onReload={onReload} />));
    await click(button('환불 완료로 확정'));
  }

  async function enterReason() {
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(
        reason(),
        '  합성 환불 내역 확인  ',
      );
      reason().dispatchEvent(new Event('input', { bubbles: true }));
    });
  }

  beforeEach(() => {
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    vi.mocked(apiFetch).mockReset();
    onReload.mockClear();
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
  });

  afterEach(async () => {
    await act(async () => root.unmount());
    container.remove();
    vi.unstubAllGlobals();
  });

  it('선택은 비어 있고 미선택은 차단한다. 연타는 한 번만 보내며 서버 경로를 표시한다', async () => {
    vi.mocked(apiFetch).mockResolvedValue(recorded);
    await open();
    expect(radio('PG').checked).toBe(false);
    expect(radio('OFF_PG').checked).toBe(false);
    await enterReason();
    await click(button('환불 완료로 확정 확인'));
    expect(container.textContent).toContain('실제로 환불한 경로를 선택해 주세요.');
    expect(apiFetch).not.toHaveBeenCalled();
    const unselectedConfirm = button('환불 완료로 확정 확인');
    unselectedConfirm.focus();
    await click(unselectedConfirm);
    expect(document.activeElement).toBe(radio('PG'));

    await click(radio('PG'));
    const confirm = button('환불 완료로 확정 확인');
    await act(async () => {
      confirm.click();
      confirm.click();
    });
    expect(apiFetch).toHaveBeenCalledExactlyOnceWith('/api/v1/admin/claims/7/refund-confirmation', {
      method: 'POST',
      json: { expectedVersion: 4, reason: '합성 환불 내역 확인', channel: 'PG' },
    });
    expect(container.textContent).toContain('확정된 환불 경로');
    expect(container.textContent).toContain('계좌 송금으로 확인');
    expect(container.textContent).toContain('중복 환불 여부');
    expect(onReload).not.toHaveBeenCalled();
  });

  it('확인 불가 뒤에는 같은 입력으로 운영자가 직접 확정을 다시 요청한다', async () => {
    vi.mocked(apiFetch)
      .mockRejectedValueOnce(new ApiError('unavailable', 503, 'ORDER_063', null))
      .mockResolvedValueOnce(recorded);
    await open();
    await enterReason();
    await click(radio('OFF_PG'));
    await click(button('환불 완료로 확정 확인'));

    expect(container.querySelector('[role="alert"]')?.textContent).toContain('같은 경로와 사유');
    expect(radio('OFF_PG').checked).toBe(true);
    expect(reason().value).toBe('  합성 환불 내역 확인  ');
    expect(apiFetch).toHaveBeenCalledExactlyOnceWith('/api/v1/admin/claims/7/refund-confirmation', {
      method: 'POST',
      json: { expectedVersion: 4, reason: '합성 환불 내역 확인', channel: 'OFF_PG' },
    });
    await click(button('환불 완료로 확정 확인'));
    expect(vi.mocked(apiFetch).mock.calls[1]).toEqual(vi.mocked(apiFetch).mock.calls[0]);
  });

  it('결제사에서 이미 환불됐으면 클레임 반영과 중복 환불 확인을 안내한다', async () => {
    vi.mocked(apiFetch).mockResolvedValue({
      ...recorded,
      refundConfirmation: {
        outcome: metadata('ALREADY_REFUNDED', '결제사 환불 이미 완료'),
        channel: null,
      },
    });
    await open();
    await enterReason();
    await click(radio('OFF_PG'));
    await click(button('환불 완료로 확정 확인'));

    expect(container.textContent).toContain('결제사에서 이미 처리한 환불을 클레임에 반영했습니다.');
    expect(container.textContent).toContain('중복 환불 여부를 확인해 주세요.');
    expect(container.textContent).not.toContain('확정된 환불 경로');
  });

  it('재시도 결과 미확인 시 상세 조회가 끝날 때까지 쓰기를 막고 새 버전을 다시 확인한다', async () => {
    const waiting: ClaimDetail = {
      ...initial,
      recovery: {
        ...initial.recovery,
        situation: metadata('REFUND_WAITING', '다른 환불 처리 대기'),
        retryable: true,
        refundConfirmable: false,
        cancellationRejectable: true,
      },
    };
    const refreshed = { ...waiting, recovery: { ...waiting.recovery, version: 5 } };
    let resolveReload!: (claim: ClaimDetail) => void;
    let rejectRetry!: (cause: ApiError) => void;
    const reload = new Promise<ClaimDetail>((resolve) => {
      resolveReload = resolve;
    });
    const retry = new Promise<ClaimDetail>((_, reject) => {
      rejectRetry = reject;
    });
    vi.mocked(apiFetch)
      .mockResolvedValueOnce(waiting)
      .mockReturnValueOnce(retry)
      .mockReturnValueOnce(reload)
      .mockResolvedValueOnce(refreshed);
    await act(async () => {
      root.render(<ClaimDetailScreen claimId="7" canSettle canManageOrders showPayments />);
    });
    expect(container.querySelector('a[href="/payments?orderId=2"]')).not.toBeNull();

    await click(button('취소 거절'));
    await enterReason();
    await click(button('다시 시도'));
    const confirmRetry = button('다시 시도 확인');
    await act(async () => {
      confirmRetry.click();
      confirmRetry.click();
      button('취소 거절 확인').click();
    });
    expect(apiFetch).toHaveBeenCalledTimes(2);
    expect(vi.mocked(apiFetch).mock.calls[1]).toEqual([
      '/api/v1/admin/claims/7/retries',
      { method: 'POST', json: { expectedVersion: 4 } },
    ]);

    await act(async () => rejectRetry(new ApiError('unknownOutcome', 504, null, null)));
    expect(vi.mocked(apiFetch).mock.calls[2]).toEqual([
      '/api/v1/admin/claims/7',
      { cache: 'no-store' },
    ]);
    expect(button('취소 거절 확인').getAttribute('aria-disabled')).toBe('true');
    await click(button('취소 거절 확인'));
    expect(apiFetch).toHaveBeenCalledTimes(3);
    expect(container.textContent).toContain('다시 시도 결과를 확인하지 못했습니다.');

    await act(async () => resolveReload(refreshed));
    expect(button('취소 거절 확인')).toBeUndefined();
    expect(apiFetch).toHaveBeenCalledTimes(3);
    await click(button('다시 시도'));
    await click(button('다시 시도 확인'));
    expect(vi.mocked(apiFetch).mock.calls[3]).toEqual([
      '/api/v1/admin/claims/7/retries',
      { method: 'POST', json: { expectedVersion: 5 } },
    ]);
    expect(container.querySelector('[role="alert"]')?.textContent).toContain('다른 환불 처리 대기');
  });

  it('서버가 대표 관리자 권한을 거절하면 기존 권한 안내를 표시한다', async () => {
    vi.mocked(apiFetch).mockRejectedValueOnce(new ApiError('forbidden', 403, 'SECURITY_005', null));
    await open();
    await enterReason();
    await click(radio('OFF_PG'));
    await click(button('환불 완료로 확정 확인'));

    expect(container.querySelector('[role="status"]')?.textContent).toContain(
      '이 기능을 사용할 권한이 없습니다.',
    );
    expect(container.textContent).not.toContain('확정된 환불 경로');
  });

  it('버전 충돌에서 선택한 경로를 결과로 표시하지 않는다', async () => {
    vi.mocked(apiFetch).mockRejectedValueOnce(
      new ApiError('conflict', 409, 'ORDER_037', '다시 확인해 주세요.'),
    );
    await open();
    await enterReason();
    await click(radio('OFF_PG'));
    await click(button('환불 완료로 확정 확인'));

    expect(onReload).toHaveBeenCalledOnce();
    expect(container.textContent).not.toContain('확정된 환불 경로');
    expect(container.textContent).not.toContain('환불 완료로 기록했습니다.');

    await click(button('환불 완료로 확정'));
    expect(radio('PG').checked).toBe(false);
    expect(radio('OFF_PG').checked).toBe(false);
  });
});
