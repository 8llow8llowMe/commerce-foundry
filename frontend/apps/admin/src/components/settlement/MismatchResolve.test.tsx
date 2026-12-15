// @vitest-environment jsdom

import { ApiError } from '@cf/api-client';
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { parseSettlementQuery } from '@/lib/settlement/query';
import {
  RESOLVE_LEAVE,
  RESOLVE_REASON_INVALID_CHARACTER,
  RESOLVE_REASON_REQUIRED,
  RESOLVE_REASON_TOO_LONG,
  RESOLVE_SESSION_EXPIRED,
  RESOLVE_UNKNOWN,
  resolveFailure,
  resolveReasonError,
} from '@/lib/settlement/resolve';
import { SettlementView } from './SettlementView';

vi.mock('next/link', () => ({ default: (props: ComponentProps<'a'>) => <a {...props} /> }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));

const now = new Date('2026-12-01T15:00:00Z');
const API = '/api/v1/admin/settlements';
const range = { from: '2026-11-29', to: '2026-12-01' };
const money = (amount: number, currency = 'KRW') => ({ amount, currency });
const metadata = (code: string, name: string) => ({ code, name, description: '' });
const day = {
  soldDate: '2026-12-01',
  status: metadata('RECONCILED', '대사 완료'),
  pgAmountTotal: money(30_000),
  feeTotal: money(900),
  payOutTotal: money(29_100),
  itemCount: 3,
  mismatchCount: 1,
  collectedAt: '2026-12-01T01:00:00Z',
  reconciledAt: '2026-12-01T01:10:00Z',
};
const open = {
  mismatchId: '101',
  soldDate: '2026-11-30',
  paymentKey: 'fixture2***',
  paymentId: '55',
  type: metadata('AMOUNT', '승인 금액 불일치'),
  status: metadata('OPEN', '미해결'),
  expected: money(12_000),
  actual: money(11_500),
  detectedAt: '2026-12-01T01:10:00Z',
  resolvedAt: null,
  resolution: null,
  resolutionNote: null,
};
const resolved = {
  ...open,
  mismatchId: '102',
  status: metadata('RESOLVED', '해결'),
  resolvedAt: '2026-12-01T02:00:00Z',
  resolution: metadata('MANUAL', '직접 확인 후 해소'),
  resolutionNote: '합성 확인 메모',
};
const closed = {
  ...open,
  status: resolved.status,
  resolvedAt: resolved.resolvedAt,
  resolution: resolved.resolution,
  resolutionNote: '합성 정산서 확인',
};
const RESOLVE_PATH = `${API}/mismatches/101/resolve`;

function ok(dataBody: unknown) {
  return Response.json({ dataHeader: { success: true }, dataBody });
}
function fail(
  status: number,
  resultCode: string | null = null,
  resultMessage: string | null = null,
) {
  return Response.json(
    {
      dataHeader: { success: false, resultCode, resultMessage, fieldErrors: null },
      dataBody: null,
    },
    { status },
  );
}
function page(contents: unknown[]) {
  return ok({ contents, page: 0, size: 20, totalElements: contents.length, totalPages: 1 });
}

describe('불일치 해소 사유 검사', () => {
  it.each([
    ['', RESOLVE_REASON_REQUIRED],
    ['  \u3000 ', RESOLVE_REASON_REQUIRED],
    ['가'.repeat(501), RESOLVE_REASON_TOO_LONG],
    ['합성\t메모', RESOLVE_REASON_INVALID_CHARACTER],
    ['합성\u200b메모', RESOLVE_REASON_INVALID_CHARACTER],
    ['합성\u2028메모', RESOLVE_REASON_INVALID_CHARACTER],
  ])('보내지 않을 사유를 미리 막는다 (%j)', (reason, message) => {
    expect(resolveReasonError(reason)).toBe(message);
  });

  it('앞뒤 공백을 뺀 500자는 받는다', () => {
    expect(resolveReasonError(` ${'가'.repeat(500)}\u3000`)).toBeNull();
  });

  it('서버가 처리하지 않은 실패와 결과 모름을 나눈다', () => {
    expect(resolveFailure(new ApiError('unauthorized', 401, null, null))).toEqual({
      kind: 'form',
      message: RESOLVE_SESSION_EXPIRED,
    });
    expect(resolveFailure(new ApiError('unknownOutcome', 504, null, null))).toEqual({
      kind: 'unknown',
      message: RESOLVE_UNKNOWN,
    });
    expect(resolveFailure(new ApiError('server', 500, 'COMMON_500', '합성 오류'))).toEqual({
      kind: 'unknown',
      message: RESOLVE_UNKNOWN,
    });
    expect(resolveFailure(new TypeError('합성'))).toEqual({
      kind: 'unknown',
      message: RESOLVE_UNKNOWN,
    });
    expect(resolveFailure(new ApiError('rateLimited', 429, 'GATEWAY_006', '합성 제한'))).toEqual({
      kind: 'form',
      message: '합성 제한',
    });
    expect(resolveFailure(new ApiError('unavailable', 503, 'BFF_002', '합성 장애'))).toEqual({
      kind: 'unknown',
      message: RESOLVE_UNKNOWN,
    });
  });

  it('사유 규칙 400 만 사유 칸에 붙이고 그 밖의 400 은 패널 오류로 둔다', () => {
    for (const code of ['SETTLEMENT_115', 'SETTLEMENT_116', 'SETTLEMENT_117'])
      expect(resolveFailure(new ApiError('validation', 400, code, '합성 사유 오류'))).toEqual({
        kind: 'reason',
        message: '합성 사유 오류',
      });
    for (const cause of [
      new ApiError('server', 400, 'SETTLEMENT_114', '합성 아이디 오류'),
      new ApiError('server', 400, 'PAYMENT_100', '합성 본문 오류'),
      new ApiError('server', 400, null, '합성 코드 없음'),
      new ApiError('invalidResponse', 400, null, null),
    ])
      expect(resolveFailure(cause)).toEqual({ kind: 'form', message: cause.message });
  });
});

describe('대사 불일치 직접 해소', () => {
  const fetchMock = vi.fn<typeof fetch>();
  let node: HTMLDivElement;
  let root: Root;
  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    node = document.createElement('div');
    document.body.append(node);
    root = createRoot(node);
  });
  afterEach(async () => {
    await act(async () => root.unmount());
    node.remove();
    vi.unstubAllGlobals();
  });

  /** 읽기는 목록 · 요약을 돌려주고, 해소 요청은 `resolve` 가 정한다 */
  function serve(resolve: () => Promise<Response> | Response, rows: unknown[] = [open, resolved]) {
    fetchMock.mockImplementation(async (path, init) => {
      if (init?.method === 'POST') return resolve();
      return String(path).includes('/mismatches') ? page(rows) : ok([day]);
    });
  }
  function show(canManage: boolean | null = true) {
    const props = parseSettlementQuery(range, now);
    return act(async () => root.render(<SettlementView {...props} canManage={canManage} />));
  }
  const panel = () => node.querySelector<HTMLElement>('[role="group"]');
  const button = (label: string, scope: ParentNode = node) =>
    [...scope.querySelectorAll('button')].find((item) => item.textContent === label);
  const reasonInput = () => panel()!.querySelector<HTMLInputElement>('input[type="text"]')!;
  const posts = () => fetchMock.mock.calls.filter(([, init]) => init?.method === 'POST');
  const reads = () => fetchMock.mock.calls.filter(([, init]) => init?.method !== 'POST');
  const click = (target: HTMLElement | undefined) => act(async () => target!.click());

  async function openPanel() {
    await click(button('직접 해소'));
  }
  async function type(value: string) {
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(
        reasonInput(),
        value,
      );
      reasonInput().dispatchEvent(new Event('input', { bubbles: true }));
    });
  }
  async function submit() {
    await click(button('직접 해소', panel()!));
  }

  it('미해결 행에만 직접 해소 버튼을 두고 해결된 행은 대시로 둔다', async () => {
    serve(() => ok(closed));
    await show(true);
    const headers = [...node.querySelectorAll('thead th')].map((th) => th.textContent);
    expect(headers.at(-1)).toBe('처리');
    const [openRow, resolvedRow] = [...node.querySelectorAll('tbody tr')].slice(-2);
    expect(openRow?.querySelector('button')?.textContent).toBe('직접 해소');
    expect(resolvedRow?.querySelector('button')).toBeNull();
    expect(resolvedRow?.lastElementChild?.textContent).toBe('—');
  });

  it('정산 쓰기 권한이 없으면 버튼과 처리 열을 두지 않는다', async () => {
    serve(() => ok(closed));
    await show(false);
    expect(button('직접 해소')).toBeUndefined();
    expect([...node.querySelectorAll('thead th')].map((th) => th.textContent)).not.toContain(
      '처리',
    );
  });

  it('역할을 모르면 버튼을 숨기지 않는다', async () => {
    serve(() => ok(closed));
    await show(null);
    expect(button('직접 해소')).toBeDefined();
  });

  it('행 아래 전체 폭 패널을 열어 대상 요약과 안내를 보이고 사유 칸에 포커스한다', async () => {
    serve(() => ok(closed));
    await show();
    await openPanel();
    const group = panel()!;
    expect(group.closest('td')?.getAttribute('colspan')).toBe('12');
    expect(group.textContent).toContain('불일치 직접 해소');
    for (const value of ['2026-11-30', '승인 금액 불일치', '12,000원', '11,500원'])
      expect(group.textContent).toContain(value);
    expect(group.textContent).toContain('고객 개인정보 · 주문번호 · 계좌번호는 적지 않습니다.');
    expect(group.textContent).toContain('금액이 달라지면 다시 열립니다.');
    expect(document.activeElement).toBe(reasonInput());
    // 붙여넣은 긴 사유가 말없이 잘리지 않게 maxLength 를 두지 않는다
    expect(reasonInput().hasAttribute('maxlength')).toBe(false);
    expect(group.querySelector(`label[for="${reasonInput().id}"]`)?.textContent).toBe('해소 사유');
    const rowButton = node.querySelector<HTMLButtonElement>('button[data-resolve="101"]')!;
    expect(rowButton.getAttribute('aria-expanded')).toBe('true');
    expect(rowButton.getAttribute('aria-controls')).toBe(group.id);
    expect(rowButton.getAttribute('aria-label')).toBe(
      '직접 해소 — 2026-11-30 승인 금액 불일치, 우리 기록 12,000원, PG 11,500원',
    );

    await click(button('취소', group));
    expect(panel()).toBeNull();
    expect(document.activeElement?.textContent).toBe('직접 해소');
  });

  it('빈 사유는 보내지 않고 사유 칸에 안내한다', async () => {
    serve(() => ok(closed));
    await show();
    await openPanel();
    await type('   ');
    await submit();
    expect(posts()).toHaveLength(0);
    const alert = panel()!.querySelector('[role="alert"]');
    expect(alert?.textContent).toBe(RESOLVE_REASON_REQUIRED);
    expect(reasonInput().getAttribute('aria-invalid')).toBe('true');
    expect(reasonInput().getAttribute('aria-describedby')).toContain(alert!.id);
  });

  it('앞뒤 공백을 뺀 사유를 POST 로 보내고 목록과 요약을 다시 읽어 알린다', async () => {
    serve(() => ok(closed));
    await show();
    await openPanel();
    await type('  합성 정산서 확인\u3000');
    expect(panel()!.textContent).toContain('9 / 500자');
    const readsBefore = reads().length;
    await submit();

    expect(posts()).toHaveLength(1);
    const [path, init] = posts()[0]!;
    expect(path).toBe(RESOLVE_PATH);
    expect(init?.method).toBe('POST');
    expect(JSON.parse(String(init?.body))).toEqual({ reason: '합성 정산서 확인' });
    expect(new Headers(init?.headers).get('idempotency-key')).toBeNull();

    expect(panel()).toBeNull();
    const status = [...node.querySelectorAll('[role="status"]')].find(
      (item) => item.textContent === '불일치를 해소했습니다.',
    );
    expect(status).toBeDefined();
    expect(document.activeElement).toBe(status);
    const again = reads()
      .slice(readsBefore)
      .map(([path]) => String(path));
    expect(again).toHaveLength(2);
    expect(again.some((path) => path.startsWith(`${API}?`))).toBe(true);
    expect(again.some((path) => path.startsWith(`${API}/mismatches?`))).toBe(true);
  });

  it.each([
    [409, 'SETTLEMENT_006', '이미 해결된 정산 불일치입니다. 목록을 새로고침해 주세요.'],
    [
      409,
      'SETTLEMENT_007',
      '다른 곳에서 먼저 바뀐 정산 불일치입니다. 목록을 새로고침한 뒤 다시 확인해 주세요.',
    ],
    [404, 'SETTLEMENT_005', '정산 불일치를 찾을 수 없습니다. 목록을 새로고침해 주세요.'],
  ])('%s %s 는 서버 문구와 목록 다시 불러오기를 보인다', async (status, code, message) => {
    serve(() => fail(status, code, message));
    await show();
    await openPanel();
    await type('합성 정산서 확인');
    await submit();

    const alert = panel()!.querySelector('[role="alert"]');
    expect(alert?.textContent).toBe(message);
    expect(document.activeElement).toBe(alert);
    expect(button('직접 해소', panel()!)).toBeUndefined();
    const readsBefore = reads().length;
    await click(button('목록 다시 불러오기'));
    expect(reads()).toHaveLength(readsBefore + 2);
    expect(posts()).toHaveLength(1);
    // 다시 읽으며 패널 · 버튼이 사라져도 포커스는 body 로 빠지지 않는다
    expect(document.activeElement?.id).toBe('settlement-mismatches');
    expect(document.activeElement?.textContent).toBe('대사 불일치');
  });

  it.each([
    ['아이디 형식', () => fail(400, 'SETTLEMENT_114', '불일치 아이디가 올바르지 않습니다.')],
    ['코드 없는 400', () => fail(400)],
    ['봉투 아닌 400', () => new Response('bad request', { status: 400 })],
  ])('사유가 아닌 400(%s)은 입력을 둔 패널 오류로 보인다', async (_, respond) => {
    serve(respond);
    await show();
    await openPanel();
    await type('합성 정산서 확인');
    await submit();
    const alert = panel()!.querySelector<HTMLElement>('[role="alert"]');
    expect(alert?.dataset.focus).toBe('resolve-form-error');
    expect(document.activeElement).toBe(alert);
    expect(reasonInput().value).toBe('합성 정산서 확인');
    expect(reasonInput().hasAttribute('aria-invalid')).toBe(false);
    expect(button('직접 해소', panel()!)).toBeDefined();
  });

  it('429 는 쿨다운 없이 입력을 둔 패널 오류로 보이고 다시 누를 수 있다', async () => {
    serve(() => fail(429, 'GATEWAY_006', '요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.'));
    await show();
    await openPanel();
    await type('합성 정산서 확인');
    await submit();
    expect(panel()!.querySelector('[role="alert"]')?.textContent).toBe(
      '요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.',
    );
    expect(reasonInput().value).toBe('합성 정산서 확인');
    const send = button('직접 해소', panel()!)!;
    expect(send.hasAttribute('aria-disabled')).toBe(false);
    await click(send);
    expect(posts()).toHaveLength(2);
  });

  it('사유 칸의 Enter 로 보내고 한글 조합 중 Enter 는 무시한다', async () => {
    serve(() => ok(closed));
    await show();
    await openPanel();
    await type('합성 정산서 확인');
    const press = (isComposing: boolean) =>
      act(async () => {
        reasonInput().dispatchEvent(
          new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, isComposing }),
        );
      });
    await press(true);
    expect(posts()).toHaveLength(0);
    expect(panel()).not.toBeNull();
    await press(false);
    expect(posts()).toHaveLength(1);
    expect(JSON.parse(String(posts()[0]![1]?.body))).toEqual({ reason: '합성 정산서 확인' });
    expect(panel()).toBeNull();
  });

  it('보내는 중에는 다른 행으로 패널을 바꾸지 않는다', async () => {
    const other = { ...open, mismatchId: '103', soldDate: '2026-11-29', expected: money(8_000) };
    let deliver!: () => void;
    serve(
      () =>
        new Promise<Response>((resolve) => {
          deliver = () => resolve(ok(closed));
        }),
      [open, other],
    );
    await show();
    await click(node.querySelector<HTMLButtonElement>('button[data-resolve="101"]')!);
    await type('합성 정산서 확인');
    await submit();
    const otherButton = node.querySelector<HTMLButtonElement>('button[data-resolve="103"]')!;
    expect(otherButton.getAttribute('aria-disabled')).toBe('true');
    await click(otherButton);
    expect(panel()!.textContent).toContain('2026-11-30');
    expect(reasonInput().value).toBe('합성 정산서 확인');
    expect(otherButton.getAttribute('aria-expanded')).toBe('false');

    await act(async () => deliver());
    expect(panel()).toBeNull();
    expect(node.textContent).toContain('불일치를 해소했습니다.');
    expect(posts()).toHaveLength(1);
  });

  it('400 은 입력을 그대로 두고 사유 칸 아래에 서버 문구를 보인다', async () => {
    const message = '해소 사유에는 줄바꿈 · 탭 같은 제어 문자나 깨진 문자를 쓸 수 없습니다.';
    serve(() =>
      Response.json(
        {
          dataHeader: {
            success: false,
            resultCode: 'SETTLEMENT_117',
            resultMessage: message,
            fieldErrors: [{ code: 'SETTLEMENT_117', field: 'reason', message }],
          },
          dataBody: null,
        },
        { status: 400 },
      ),
    );
    await show();
    await openPanel();
    await type('합성 정산서 확인');
    await submit();
    expect(reasonInput().value).toBe('합성 정산서 확인');
    const alert = panel()!.querySelector('[role="alert"]');
    expect(alert?.textContent).toBe(message);
    expect(reasonInput().getAttribute('aria-describedby')).toContain(alert!.id);
    expect(document.activeElement).toBe(reasonInput());
  });

  it('403 은 공통 권한 안내를 보인다', async () => {
    serve(() => fail(403, 'SECURITY_005', '합성 거절'));
    await show();
    await openPanel();
    await type('합성 정산서 확인');
    await submit();
    expect(panel()!.textContent).toContain('이 기능을 사용할 권한이 없습니다.');
    expect(node.querySelector('table')).not.toBeNull();
  });

  it('쓰기 401 은 로그인 화면으로 보내지 않고 입력을 지킨다', async () => {
    serve(() => fail(401, 'AUTH_001', null));
    await show();
    await openPanel();
    await type('합성 정산서 확인');
    await submit();
    expect(panel()!.querySelector('[role="alert"]')?.textContent).toBe(RESOLVE_SESSION_EXPIRED);
    expect(reasonInput().value).toBe('합성 정산서 확인');
  });

  it.each([
    ['연결 실패', () => Promise.reject(new TypeError('합성 연결 실패'))],
    ['504', () => fail(504)],
    ['응답 모양 이상', () => ok({ ...closed, paymentKey: 'fixture-unmasked' })],
  ])('%s 이면 결과 불명으로 목록 확인을 먼저 안내한다', async (_, respond) => {
    serve(respond);
    await show();
    await openPanel();
    await type('합성 정산서 확인');
    await submit();
    expect(panel()!.querySelector('[role="alert"]')?.textContent).toBe(RESOLVE_UNKNOWN);
    expect(button('목록 다시 불러오기')).toBeDefined();
    expect(button('직접 해소', panel()!)).toBeUndefined();
    expect(node.textContent).not.toContain('fixture-unmasked');
  });

  it('보내는 중 연타는 한 번만 보낸다', async () => {
    let deliver!: () => void;
    serve(
      () =>
        new Promise<Response>((resolve) => {
          deliver = () => resolve(ok(closed));
        }),
    );
    await show();
    await openPanel();
    await type('합성 정산서 확인');
    const send = button('직접 해소', panel()!)!;
    await click(send);
    expect(send.getAttribute('aria-disabled')).toBe('true');
    expect(send.textContent).toBe('보내는 중…');
    await click(send);
    await click(send);
    expect(posts()).toHaveLength(1);
    await act(async () => deliver());
    expect(posts()).toHaveLength(1);
    expect(panel()).toBeNull();
  });

  describe('보내는 중 화면 떠나기', () => {
    /** 앱 안 이동 링크 — 미해결 불일치 바로가기(같은 화면의 다른 조회 조건) */
    const leaveLink = () =>
      [...node.querySelectorAll<HTMLAnchorElement>('a[href]')].find(
        (item) => item.textContent === '미해결 대사 불일치 보기',
      )!;
    const queryForm = () =>
      node.querySelector<HTMLFormElement>('form[aria-label="정산 조회 조건"]')!;
    /** 이벤트를 보내고 가드가 막았는지 돌려준다. jsdom 이 실제로 이동하지 않게 버블 단계에서 마저 막는다 */
    function dispatch(target: EventTarget, event: Event) {
      let prevented = false;
      const record = (seen: Event) => {
        prevented = seen.defaultPrevented;
        seen.preventDefault();
      };
      target.addEventListener(event.type, record);
      target.dispatchEvent(event);
      target.removeEventListener(event.type, record);
      return prevented;
    }
    const clickLink = (init: MouseEventInit = {}) =>
      dispatch(leaveLink(), new MouseEvent('click', { bubbles: true, cancelable: true, ...init }));
    const submitQuery = () =>
      dispatch(queryForm(), new Event('submit', { bubbles: true, cancelable: true }));
    const unload = () => dispatch(window, new Event('beforeunload', { cancelable: true }));

    async function startSending() {
      let deliver!: () => void;
      serve(
        () =>
          new Promise<Response>((resolve) => {
            deliver = () => resolve(ok(closed));
          }),
      );
      await show();
      await openPanel();
      await type('합성 정산서 확인');
      await submit();
      expect(button('보내는 중…', panel()!)).toBeDefined();
      return () => act(async () => deliver());
    }

    it('조회 조건 제출 · 앱 안 링크 · 창 닫기를 묻고, 취소하면 머문다', async () => {
      const confirm = vi.fn(() => false);
      vi.stubGlobal('confirm', confirm);
      const deliver = await startSending();

      expect(clickLink()).toBe(true);
      expect(submitQuery()).toBe(true);
      expect(confirm).toHaveBeenCalledTimes(2);
      expect(confirm).toHaveBeenLastCalledWith(RESOLVE_LEAVE);
      expect(unload()).toBe(true);
      // 머물렀으니 결과 안내를 그대로 받는다
      await deliver();
      expect(posts()).toHaveLength(1);
      expect(node.textContent).toContain('불일치를 해소했습니다.');
    });

    it('이동을 확인하면 막지 않고 이어지는 문서 이동에서 다시 묻지 않는다', async () => {
      const confirm = vi.fn(() => true);
      vi.stubGlobal('confirm', confirm);
      await startSending();

      expect(submitQuery()).toBe(false);
      expect(unload()).toBe(false);
      expect(confirm).toHaveBeenCalledTimes(1);
    });

    it('새 탭으로 여는 클릭은 묻지 않는다', async () => {
      const confirm = vi.fn(() => false);
      vi.stubGlobal('confirm', confirm);
      await startSending();

      expect(clickLink({ ctrlKey: true })).toBe(false);
      expect(confirm).not.toHaveBeenCalled();
    });

    it('보내기 전과 결과를 받은 뒤에는 묻지 않는다', async () => {
      const confirm = vi.fn(() => false);
      vi.stubGlobal('confirm', confirm);
      serve(() => ok(closed));
      await show();
      await openPanel();
      expect(clickLink()).toBe(false);
      expect(submitQuery()).toBe(false);
      await type('합성 정산서 확인');
      await submit();
      expect(node.textContent).toContain('불일치를 해소했습니다.');
      expect(clickLink()).toBe(false);
      expect(submitQuery()).toBe(false);
      expect(unload()).toBe(false);
      expect(confirm).not.toHaveBeenCalled();
    });
  });
});
