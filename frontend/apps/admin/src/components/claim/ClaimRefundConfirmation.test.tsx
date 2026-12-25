// @vitest-environment jsdom
import { ApiError, apiFetch } from '@cf/api-client';
import { act, useState, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import ClaimDetailPage from '@/app/(console)/claims/[claimId]/page';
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
vi.mock('next/headers', () => ({ cookies: async () => ({ get: () => undefined }) }));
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

  async function type(target: HTMLInputElement, value: string) {
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(
        target,
        value,
      );
      target.dispatchEvent(new Event('input', { bubbles: true }));
    });
  }

  const enterReason = () => type(reason(), '  합성 환불 내역 확인  ');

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
    vi.restoreAllMocks();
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

  describe('결제사로 대조할 수 없는 환불의 근거(#879)', () => {
    const PATH = '/api/v1/admin/claims/7/refund-confirmation';
    const CONFIRM = '환불 완료로 확정 확인';
    const refundedOn = () =>
      container.querySelector<HTMLInputElement>('[data-focus="decision-refunded-on"]')!;
    const reference = () =>
      container.querySelector<HTMLInputElement>('[data-focus="decision-transfer-reference"]')!;
    const describedText = (target: HTMLInputElement) =>
      (target.getAttribute('aria-describedby') ?? '')
        .split(' ')
        .map((id) => document.getElementById(id)?.textContent ?? '')
        .join(' ');
    const withEvidence = {
      expectedVersion: 4,
      reason: '합성 환불 내역 확인',
      channel: 'OFF_PG',
      refundedOn: '2026-11-02',
      transferReference: 'TEST-0001',
    };
    const sentBody = (call: number) =>
      JSON.stringify((vi.mocked(apiFetch).mock.calls[call]![1] as { json: unknown }).json);

    async function fill(date = '2026-11-02', number = 'TEST-0001') {
      await open();
      await enterReason();
      await click(radio('OFF_PG'));
      await type(refundedOn(), date);
      await type(reference(), number);
    }

    it('결제사 밖 환불을 골랐을 때만 라벨이 붙은 두 칸과 확인 문구를 보인다', async () => {
      await open();
      expect(refundedOn()).toBeNull();
      await click(radio('PG'));
      expect(refundedOn()).toBeNull();
      expect(reference()).toBeNull();

      await click(radio('OFF_PG'));
      expect(refundedOn().labels?.[0]?.textContent).toBe('환불일');
      expect(reference().labels?.[0]?.textContent).toBe('이체 확인번호');
      expect(container.textContent).toContain(
        '결제사 관리자 화면에서 이 취소가 처리되지 않았는지 먼저 확인',
      );
      expect(container.textContent).toContain('계좌번호 · 고객 정보는 입력하지 마세요.');
      expect(container.textContent).toContain('기록한 뒤에는 고칠 수 없습니다.');
      // 잘린 번호가 조용히 기록되지 않게 길이는 검사로만 막는다
      expect(reference().hasAttribute('maxlength')).toBe(false);
    });

    it('두 칸을 채우면 함께 보내고, 비우면 기존 본문과 같다', async () => {
      vi.mocked(apiFetch).mockRejectedValue(
        new ApiError('conflict', 409, 'ORDER_062', '합성 서버 안내'),
      );
      await fill('2026-11-02', ' TEST-0001 ');
      await click(button(CONFIRM));
      expect(vi.mocked(apiFetch).mock.calls[0]).toEqual([
        PATH,
        { method: 'POST', json: withEvidence },
      ]);

      await type(refundedOn(), '');
      await type(reference(), '');
      await click(button(CONFIRM));
      expect(sentBody(1)).toBe(
        '{"expectedVersion":4,"reason":"합성 환불 내역 확인","channel":"OFF_PG"}',
      );
    });

    it('채운 뒤 결제사 환불로 바꾸면 근거를 보내지 않는다', async () => {
      vi.mocked(apiFetch).mockResolvedValue(recorded);
      await fill();
      await click(radio('PG'));
      await click(button(CONFIRM));
      expect(sentBody(0)).toBe(
        '{"expectedVersion":4,"reason":"합성 환불 내역 확인","channel":"PG"}',
      );
    });

    it('한 칸만 채우면 보내지 않고 빈 칸에 오류를 붙여 포커스를 옮긴다', async () => {
      await fill('', 'TEST-0001');
      await click(button(CONFIRM));
      expect(describedText(refundedOn())).toContain('환불일이 비어 있습니다.');
      expect(refundedOn().getAttribute('aria-invalid')).toBe('true');
      expect(reference().hasAttribute('aria-invalid')).toBe(false);
      expect(document.activeElement).toBe(refundedOn());

      await type(refundedOn(), '2026-11-02');
      await type(reference(), '');
      expect(refundedOn().hasAttribute('aria-invalid')).toBe(false);
      await click(button(CONFIRM));
      expect(describedText(reference())).toContain('이체 확인번호가 비어 있습니다.');
      expect(document.activeElement).toBe(reference());
      expect(apiFetch).not.toHaveBeenCalled();
    });

    it('확인번호 형식 오류와 치다 만 날짜는 보내기 전에 막는다', async () => {
      await fill('2026-11-02', 'TEST_0001');
      await click(button(CONFIRM));
      expect(describedText(reference())).toContain('영문 · 숫자 · 하이픈');
      expect(document.activeElement).toBe(reference());

      // 치다 만 날짜는 값이 빈 문자열이다 — 근거 없는 요청으로 보내지 않는다
      await type(reference(), '');
      await type(refundedOn(), '');
      Object.defineProperty(refundedOn(), 'validity', { value: { badInput: true } });
      await click(button(CONFIRM));
      expect(describedText(refundedOn())).toContain('실제 날짜');
      expect(document.activeElement).toBe(refundedOn());
      expect(apiFetch).not.toHaveBeenCalled();
    });

    it.each([
      ['ORDER_180', refundedOn, reference],
      ['ORDER_181', reference, refundedOn],
    ])('%s 는 해당 칸에 서버 문구를 붙이고 입력을 남긴다', async (code, target, other) => {
      vi.mocked(apiFetch).mockRejectedValueOnce(
        new ApiError('validation', 400, code, '합성 칸 오류', [
          { code, field: 'request', message: '합성 칸 오류' },
        ]),
      );
      await fill();
      await click(button(CONFIRM));
      expect(describedText(target())).toContain('합성 칸 오류');
      expect(target().getAttribute('aria-invalid')).toBe('true');
      expect(other().hasAttribute('aria-invalid')).toBe(false);
      expect(document.activeElement).toBe(target());
      expect(refundedOn().value).toBe('2026-11-02');
      expect(reference().value).toBe('TEST-0001');
    });

    it.each([
      ['conflict', 409, 'ORDER_062', '합성 서버 안내', '합성 서버 안내'],
      ['unavailable', 503, 'ORDER_063', null, '환불일과 이체 확인번호를 적었다면 그대로 두세요.'],
    ] as const)(
      '%s %i %s 뒤에는 입력이 남아 같은 본문으로 다시 확정한다',
      async (kind, status, code, message, shown) => {
        vi.mocked(apiFetch)
          .mockRejectedValueOnce(new ApiError(kind, status, code, message))
          .mockResolvedValueOnce(recorded);
        await fill();
        await click(button(CONFIRM));
        expect(container.querySelector('[role="alert"]')?.textContent).toContain(shown);
        expect(radio('OFF_PG').checked).toBe(true);
        expect(refundedOn().value).toBe('2026-11-02');
        expect(reference().value).toBe('TEST-0001');

        await click(button(CONFIRM));
        expect(sentBody(1)).toBe(JSON.stringify(withEvidence));
        expect(sentBody(1)).toBe(sentBody(0));
      },
    );

    it('버전 충돌 뒤 다시 열어 경로를 고르면 같은 근거를 새 버전으로 보낸다', async () => {
      const refreshed = { ...initial, recovery: { ...initial.recovery, version: 5 } };
      vi.mocked(apiFetch)
        .mockResolvedValueOnce(initial)
        .mockRejectedValueOnce(new ApiError('conflict', 409, 'ORDER_037', '합성 충돌'))
        .mockResolvedValueOnce(refreshed)
        .mockResolvedValueOnce(recorded);
      await act(async () => {
        root.render(<ClaimDetailScreen claimId="7" canSettle canManageOrders showPayments />);
      });
      await click(button('환불 완료로 확정'));
      await enterReason();
      await click(radio('OFF_PG'));
      await type(refundedOn(), '2026-11-02');
      await type(reference(), 'TEST-0001');
      await click(button(CONFIRM));
      expect(container.textContent).toContain('합성 충돌');

      await click(button('환불 완료로 확정'));
      await click(radio('OFF_PG'));
      expect(refundedOn().value).toBe('2026-11-02');
      expect(reference().value).toBe('TEST-0001');
      await click(button(CONFIRM));
      expect(vi.mocked(apiFetch).mock.calls[3]).toEqual([
        PATH,
        { method: 'POST', json: { ...withEvidence, expectedVersion: 5 } },
      ]);
    });

    it('결과를 모르는 실패 뒤에는 같은 근거를 쓰라고 안내하고 다시 열면 입력이 남아 있다', async () => {
      vi.mocked(apiFetch)
        .mockRejectedValueOnce(new ApiError('unknownOutcome', 504, null, null))
        .mockResolvedValueOnce(recorded);
      await fill();
      await click(button(CONFIRM));
      expect(onReload).toHaveBeenCalledOnce();
      expect(container.querySelector('[data-focus="decision-notice"]')?.textContent).toContain(
        '다시 확정할 때는 같은 환불일 · 이체 확인번호를 쓰세요.',
      );

      await click(button('환불 완료로 확정'));
      await click(radio('OFF_PG'));
      await click(button(CONFIRM));
      expect(sentBody(1)).toBe(JSON.stringify(withEvidence));
    });

    it('두 칸의 Enter 로는 보내지 않는다', async () => {
      await fill();
      for (const target of [refundedOn(), reference()]) {
        const enter = new KeyboardEvent('keydown', {
          key: 'Enter',
          bubbles: true,
          cancelable: true,
        });
        await act(async () => target.dispatchEvent(enter));
      }
      expect(apiFetch).not.toHaveBeenCalled();
    });

    it('취소했다 다시 열면 경로는 다시 고르고 근거는 남아 있다', async () => {
      await fill();
      await click(button('취소'));
      await click(button('환불 완료로 확정'));
      expect(radio('OFF_PG').checked).toBe(false);
      expect(refundedOn()).toBeNull();
      await click(radio('OFF_PG'));
      expect(refundedOn().value).toBe('2026-11-02');
      expect(reference().value).toBe('TEST-0001');
      expect(apiFetch).not.toHaveBeenCalled();
    });

    it('다른 클레임으로 옮기면 앞 클레임의 근거가 남지 않는다', async () => {
      vi.mocked(apiFetch).mockImplementation(async (path) => ({
        ...initial,
        claimId: String(path).split('/').at(-1)!,
      }));
      const visit = async (claimId: string) => {
        const page = await ClaimDetailPage({
          params: Promise.resolve({ claimId }),
          searchParams: Promise.resolve({}),
        });
        await act(async () => root.render(page));
        await click(button('환불 완료로 확정'));
        await click(radio('OFF_PG'));
      };
      await visit('7');
      await type(refundedOn(), '2026-11-02');
      await type(reference(), 'TEST-0001');
      await visit('8');
      expect(container.textContent).toContain('클레임 8');
      expect(refundedOn().value).toBe('');
      expect(reference().value).toBe('');
    });

    it.each([
      [true, true, true],
      [true, false, false],
      [false, true, false],
      [null, true, false],
      [undefined, true, false],
    ])(
      'pgReconciled %s · 근거 보냄 %s 이면 저장하지 않았다는 안내는 %s 다',
      async (pgReconciled, sent, shown) => {
        vi.mocked(apiFetch).mockResolvedValue({
          ...recorded,
          refundConfirmation: { ...recorded.refundConfirmation!, pgReconciled },
        });
        await (sent ? fill() : fill('', ''));
        await click(button(CONFIRM));
        expect(
          container
            .querySelector('[data-focus="decision-notice"]')!
            .textContent!.includes(
              '결제사 잔액으로 확인해 환불일 · 이체 확인번호는 저장하지 않았습니다.',
            ),
        ).toBe(shown);
      },
    );

    it.each([
      [false, true],
      [true, false],
      [null, false],
      [undefined, false],
    ])('pgReconciled %s 이면 대조 없음 안내 표시는 %s 다', async (pgReconciled, shown) => {
      vi.mocked(apiFetch).mockResolvedValue({
        ...recorded,
        refundConfirmation: { ...recorded.refundConfirmation!, pgReconciled },
      });
      await fill();
      await click(button(CONFIRM));
      const text = '결제사 대조 없이 기록했습니다.';
      const status = container.querySelector('[data-focus="decision-notice"]')!;
      expect(status.textContent).toContain('환불 완료로 기록했습니다.');
      expect(status.textContent!.includes(text)).toBe(shown);
      expect(container.querySelector('dl')!.textContent!.includes(text)).toBe(shown);
    });

    it('입력한 값을 저장소 · 주소 · 콘솔에 남기지 않는다', async () => {
      const consoles = (['log', 'info', 'warn', 'error', 'debug'] as const).map((method) =>
        vi.spyOn(console, method).mockImplementation(() => {}),
      );
      const setItem = vi.spyOn(Storage.prototype, 'setItem');
      vi.mocked(apiFetch).mockRejectedValueOnce(new ApiError('unknownOutcome', 504, null, null));
      await fill();
      await click(button(CONFIRM));
      expect(apiFetch).toHaveBeenCalledOnce();
      expect(setItem).not.toHaveBeenCalled();
      expect(window.location.href).not.toContain('TEST-0001');
      for (const spy of consoles) expect(spy).not.toHaveBeenCalled();
    });
  });
});
