// @vitest-environment jsdom

import { act, type ComponentProps, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import SalesReportsPage from '@/app/(console)/reports/sales/page';
import { JobDetailView } from '@/components/job/JobDetailView';
import { jobApiPath } from '@/lib/job/detail';
import { trackedJobs } from '@/lib/job/tracked-jobs';
import { SALES_REPORT_OPERATOR_HEADER } from '@/lib/sales-report/query';
import { SalesReportJobResult } from './SalesReportJobResult';
import { SalesReportRequest } from './SalesReportRequest';

const readCookie = vi.hoisted(() => vi.fn());
vi.mock('next/headers', () => ({ cookies: async () => ({ get: readCookie }) }));
vi.mock('next/link', () => ({
  default: (props: ComponentProps<'a'>) => <a {...props} />,
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));

const OPERATOR = '4611686018427387930';
const JOB = '4611686018427387931';
const REPORT = '4611686018427387932';
const API = '/api/v1/admin/reports/sales';
const WEEKLY = { code: 'WEEKLY', name: '주간', description: '' };
const receipt = { jobId: JOB, periodType: WEEKLY, startDate: '2026-11-16', endDate: '2026-11-22' };
const report = {
  ...receipt,
  reportId: REPORT,
  source: { code: 'REQUESTED', name: '요청 생성', description: '' },
  definitionVersion: 'v1',
  generatedAt: '2026-11-23T22:30:00Z',
};
const job = {
  jobId: JOB,
  type: 'SALES_REPORT',
  typeName: '매출 리포트 생성',
  status: { code: 'SUCCEEDED', name: '완료', description: '' },
  progressPercent: 100,
  progressMessage: null,
  notice: null,
  cancellable: false,
  requestedAt: '2025-01-13T00:00:00Z',
  finishedAt: '2025-01-13T00:01:00Z',
};

function reply(dataBody: unknown, status = 200, code: string | null = null, headers?: HeadersInit) {
  return Response.json(
    { dataHeader: { success: status < 400, resultCode: code }, dataBody },
    { status, headers },
  );
}

function page(contents: unknown[]) {
  return reply({ contents, page: 0, size: 20, totalPages: 1, totalElements: contents.length });
}

describe('어드민 매출 리포트 생성과 결과 이동', () => {
  const fetchMock = vi.fn<typeof fetch>();
  let node: HTMLElement;
  let root: Root;

  beforeEach(() => {
    sessionStorage.clear();
    fetchMock.mockReset();
    readCookie.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    node = document.createElement('div');
    document.body.append(node);
    root = createRoot(node);
  });
  afterEach(async () => {
    await act(async () => root.unmount());
    trackedJobs.untrack(JOB);
    node.remove();
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });
  const render = (content: ReactNode) => act(async () => root.render(content));
  const form = () => node.querySelector('form')!;
  const submit = async () =>
    act(async () => form().dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })));
  const renderRequest = () =>
    render(<SalesReportRequest operatorId={OPERATOR} initialPeriod="WEEKLY" />);
  const setDate = async (date: string) => {
    const input = node.querySelector('input')!;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, date);
      input.dispatchEvent(new Event('input', { bubbles: true }));
    });
  };

  it.each([
    ['ADMIN', OPERATOR, true],
    ['OWNER', OPERATOR, true],
    ['MANAGER', OPERATOR, false],
    ['STAFF', OPERATOR, false],
    ['ADMIN', '0', false],
    [undefined, undefined, false],
  ])('역할 %s와 유효한 계정에서만 생성 동작을 노출한다', async (role, sub, visible) => {
    readCookie.mockReturnValue(
      role
        ? {
            value: `fixture.${Buffer.from(JSON.stringify({ role, sub })).toString('base64url')}.fixture`,
          }
        : undefined,
    );
    fetchMock.mockResolvedValue(page([]));
    await render(
      await SalesReportsPage({ params: Promise.resolve({}), searchParams: Promise.resolve({}) }),
    );
    expect(node.textContent).toContain('매출 리포트');
    expect(Boolean(node.querySelector('form'))).toBe(visible);
    expect(fetchMock.mock.calls.every(([, init]) => !init?.method || init.method === 'GET')).toBe(
      true,
    );
  });

  it('기간과 선택 날짜를 본문 없이 전송하고 연타를 막으며 확정 기간과 작업을 표시한다', async () => {
    let accept!: (response: Response) => void;
    fetchMock.mockImplementation(
      () =>
        new Promise((resolve) => {
          accept = resolve;
        }),
    );
    await renderRequest();
    await setDate('2026-11-18');
    await act(async () => {
      const submitEvent = () => new Event('submit', { bubbles: true, cancelable: true });
      form().dispatchEvent(submitEvent());
      form().dispatchEvent(submitEvent());
    });
    expect(fetchMock).toHaveBeenCalledOnce();
    const [path, init] = fetchMock.mock.calls[0]!;
    expect(path).toBe(API + '?period=WEEKLY&date=2026-11-18');
    expect(init).toMatchObject({ method: 'POST', credentials: 'same-origin' });
    expect(init?.body).toBeUndefined();
    const headers = new Headers(init?.headers);
    expect(headers.get(SALES_REPORT_OPERATOR_HEADER)).toBe(OPERATOR);
    expect(headers.get('Idempotency-Key')).toMatch(/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/);
    await act(async () => accept(reply(receipt, 202)));
    expect(node.querySelector('form')).toBeNull();
    expect(node.textContent).toContain('리포트 생성 요청을 접수했습니다.');
    expect(node.textContent).toContain('주간 2026-11-16 ~ 2026-11-22');
    expect(node.querySelector(`a[href="/jobs/${JOB}"]`)).not.toBeNull();
    expect(trackedJobs.get()).toContain(JOB);
  });

  it('종료되지 않은 기간이 거절되면 다른 기간을 명시적으로 다시 요청할 수 있다', async () => {
    fetchMock.mockResolvedValueOnce(reply(null, 400, 'SALES_REPORT_002'));
    fetchMock.mockResolvedValueOnce(reply(receipt, 202));
    await renderRequest();
    await submit();
    expect(node.textContent).toContain('아직 종료되지 않은 기간입니다.');
    await setDate('2026-11-18');
    await submit();
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([
      API + '?period=WEEKLY',
      API + '?period=WEEKLY&date=2026-11-18',
    ]);
    const [first, second] = fetchMock.mock.calls.map(([, init]) =>
      new Headers(init?.headers).get('Idempotency-Key'),
    );
    expect(first).not.toBe(second);
  });

  it('429가 알려 준 시간 뒤에만 같은 값과 키를 사용자 제출로 다시 보낸다', async () => {
    vi.useFakeTimers();
    fetchMock.mockResolvedValueOnce(reply(null, 429, 'GATEWAY_006', { 'Retry-After': '2' }));
    fetchMock.mockResolvedValueOnce(reply(receipt, 202));
    await renderRequest();
    await setDate('2026-11-18');
    await submit();
    await submit();
    await act(async () => vi.advanceTimersByTime(1999));
    expect(node.querySelector('button')?.disabled).toBe(true);
    expect(fetchMock).toHaveBeenCalledOnce();
    await act(async () => vi.advanceTimersByTime(1));
    expect(node.querySelector('button')?.disabled).toBe(false);
    expect(fetchMock).toHaveBeenCalledOnce();
    await submit();
    const [first, second] = fetchMock.mock.calls;
    expect(first?.[0]).toBe(second?.[0]);
    expect(new Headers(first?.[1]?.headers).get('Idempotency-Key')).toBe(
      new Headers(second?.[1]?.headers).get('Idempotency-Key'),
    );
  });

  it.each([
    [409, 'SALES_REPORT_004', null],
    [409, 'SALES_REPORT_003', null],
    [503, 'SALES_REPORT_502', null],
    [502, null, null],
    [202, null, { ...receipt, jobId: 123 }],
    [202, null, { ...receipt, startDate: '2026-02-30' }],
    [202, null, { ...receipt, periodType: { ...WEEKLY, code: 'MONTHLY' } }],
    [200, null, receipt],
  ])('%s %s 결과가 불명확하면 기존 작업 조회만 남긴다', async (status, code, data) => {
    fetchMock.mockResolvedValueOnce(reply(data, status, code));
    await renderRequest();
    await submit();
    expect(node.textContent).toContain('요청 접수 여부를 확인할 수 없습니다.');
    expect(node.textContent).not.toContain('생성 기능이 꺼져');
    expect(node.querySelector('a[href="/jobs"]')).not.toBeNull();
    expect(node.querySelector('form')).toBeNull();
    expect(trackedJobs.get()).not.toContain(JOB);
    expect(fetchMock).toHaveBeenCalledOnce();
  });

  it('네트워크 오류도 자동으로 다시 보내지 않는다', async () => {
    fetchMock.mockRejectedValueOnce(new TypeError('offline'));
    await renderRequest();
    await submit();
    expect(node.textContent).toContain('요청 접수 여부를 확인할 수 없습니다.');
    expect(node.querySelector('form')).toBeNull();
    expect(fetchMock).toHaveBeenCalledOnce();
  });

  it.each([
    [503, 'SALES_REPORT_501', '생성 기능이 꺼져'],
    [403, 'SECURITY_005', '권한이 없어'],
  ])('%s %s 거절 뒤 기존 저장 목록은 계속 열람할 수 있다', async (status, code, message) => {
    readCookie.mockReturnValue({
      value: `fixture.${Buffer.from(JSON.stringify({ role: 'OWNER', sub: OPERATOR })).toString('base64url')}.fixture`,
    });
    fetchMock.mockResolvedValueOnce(page([report]));
    fetchMock.mockResolvedValueOnce(reply(null, status, code));
    await render(
      await SalesReportsPage({ params: Promise.resolve({}), searchParams: Promise.resolve({}) }),
    );
    await submit();
    expect(node.textContent).toContain(message);
    expect(node.querySelector(`a[href="/reports/sales/${REPORT}"]`)).not.toBeNull();
    expect(node.querySelector('form')).toBeNull();
  });

  it('계정 전환을 확인하면 새 세션으로 목록을 다시 읽고 이전 저장 리포트를 숨긴다', async () => {
    readCookie.mockReturnValue({
      value: `fixture.${Buffer.from(JSON.stringify({ role: 'OWNER', sub: OPERATOR })).toString('base64url')}.fixture`,
    });
    fetchMock.mockResolvedValueOnce(page([report]));
    fetchMock.mockResolvedValueOnce(reply(null, 401, 'BFF_SALES_REPORT_SESSION_CHANGED'));
    fetchMock.mockResolvedValueOnce(reply(null, 403, 'SECURITY_005'));
    await render(
      await SalesReportsPage({ params: Promise.resolve({}), searchParams: Promise.resolve({}) }),
    );
    expect(node.querySelector(`a[href="/reports/sales/${REPORT}"]`)).not.toBeNull();

    await submit();

    expect(node.textContent).toContain('로그인 계정이 바뀌었습니다.');
    expect(node.querySelector(`a[href="/reports/sales/${REPORT}"]`)).toBeNull();
    expect(
      fetchMock.mock.calls.filter(([, init]) => (init?.method ?? 'GET') === 'GET'),
    ).toHaveLength(2);
  });

  it.each([202, 409])('작업 확인 뒤 돌아와도 같은 탭에서 상태 %s를 보존한다', async (status) => {
    fetchMock.mockResolvedValueOnce(
      status === 202 ? reply(receipt, 202) : reply(null, 409, 'SALES_REPORT_004'),
    );
    await renderRequest();
    await submit();
    if (status === 409) {
      const saved = [...node.querySelectorAll('a')].find(
        (a) => a.textContent === '저장된 리포트 목록',
      );
      expect(saved?.getAttribute('href')).toBe('#saved-sales-reports');
    }
    await render(<div>작업 목록</div>);
    await renderRequest();

    expect(fetchMock).toHaveBeenCalledOnce();
    expect(node.querySelector('form')).toBeNull();
    if (status === 202) expect(node.querySelector(`a[href="/jobs/${JOB}"]`)).not.toBeNull();
    else expect(node.textContent).toContain('접수 여부를 확인할 수 없습니다.');

    await render(<SalesReportRequest key="another" operatorId="99" initialPeriod="WEEKLY" />);
    expect(node.querySelector('form')).not.toBeNull();
    await render(
      <SalesReportRequest key="original" operatorId={OPERATOR} initialPeriod="WEEKLY" />,
    );
    const prepare = [...node.querySelectorAll('button')].find(
      (button) => button.textContent === '기존 작업을 확인하고 새 요청 준비',
    );
    await act(async () => prepare?.click());
    expect(node.querySelector('form')).not.toBeNull();
    expect(fetchMock).toHaveBeenCalledOnce();
  });

  it('오래된 성공 작업도 작업 상세의 정확한 리포트 ID로 연결한다', async () => {
    fetchMock.mockResolvedValueOnce(reply({ ...job, salesReportId: REPORT }));
    await render(<JobDetailView jobId={JOB} />);

    expect(node.querySelector('a[href="/reports/sales/' + REPORT + '"]')?.textContent).toBe(
      '저장된 리포트 열기',
    );
    expect(node.querySelector('a[href="/reports/sales"]')).not.toBeNull();
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([jobApiPath(JOB)]);
  });

  it.each([undefined, null, '0', '9223372036854775808', 42])(
    '결과 식별자가 누락되거나 유효하지 않으면 목록 링크만 표시한다 (%s)',
    async (salesReportId) => {
      fetchMock.mockResolvedValueOnce(reply({ ...job, salesReportId }));
      await render(<JobDetailView jobId={JOB} />);

      expect(node.querySelector('a[href^="/reports/sales/"]')).toBeNull();
      expect(node.querySelector('a[href="/reports/sales"]')).not.toBeNull();
      expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([jobApiPath(JOB)]);
    },
  );

  it('요청과 다른 작업의 상세가 오면 리포트 결과를 표시하지 않는다', async () => {
    fetchMock.mockResolvedValueOnce(reply({ ...job, jobId: '1', salesReportId: REPORT }));
    await render(<JobDetailView jobId={JOB} />);

    expect(node.querySelector('a[href^="/reports/sales"]')).toBeNull();
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([jobApiPath(JOB)]);
  });

  it('작업 상세 조회가 거부되면 리포트 링크를 표시하지 않는다', async () => {
    fetchMock.mockResolvedValueOnce(reply(null, 403, 'SECURITY_005'));
    await render(<JobDetailView jobId={JOB} />);

    expect(node.textContent).toContain('이 기능을 사용할 권한이 없습니다.');
    expect(node.querySelector('a[href^="/reports/sales"]')).toBeNull();
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([jobApiPath(JOB)]);
  });

  it.each([
    { ...job, type: 'OTHER' },
    { ...job, status: { ...job.status, code: 'FAILED' } },
    { ...job, status: { ...job.status, code: 'RUNNING' } },
  ])('성공한 매출 리포트 작업에서만 저장 결과를 표시한다', async (candidate) => {
    await render(
      <SalesReportJobResult jobId={JOB} job={{ ...candidate, salesReportId: REPORT }} />,
    );
    expect(node.querySelector('a')).toBeNull();
    expect(fetchMock).not.toHaveBeenCalled();
  });
});
