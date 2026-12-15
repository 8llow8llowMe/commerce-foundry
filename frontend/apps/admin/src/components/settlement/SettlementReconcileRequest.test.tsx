// @vitest-environment jsdom

import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import { trackedJobs } from '@/lib/job/tracked-jobs';
import {
  RECONCILE_DISABLED,
  RECONCILE_ENGINE_FAILED,
  RECONCILE_OVERLAPPED,
  RECONCILE_PERIOD_FUTURE,
  RECONCILE_PERIOD_INVERTED,
  RECONCILE_PERIOD_MISSING,
  RECONCILE_RATE_LIMITED,
  RECONCILE_REFRESH,
  RECONCILE_SESSION_EXPIRED,
  RECONCILE_UNKNOWN,
  reconcileTooOldText,
  SETTLEMENT_RECONCILE_PATH,
} from '@/lib/settlement/reconcile';
import { parseSettlementQuery } from '@/lib/settlement/query';
import { SettlementReconcileRequest } from './SettlementReconcileRequest';
import { SettlementView } from './SettlementView';

vi.mock('next/link', () => ({ default: (props: ComponentProps<'a'>) => <a {...props} /> }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));

/** 한국 시간 오늘 2026-12-15 의 어제 — 시작일 하한은 2026-09-16 */
const latestDate = '2026-12-14';
const period = { from: '2026-12-01', to: '2026-12-14' };
const receipt = {
  jobs: [
    { jobId: '9007199254740993', from: '2026-12-08', to: '2026-12-14' },
    { jobId: '41', from: '2026-12-01', to: '2026-12-07' },
  ],
  dayCount: 14,
};

function accepted(dataBody: unknown = receipt, status = 202) {
  return Response.json({ dataHeader: { success: true }, dataBody }, { status });
}
function fail(status: number, resultCode: string | null = null) {
  return Response.json(
    {
      dataHeader: {
        success: false,
        resultCode,
        resultMessage: '합성 서버 문구',
        fieldErrors: null,
      },
      dataBody: null,
    },
    { status },
  );
}

describe('정산 재대사 요청', () => {
  const fetchMock = vi.fn<typeof fetch>();
  let node: HTMLDivElement;
  let root: Root;
  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    window.sessionStorage.clear();
    // 한국 시간 2026-12-15 오전 9시 — 보내기 직전 검사 · 실패 안내가 읽는 지금 시각
    vi.useFakeTimers({ toFake: ['Date'] });
    vi.setSystemTime(new Date('2026-12-15T00:00:00Z'));
    node = document.createElement('div');
    document.body.append(node);
    root = createRoot(node);
  });
  afterEach(async () => {
    await act(async () => root.unmount());
    node.remove();
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  function show(canManage: boolean | null = true, initialPeriod = period, rendered = latestDate) {
    return act(async () =>
      root.render(
        <SettlementReconcileRequest
          initialPeriod={initialPeriod}
          latestDate={rendered}
          canManage={canManage}
        />,
      ),
    );
  }
  const section = () => node.querySelector('section[aria-labelledby="settlement-reconcile"]');
  const button = (label: string) =>
    [...node.querySelectorAll('button')].find((item) => item.textContent === label);
  const dateInput = (label: string) =>
    [...node.querySelectorAll('label')]
      .find((item) => item.textContent?.startsWith(label))!
      .querySelector('input')!;
  const click = (target: HTMLElement | undefined) => act(async () => target!.click());
  const posts = () => fetchMock.mock.calls.filter(([, init]) => init?.method === 'POST');
  async function change(input: HTMLInputElement, value: string) {
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, value);
      input.dispatchEvent(new Event('input', { bubbles: true }));
    });
  }
  async function confirmAndSend() {
    await click(button('재대사 요청'));
    await click(button('이 기간으로 요청'));
  }
  function expectNoInternals() {
    const text = node.textContent ?? '';
    expect(text).not.toContain('/api/');
    expect(text).not.toContain('SETTLEMENT_RECONCILE');
    expect(text).not.toContain('합성 서버 문구');
  }

  it('정산 쓰기 권한이 없으면 그리지 않는다', async () => {
    await show(false);
    expect(node.innerHTML).toBe('');
  });

  it.each([true, null])('권한이 %s 면 현재 조회 기간을 기본으로 보인다', async (canManage) => {
    await show(canManage);
    expect(section()?.querySelector('h2')?.textContent).toBe('대사 다시 실행');
    expect(dateInput('재대사 시작일').value).toBe('2026-12-01');
    expect(dateInput('재대사 종료일').value).toBe('2026-12-14');
    expect(dateInput('재대사 시작일').min).toBe('2026-09-16');
    expect(dateInput('재대사 종료일').max).toBe('2026-12-14');
    expect(node.querySelector('[role="alert"], [role="status"]')).toBeNull();
  });

  it('조회 기간이 최근 90일보다 앞서면 시작일에 안내한다', async () => {
    await show(true, { from: '2026-09-15', to: '2026-12-14' });
    const hint = node.querySelector('#settlement-reconcile-from-hint');
    expect(hint?.textContent).toContain('2026-09-16 이후로');
    expect(dateInput('재대사 시작일').getAttribute('aria-describedby')).toBe(hint?.id);

    await click(button('재대사 요청'));
    expect(node.querySelector('[role="alert"]')?.textContent).toContain('2026-09-16 이후로');
    expect(button('이 기간으로 요청')).toBeUndefined();

    await change(dateInput('재대사 시작일'), '2026-09-16');
    expect(node.querySelector('[role="alert"]')).toBeNull();
    expect(node.querySelector('#settlement-reconcile-from-hint')).toBeNull();
    expect(dateInput('재대사 시작일').hasAttribute('aria-describedby')).toBe(false);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each([
    ['시작일 없음', '재대사 시작일', '', RECONCILE_PERIOD_MISSING],
    ['순서 뒤집힘', '재대사 시작일', '2026-12-14', null],
    ['오늘', '재대사 종료일', '2026-12-15', RECONCILE_PERIOD_FUTURE],
  ])('보낼 수 없는 기간은 확인 전에 막는다 (%s)', async (_, label, value, message) => {
    await show();
    if (message === null) await change(dateInput('재대사 종료일'), '2026-12-13');
    await change(dateInput(label), value);
    await click(button('재대사 요청'));
    const alert = node.querySelector('[role="alert"]')!;
    expect(alert.textContent).toBe(message ?? RECONCILE_PERIOD_INVERTED);
    const invalid = dateInput(label);
    expect(invalid.getAttribute('aria-invalid')).toBe('true');
    expect(invalid.getAttribute('aria-describedby')).toBe(alert.id);
    expect(fetchMock).not.toHaveBeenCalled();

    await change(invalid, '2026-12-02');
    expect(node.querySelector('[role="alert"]')).toBeNull();
    expect(invalid.hasAttribute('aria-invalid')).toBe(false);
    expect(invalid.hasAttribute('aria-describedby')).toBe(false);
  });

  it('화면을 그린 뒤 날짜가 바뀌었으면 지금 날짜로 다시 검사하고 새로 고침을 안내한다', async () => {
    // 전날 그린 화면 — 입력 칸은 2026-09-15 를 허용하지만 오늘(12-15) 기준 하한은 09-16 이다
    await show(true, { from: '2026-09-15', to: '2026-12-13' }, '2026-12-13');
    expect(node.querySelector('#settlement-reconcile-from-hint')).toBeNull();
    await click(button('재대사 요청'));
    expect(node.querySelector('[role="alert"]')?.textContent).toBe(
      `${reconcileTooOldText('2026-09-16')} ${RECONCILE_REFRESH}`,
    );
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('확인을 띄운 사이 자정이 지나면 보내기 직전에 막는다', async () => {
    await show(true, { from: '2026-09-16', to: '2026-12-14' });
    await click(button('재대사 요청'));
    expect(button('이 기간으로 요청')).toBeDefined();
    vi.setSystemTime(new Date('2026-12-15T15:00:00Z'));
    await click(button('이 기간으로 요청'));
    expect(node.querySelector('[role="alert"]')?.textContent).toBe(
      `${reconcileTooOldText('2026-09-17')} ${RECONCILE_REFRESH}`,
    );
    expect(dateInput('재대사 시작일').getAttribute('aria-invalid')).toBe('true');
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('확인 단계에서 기간 · 결과 위치 · 목록 변경을 알리고 취소하면 보내지 않는다', async () => {
    await show();
    await click(button('재대사 요청'));
    const group = node.querySelector('[role="group"]')!;
    expect(group.getAttribute('aria-labelledby')).toBe('settlement-reconcile-confirm');
    expect(document.activeElement?.id).toBe('settlement-reconcile-confirm');
    expect(group.textContent).toContain('2026-12-01 ~ 2026-12-14 (14일)의 대사를 다시 실행할까요?');
    expect(group.textContent).toContain('7일씩 나눠 작업 2개로 접수합니다.');
    expect(group.textContent).toContain('작업 화면에서');
    expect(group.textContent).toContain('“대사 불일치” 목록이 바뀔 수 있습니다.');
    expect(dateInput('재대사 시작일').disabled).toBe(true);
    expect(button('재대사 요청')?.disabled).toBe(true);

    await click(button('취소'));
    expect(node.querySelector('[role="group"]')).toBeNull();
    expect(document.activeElement).toBe(dateInput('재대사 시작일'));
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('확인 버튼을 연타해도 한 번만 보내고 접수 결과와 작업 링크를 보인다', async () => {
    let deliver!: () => void;
    // 순서가 뒤집힌 응답도 최신 묶음(종료일이 늦은 것)을 작업 1 로 보인다
    const reversed = { ...receipt, jobs: [...receipt.jobs].reverse() };
    fetchMock.mockImplementation(
      () =>
        new Promise((resolve) => {
          deliver = () => resolve(accepted(reversed));
        }),
    );
    await show();
    await click(button('재대사 요청'));
    const confirm = button('이 기간으로 요청')!;
    await act(async () => {
      confirm.click();
      confirm.click();
    });
    expect(button('요청 중…')?.disabled).toBe(true);
    expect(button('취소')?.disabled).toBe(true);
    expect(node.querySelector('[role="group"] [role="status"]')?.textContent).toBe('요청 중…');
    await act(async () => button('요청 중…')!.click());
    expect(posts()).toHaveLength(1);
    const [path, init] = posts()[0]!;
    expect(path).toBe(SETTLEMENT_RECONCILE_PATH);
    expect(init?.body).toBe(JSON.stringify(period));

    await act(async () => deliver());

    const status = node.querySelector('[role="status"]')!;
    expect(status.textContent).toBe('14일 기간을 작업 2개로 접수했습니다.');
    expect(document.activeElement).toBe(status);
    const links = [...section()!.querySelectorAll('a')].map((a) => [
      a.textContent,
      a.getAttribute('href'),
    ]);
    expect(links).toEqual([
      ['작업 1 · 2026-12-08 ~ 2026-12-14', '/jobs/9007199254740993'],
      ['작업 2 · 2026-12-01 ~ 2026-12-07', '/jobs/41'],
      ['작업 목록', '/jobs'],
    ]);
    expect(button('재대사 요청')).toBeUndefined();
    expect(trackedJobs.get().slice(0, 2)).toEqual(['9007199254740993', '41']);
    expectNoInternals();

    await click(button('다른 기간 요청'));
    expect(node.querySelector('[role="status"]')).toBeNull();
    expect(button('재대사 요청')?.disabled).toBe(false);
    expect(document.activeElement).toBe(dateInput('재대사 시작일'));
    expect(posts()).toHaveLength(1);
  });

  it.each([
    ['400 종료일', () => fail(400, 'SETTLEMENT_RECONCILE_104'), RECONCILE_PERIOD_FUTURE, false],
    [
      '400 시작일 하한',
      () => fail(400, 'SETTLEMENT_RECONCILE_105'),
      `${reconcileTooOldText('2026-09-16')} ${RECONCILE_REFRESH}`,
      false,
    ],
    ['429', () => fail(429, 'GATEWAY_006'), RECONCILE_RATE_LIMITED, false],
    ['401', () => fail(401), RECONCILE_SESSION_EXPIRED, false],
    ['403', () => fail(403, 'SECURITY_005'), FORBIDDEN_INLINE, false],
    ['409 기능 꺼짐', () => fail(409, 'SETTLEMENT_RECONCILE_001'), RECONCILE_DISABLED, false],
    ['409 동시 등록', () => fail(409, 'SETTLEMENT_RECONCILE_002'), RECONCILE_OVERLAPPED, false],
    ['503 등록 실패', () => fail(503, 'SETTLEMENT_RECONCILE_501'), RECONCILE_ENGINE_FAILED, false],
    ['503 연결 실패', () => fail(503, 'BFF_002'), RECONCILE_UNKNOWN, true],
    ['200 응답', () => accepted(receipt, 200), RECONCILE_UNKNOWN, true],
    ['모양이 다른 202', () => accepted({ ...receipt, jobs: [] }), RECONCILE_UNKNOWN, true],
    ['봉투 아님', () => new Response('<html></html>', { status: 202 }), RECONCILE_UNKNOWN, true],
    ['연결 끊김', () => Promise.reject(new TypeError('합성 연결 끊김')), RECONCILE_UNKNOWN, true],
  ])('%s 은 운영자 문구로 알리고 기간을 둔다', async (_, respond, message, jobsLink) => {
    fetchMock.mockImplementation(async () => respond());
    await show();
    await confirmAndSend();

    const alert = node.querySelector('[role="alert"]')!;
    expect(alert.textContent).toContain(message);
    expect(document.activeElement).toBe(alert.querySelector('p'));
    expect(alert.querySelector('a[href="/jobs"]') !== null).toBe(jobsLink);
    expect(node.querySelector('[role="status"]')).toBeNull();
    expect(dateInput('재대사 시작일').value).toBe('2026-12-01');
    expect(button('재대사 요청')?.disabled).toBe(false);
    expect(posts()).toHaveLength(1);
    expectNoInternals();
  });

  it('날짜를 바꾸면 앞선 실패 안내를 지운다', async () => {
    fetchMock.mockResolvedValueOnce(fail(409, 'SETTLEMENT_RECONCILE_002'));
    await show();
    await confirmAndSend();
    expect(node.querySelector('[role="alert"]')?.textContent).toBe(RECONCILE_OVERLAPPED);
    await change(dateInput('재대사 종료일'), '2026-12-13');
    expect(node.querySelector('[role="alert"]')).toBeNull();
  });

  it('동시 등록 409 뒤 다시 누르면 먼저 접수된 작업을 받는다', async () => {
    fetchMock
      .mockResolvedValueOnce(fail(409, 'SETTLEMENT_RECONCILE_002'))
      .mockResolvedValueOnce(accepted());
    await show();
    await confirmAndSend();
    expect(node.querySelector('[role="alert"]')?.textContent).toBe(RECONCILE_OVERLAPPED);

    await confirmAndSend();
    expect(node.querySelector('[role="alert"]')).toBeNull();
    expect(node.querySelector('[role="status"]')?.textContent).toBe(
      '14일 기간을 작업 2개로 접수했습니다.',
    );
    expect(posts()).toHaveLength(2);
  });
});

describe('정산 조회 화면의 재대사 영역', () => {
  const fetchMock = vi.fn<typeof fetch>();
  let node: HTMLDivElement;
  let root: Root;
  beforeEach(() => {
    fetchMock.mockReset();
    fetchMock.mockImplementation(async (path) =>
      Response.json({
        dataHeader: { success: true },
        dataBody: String(path).includes('/mismatches')
          ? { contents: [], page: 0, size: 20, totalElements: 0, totalPages: 0 }
          : [],
      }),
    );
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

  function show(canManage: boolean | null) {
    const props = parseSettlementQuery(
      { from: '2026-11-25', to: '2026-12-01' },
      new Date('2026-12-01T15:00:00Z'),
    );
    return act(async () => root.render(<SettlementView {...props} canManage={canManage} />));
  }

  it.each([true, null])('권한이 %s 면 조회 결과 아래에 조회 기간으로 둔다', async (canManage) => {
    await show(canManage);
    const sections = [...node.querySelectorAll('section')].map((item) =>
      item.getAttribute('aria-labelledby'),
    );
    expect(sections).toEqual(['settlement-days', 'settlement-mismatches', 'settlement-reconcile']);
    const reconcile = node.querySelector('section[aria-labelledby="settlement-reconcile"]')!;
    expect(reconcile.querySelector<HTMLInputElement>('input')?.value).toBe('2026-11-25');
    expect(node.querySelector('details')?.textContent).toContain('“대사 다시 실행”');
    expect(fetchMock.mock.calls.every(([, init]) => (init?.method ?? 'GET') === 'GET')).toBe(true);
  });

  it('정산 쓰기 권한이 없으면 영역을 두지 않는다', async () => {
    await show(false);
    expect(node.querySelector('section[aria-labelledby="settlement-reconcile"]')).toBeNull();
    expect(node.textContent).not.toContain('재대사 요청');
  });
});
