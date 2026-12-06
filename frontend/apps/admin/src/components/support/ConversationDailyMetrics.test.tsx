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
const asOf = '2026-12-04T00:00:00.123456Z';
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
  ...unavailable,
};
const days = [
  { metricDate: '2026-12-01', ...empty },
  { metricDate: '2026-12-02', ...stored },
  { metricDate: '2026-12-03', ...stored, receivedCount: 5, handoffRate: 0 },
];

const fetchMock = vi.fn<typeof fetch>();
let host: HTMLDivElement;
let root: Root;

function success(data = days, period = initialPeriod) {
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
    const rows = [...host.querySelectorAll('tbody tr')];
    expect(rows.map((row) => row.querySelector('th')?.textContent)).toEqual(
      days.map(({ metricDate }) => metricDate),
    );
    expect(rows[0]?.querySelector('td')?.textContent).toBe('미집계');
    const cells = (index: number) =>
      [...rows[index]!.querySelectorAll('td')].map((td) => td.textContent);
    expect(cells(1)).toEqual([asOf, '0', '0', '미산출', '0', '0', '0', '0']);
    expect(cells(2).slice(1, 4)).toEqual(['5', '0', '0%']);
    expect(host.querySelector('a')?.getAttribute('href')).toBe('/support/conversations');
  });

  it('모든 날짜가 미집계인 경우 저장 집계 없음으로 표시한다', async () => {
    fetchMock.mockResolvedValueOnce(
      success(days.map(({ metricDate }) => ({ metricDate, ...empty }))),
    );
    await render();
    expect(host.querySelector('[role="status"]')?.textContent).toContain('저장된 집계가 없습니다.');
    expect(host.querySelector('table')).toBeNull();
  });

  it.each([401, 403])(
    '%i 권한 응답은 공용 안내를 표시하고 지표와 기간 폼을 숨긴다',
    async (status) => {
      fetchMock.mockResolvedValueOnce(
        Response.json({ dataHeader: { success: false } }, { status }),
      );
      await render();
      expect(text()).toContain(status === 401 ? '로그인이 만료되었습니다.' : FORBIDDEN_TITLE);
      expect(host.querySelector('table, form')).toBeNull();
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
