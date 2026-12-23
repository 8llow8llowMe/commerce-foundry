// @vitest-environment jsdom

import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { FORBIDDEN_TITLE, LOAD_FAILED } from '@/lib/api-errors';
import { METRICS_PERIOD_ERROR } from '@/lib/support/daily-metrics';
import { ConversationDailyMetrics } from './ConversationDailyMetrics';

const replace = vi.hoisted(() => vi.fn());
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace }) }));
vi.mock('next/link', () => ({ default: (props: ComponentProps<'a'>) => <a {...props} /> }));

const initialPeriod = { from: '2026-12-01', to: '2026-12-04' };
const path = '/api/v1/admin/support/metrics?from=2026-12-01&to=2026-12-04&groupBy=DAY';
const asOf = '2026-12-02T15:00:00Z';
const partialAsOf = '2026-12-03T14:59:59.999999Z';
const unavailable = {
  unconfirmedClosureCount: null,
  abandonedCount: null,
  automaticResolutionRate: null,
  recontactRate: null,
};
const empty = {
  asOf: null,
  receivedCount: null,
  handoffRequestedCount: null,
  handoffRate: null,
  terminalCount: null,
  resolvedCount: null,
  closedCount: null,
  unconfirmedAiClosureCandidateCount: null,
  aiUsage: { status: 'NOT_AGGREGATED', groups: null, capturedAt: null },
  ...unavailable,
};
const stored = {
  asOf,
  receivedCount: 0,
  handoffRequestedCount: 0,
  handoffRate: null,
  terminalCount: 0,
  resolvedCount: 0,
  closedCount: 0,
  unconfirmedAiClosureCandidateCount: 0,
  aiUsage: { status: 'UNAVAILABLE', groups: null, capturedAt: null },
  ...unavailable,
};
const group = {
  feature: 'support-faq',
  model: '합성 모델',
  provider: null,
  costCurrency: 'USD',
  measuredTokens: null,
  settledCostMicros: 0,
  measuredCostMicros: null,
  estimatedSettledCostMicros: null,
  pendingEstimateMicros: 1,
};
const capturedAt = '2026-12-02T16:00:00.123456Z';
const days = [
  { metricDate: '2026-12-01', ...empty },
  {
    metricDate: '2026-12-02',
    ...stored,
    aiUsage: {
      status: 'OBSERVED',
      capturedAt,
      groups: [
        group,
        { ...group, model: '다른 합성 모델', provider: '합성 공급자', pendingEstimateMicros: 0 },
      ],
    },
  },
  {
    metricDate: '2026-12-03',
    ...stored,
    asOf: partialAsOf,
    receivedCount: 5,
    handoffRate: 0,
    aiUsage: { status: 'UNOBSERVED', capturedAt: null, groups: [] },
  },
];

const fetchMock = vi.fn<typeof fetch>();
let host: HTMLDivElement;
let root: Root;

function success(data: unknown[] = days, period = initialPeriod) {
  return Response.json({
    dataHeader: { success: true },
    dataBody: { ...period, zone: 'Asia/Seoul', days: data },
  });
}
const render = () =>
  act(async () => root.render(<ConversationDailyMetrics initialPeriod={initialPeriod} />));
const button = (label: string) =>
  [...host.querySelectorAll('button')].find((el) => el.textContent === label)!;
const click = (label: string) => act(async () => button(label).click());
const text = () => host.textContent ?? '';
const metrics = () => host.querySelector('[aria-label="일별 지표 표"]')!;
const costs = () => host.querySelector('[aria-label="일별 AI 비용 표"]')!;
const dates = () => [...host.querySelectorAll<HTMLInputElement>('input[type="date"]')];
const change = (input: HTMLInputElement, value: string) =>
  act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, value);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });

beforeEach(() => {
  replace.mockReset();
  fetchMock.mockReset();
  vi.stubGlobal('fetch', fetchMock);
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
});
afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

describe('상담 일별 지표', () => {
  it('고정 일별 요청에 미집계·실제 0건·미산출 비율·실제 0%를 구분한다', async () => {
    fetchMock.mockResolvedValueOnce(success());
    await render();

    expect(fetchMock).toHaveBeenCalledWith(
      path,
      expect.objectContaining({
        cache: 'no-store',
        credentials: 'same-origin',
      }),
    );
    const rows = [...metrics().querySelectorAll('tbody tr')];
    expect(rows.map((row) => row.querySelector('th')?.textContent)).toEqual(
      days.map(({ metricDate }) => metricDate),
    );
    expect(rows[0]?.querySelector('td')?.textContent).toBe('미집계');
    const cells = (index: number) =>
      [...rows[index]!.querySelectorAll('td')].map((td) => td.textContent);
    // 품질 칸이 없는 이전 응답(해당 BE 배포 전)은 그 칸만 미제공으로 둔다
    expect(cells(1)).toEqual([
      asOf,
      '0',
      '0',
      '미산출',
      '0',
      '0',
      '0',
      '0',
      '미제공',
      '미제공',
      '미제공',
    ]);
    expect(cells(2)[0]).toBe(`${partialAsOf}부분 집계`);
    expect(cells(2).slice(1, 4)).toEqual(['5', '0', '0%']);
    expect([...host.querySelectorAll('header a')].map((a) => a.getAttribute('href'))).toEqual([
      '/support/conversations/quality',
      '/support/conversations',
    ]);
  });

  it('AI 응답 실패율 · 재문의율 상태를 스냅숏 없는 날에도 표시하고 null 을 0% 로 보이지 않는다', async () => {
    const aiResponse = {
      status: 'OBSERVED',
      failureCount: 1,
      eligibleCallCount: 3,
      failureRate: 0.3333,
      pendingCount: 2,
      notSentCount: 0,
      abandonedCount: 0,
      provisional: true,
      observedAt: '2026-12-04T00:00:00Z',
    };
    const noCalls = {
      ...aiResponse,
      status: 'NO_ELIGIBLE_CALLS',
      failureCount: 0,
      eligibleCallCount: 0,
      failureRate: null,
      pendingCount: 0,
      provisional: false,
    };
    const observing = {
      status: 'OBSERVING',
      observationDays: 7,
      eligibleTerminalCount: null,
      recontactedCount: null,
      rate: null,
    };
    const recontact = {
      status: 'OBSERVED',
      observationDays: 7,
      eligibleTerminalCount: 4,
      recontactedCount: 1,
      rate: 0.25,
    };
    fetchMock.mockResolvedValueOnce(
      success([
        { ...days[0], aiResponse, recontact: observing },
        { ...days[1], aiResponse: noCalls, recontact, recontactRate: 0.25 },
        days[2],
      ]),
    );
    await render();
    const rows = [...metrics().querySelectorAll('tbody tr')];
    const quality = (index: number) =>
      [...rows[index]!.querySelectorAll('td')].slice(-3).map((td) => td.textContent);
    expect([...metrics().querySelectorAll('thead th')].map((th) => th.textContent)).toContain(
      '재문의율',
    );
    expect(rows[0]?.querySelector('td')?.textContent).toBe('미집계');
    expect(quality(0)).toEqual(['33.33%실패 1 / 대상 3잠정 (대기 2건)', '관측 중(7일)', '미제공']);
    expect(quality(1)).toEqual([
      '미산출실패 0 / 대상 0',
      '25.0%회원 기준재문의 1 / 종료 4',
      '미제공',
    ]);
    expect(metrics().textContent).not.toContain('0.0%');
  });

  it('자동 해결률의 관측 중 · 종료 없음 · 0% 와 비율을 구분하고 고객 확인 하한임을 안내한다', async () => {
    const closed = { maturedTerminalCount: null, confirmedResolutionCount: null, rate: null };
    const observed = {
      status: 'OBSERVED',
      observationDays: 7,
      maturedTerminalCount: 4,
      confirmedResolutionCount: 1,
      rate: 0.25,
    };
    const period = { from: '2026-12-01', to: '2026-12-04' };
    const show = async (resolutions: object[]) => {
      fetchMock.mockResolvedValueOnce(
        success(
          days.map((day, index) => ({ ...day, ...resolutions[index] })),
          period,
        ),
      );
      await (fetchMock.mock.calls.length === 0 ? render() : click('조회'));
      return [...metrics().querySelectorAll('tbody tr')].map(
        (row) => row.querySelector('td:last-child')?.textContent,
      );
    };

    expect(
      await show([
        { automaticResolution: observed, automaticResolutionRate: 0.25 },
        {
          automaticResolution: { ...observed, confirmedResolutionCount: 0, rate: 0 },
          automaticResolutionRate: 0,
        },
        {
          automaticResolution: {
            status: 'NO_ELIGIBLE_TERMINALS',
            observationDays: 7,
            maturedTerminalCount: 0,
            confirmedResolutionCount: 0,
            rate: null,
          },
        },
      ]),
    ).toEqual(['25.0%고객 확인 1 / 종료 4', '0.0%고객 확인 0 / 종료 4', '미산출종료 없음']);
    expect(text()).toContain('고객이 확인한 하한');

    expect(
      await show([
        { automaticResolution: { status: 'OBSERVING', observationDays: 7, ...closed } },
        { automaticResolution: { status: 'BEFORE_EVIDENCE', observationDays: 7, ...closed } },
        { automaticResolution: { status: 'DISABLED', observationDays: null, ...closed } },
      ]),
    ).toEqual(['관측 중(7일)', '미산출고객 확인 기록 전', '미산출관측 꺼짐']);

    // 어긋난 값은 그 칸만 확인 불가다. 칸이 없으면(이전 BE) 미제공이다
    expect(await show([{ automaticResolution: observed, automaticResolutionRate: 0.5 }])).toEqual([
      '확인 불가',
      '미제공',
      '미제공',
    ]);
  });

  it('비용의 미집계, 관측된 0, 미관측 분류와 저장 시각을 구분한다', async () => {
    fetchMock.mockResolvedValueOnce(success());
    await render();
    const [missing, observed, unobserved] = costs().querySelectorAll('tbody');
    expect(missing?.textContent).toBe('2026-12-01미집계');
    expect(observed?.querySelector('time')?.dateTime).toBe(capturedAt);
    expect(observed?.querySelector('th')?.rowSpan).toBe(2);
    expect(observed?.textContent).toContain('합성 모델미기록0.000000 USD미관측미관측0.000001 USD');
    expect(observed?.textContent).toContain('다른 합성 모델합성 공급자');
    expect(unobserved?.textContent).toContain('비용 미관측 · 보존된 호출 기록 없음');
    expect(unobserved?.textContent).toContain('조회 시점에 보존된 원장 확인');
    expect(unobserved?.textContent).not.toContain('0.000000 USD');
  });

  it('비용 조회 실패나 일부 손상은 상담 수치를 가리지 않는다', async () => {
    fetchMock.mockResolvedValueOnce(
      success([
        days[0],
        {
          ...days[1],
          aiUsage: {
            status: 'OBSERVED',
            capturedAt,
            groups: [group, { ...group, model: '손상 그룹', measuredCostMicros: undefined }],
          },
        },
        { ...days[2], aiUsage: stored.aiUsage },
      ]),
    );
    await render();
    expect(
      [...metrics().querySelectorAll('tbody tr:last-child td')].map((cell) => cell.textContent),
    ).toContain('0%');
    const [, malformed, unavailableCost] = costs().querySelectorAll('tbody');
    expect(malformed?.textContent).toBe('2026-12-02비용 조회 불가');
    expect(unavailableCost?.textContent).toBe('2026-12-03비용 조회 불가');
    expect(host.querySelector('[role="alert"]')).toBeNull();
  });

  it('모든 날짜가 미집계인 경우 저장 집계 없음으로 표시한다', async () => {
    fetchMock.mockResolvedValueOnce(
      success(days.map(({ metricDate }) => ({ metricDate, ...empty }))),
    );
    await render();
    expect(host.querySelector('[role="status"]')?.textContent).toContain('저장된 집계가 없습니다.');
    expect(host.querySelector('table')).toBeNull();
    expect(host.querySelector('details')?.textContent).toContain('0건과 집계 없음 구분');
  });

  it.each([401, 403])(
    '%i 권한 응답은 공용 안내를 표시하고 지표와 기간 폼을 숨긴다',
    async (status) => {
      fetchMock.mockResolvedValueOnce(
        Response.json({ dataHeader: { success: false } }, { status }),
      );
      await render();
      expect(text()).toContain(status === 401 ? '로그인이 만료되었습니다.' : FORBIDDEN_TITLE);
      expect(host.querySelector('table, form, details')).toBeNull();
      expect(replace).toHaveBeenCalledTimes(status === 401 ? 1 : 0);
    },
  );

  it('기간이 잘못되면 요청하지 않고, 고친 기간은 마지막 날짜를 제외해 다시 읽는다', async () => {
    const next = { from: initialPeriod.from, to: '2026-12-02' };
    fetchMock
      .mockResolvedValueOnce(success())
      .mockResolvedValueOnce(success(days.slice(0, 1), next));
    await render();
    const [from, to] = dates() as [HTMLInputElement, HTMLInputElement];
    await change(to, initialPeriod.from);
    await click('조회');
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(from.getAttribute('aria-invalid')).toBe('true');
    expect(host.querySelector('[role="alert"]')?.textContent).toBe(METRICS_PERIOD_ERROR);

    await change(to, next.to);
    await click('조회');
    expect(fetchMock.mock.calls[1]?.[0]).toBe(path.replace('to=2026-12-04', 'to=2026-12-02'));
    expect(host.querySelector('[role="alert"]')).toBeNull();
    expect(text()).toContain('저장된 집계가 없습니다.');
  });

  it('잘못된 응답은 집계 없음으로 만들지 않고 현재 기간만 다시 불러온다', async () => {
    fetchMock.mockResolvedValueOnce(success([])).mockResolvedValueOnce(success());
    await render();
    expect(host.querySelector('[role="alert"]')?.textContent).toBe(LOAD_FAILED);
    expect(text()).not.toContain('저장된 집계가 없습니다.');
    button('다시 불러오기').focus();
    await click('다시 불러오기');
    expect(document.activeElement).toBe(button('조회'));
    expect(host.querySelector('[role="status"]')?.textContent).toBe('일별 지표를 불러왔습니다.');
    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual([path, path]);
    expect(host.querySelector('table')).not.toBeNull();
  });
});
