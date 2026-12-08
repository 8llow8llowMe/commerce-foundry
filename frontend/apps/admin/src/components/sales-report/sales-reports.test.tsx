// @vitest-environment jsdom

import { Blob as NodeBlob } from 'node:buffer';
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { SalesReportDetail } from './SalesReportDetail';
import { SalesReportList } from './SalesReportList';
import { SALES_DETAIL_GUIDE_STEPS, SALES_LIST_GUIDE_STEPS } from './SalesReportGuide';
import { driveSteps, tourSelector } from '@/lib/tour/steps';
import { parseReportQuery } from '@/lib/sales-report/query';
import {
  SALES_REPORT_ID,
  SALES_REPORT_JOB_ID,
  SALES_REPORT_META,
  SALES_REPORT_TOTALS,
  salesReportResult,
} from '@/lib/sales-report/test-fixtures';

vi.mock('next/link', () => ({
  default: (props: ComponentProps<'a'>) => <a {...props} />,
}));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ replace: vi.fn() }),
}));

const ID = SALES_REPORT_ID;
const JOB = SALES_REPORT_JOB_ID;
const API = '/api/v1/admin/reports/sales';
const PATH = '/reports/sales';
const META = SALES_REPORT_META;
const totals = SALES_REPORT_TOTALS;
const noCurrent = {
  orderCount: 0,
  grossAmount: 0,
  refundedAmount: 0,
  netAmount: 0,
  averageOrderAmount: null,
  cancellationOrderCount: 0,
  returnOrderCount: 0,
  cancellationRate: null,
  returnRate: null,
};

function result() {
  const snapshot = salesReportResult();
  const usd = snapshot.currencies[1]!;
  // The detail fixture has a current USD total, which comes with a shipping summary in storage.
  usd.shippingScopes = [{ shippingScope: 'INTERNATIONAL', ...usd.totals }];
  return snapshot;
}

function ok(dataBody: unknown) {
  return Response.json({ dataHeader: { success: true }, dataBody });
}

function fail(status: number) {
  return Response.json({ dataHeader: { success: false }, dataBody: null }, { status });
}

describe('어드민 매출 리포트 조회', () => {
  const fetchMock = vi.fn<typeof fetch>();
  let node: HTMLElement;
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
  const render = (content: React.ReactNode) => act(async () => root.render(content));
  const links = () => [...node.querySelectorAll('a')];

  const guide = () => node.querySelector('details');
  const findSteps = (steps: typeof SALES_LIST_GUIDE_STEPS) =>
    driveSteps(
      { id: 'fixture-v1', steps },
      (target) => node.querySelector(tourSelector(target)) !== null,
    );

  it('목록 가이드에서 기간을 찾고 빈 결과는 행 단계만 생략하며 실패와 권한 없음은 시작 대상을 비운다', async () => {
    const query = parseReportQuery({ periodType: 'WEEKLY' });
    fetchMock.mockResolvedValueOnce(
      ok({ contents: [], page: 0, size: 20, totalPages: 0, totalElements: 0 }),
    );
    await render(<SalesReportList query={query} />);
    expect(guide()?.textContent).toContain('전체·일간·주간·월간');
    expect(guide()?.textContent).not.toContain('생성 요청을 접수했다면');
    expect(findSteps(SALES_LIST_GUIDE_STEPS)).toHaveLength(1);

    fetchMock.mockResolvedValueOnce(fail(503));
    await act(async () => node.querySelector('button')?.click());
    expect(guide()?.textContent).toContain('조회에 실패하면 다시 불러오세요');
    expect(findSteps(SALES_LIST_GUIDE_STEPS)).toBeNull();

    fetchMock.mockResolvedValueOnce(fail(403));
    await act(async () => node.querySelector('button')?.click());
    expect(guide()).toBeNull();
    expect(findSteps(SALES_LIST_GUIDE_STEPS)).toBeNull();
    expect(fetchMock.mock.calls.every(([, init]) => (init?.method ?? 'GET') === 'GET')).toBe(true);
  });

  it('리포트 본문을 읽는 경우에만 통화와 CSV 안내 및 대상이 표시된다', async () => {
    fetchMock
      .mockResolvedValueOnce(ok({ ...META, result: result(), jobId: null, notices: [] }))
      .mockResolvedValueOnce(ok({ ...META, result: null, jobId: null, notices: [] }));
    await render(<SalesReportDetail reportId={ID} />);
    expect(guide()?.textContent).toContain('KRW는 원, USD는 센트');
    expect(guide()?.textContent).toContain('확인된 0');
    expect(findSteps(SALES_DETAIL_GUIDE_STEPS)).toHaveLength(3);

    await act(async () => node.querySelector('button')?.click());
    expect(guide()?.textContent).toContain('CSV도 받을 수 없습니다');
    expect(findSteps(SALES_DETAIL_GUIDE_STEPS)).toHaveLength(1);
    expect(node.textContent).not.toContain('매출 리포트 CSV 받기');
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });

  it('기간 필터와 0부터 시작하는 페이지를 보내고 기간을 바꾸면 첫 페이지로 이동한다', async () => {
    fetchMock.mockResolvedValue(
      ok({ contents: [META], page: 1, size: 20, totalPages: 3, totalElements: 45 }),
    );
    await render(<SalesReportList query={parseReportQuery({ periodType: 'WEEKLY', page: '1' })} />);

    expect(fetchMock.mock.calls[0]?.[0]).toBe(API + '?periodType=WEEKLY&page=1&size=20');
    expect(findSteps(SALES_LIST_GUIDE_STEPS)).toHaveLength(2);
    expect(
      links()
        .find((link) => link.textContent === '주간')
        ?.getAttribute('aria-current'),
    ).toBe('page');
    expect(
      links()
        .find((link) => link.textContent === '일간')
        ?.getAttribute('href'),
    ).toBe(PATH + '?periodType=DAILY');
    expect(
      links()
        .find((link) => link.textContent === '다음')
        ?.getAttribute('href'),
    ).toBe(PATH + '?periodType=WEEKLY&page=2');
    expect(node.querySelector(`a[href="${PATH}/${ID}"]`)?.textContent).toBe(
      '주간 2026-11-16 ~ 2026-11-22',
    );
    expect(node.textContent).toContain('저장됨');
  });

  it('리포트 페이지 오프셋이 서버 저장소의 정수 범위를 넘으면 첫 페이지로 돌아간다', () => {
    expect(parseReportQuery({ page: '107374182' }).page).toBe(107_374_182);
    expect(parseReportQuery({ page: '107374183' }).page).toBe(0);
  });

  it('생성 플래그 기본 OFF에서 볼 수 있는 빈 응답은 빈 목록으로 보고 생성 요청을 보내지 않는다', async () => {
    const query = parseReportQuery({ periodType: 'UNKNOWN', page: '2147483648' });
    fetchMock.mockResolvedValue(
      ok({ contents: [], page: 0, size: 20, totalPages: 0, totalElements: 0 }),
    );
    await render(<SalesReportList query={query} />);
    expect(fetchMock.mock.calls[0]?.[0]).toBe(API + '?page=0&size=20');
    expect(node.textContent).toContain('저장된 리포트가 없습니다.');
    expect([...node.querySelectorAll('button')].map((button) => button.textContent)).toEqual([
      '새로 고침',
      '단계별 안내 시작',
    ]);
    expect(fetchMock.mock.calls.every(([, init]) => (init?.method ?? 'GET') === 'GET')).toBe(true);
  });

  it('저장 당시의 기간·정의를 읽고 승인 수치와 통화별 최소 단위, 실제 작업 상태를 구분한다', async () => {
    fetchMock.mockImplementation(async (input) =>
      input === API + '/' + ID
        ? ok({ ...META, result: result(), notices: ['저장 스냅숏 안내'] })
        : ok({ jobId: JOB, status: { code: 'RUNNING', name: '실행 중', description: '' } }),
    );
    await render(<SalesReportDetail reportId={ID} />);
    const krw = node.querySelector('[aria-label="KRW 매출"]');
    const usd = node.querySelector('[aria-label="USD 매출"]');
    expect(krw?.textContent).toContain('12,000원');
    expect(krw?.textContent).toContain('12.34%');
    expect(krw?.textContent).toContain('최초 승인 원금');
    expect(usd?.textContent).toContain('-$1.25');
    expect(usd?.textContent).not.toContain('원');
    expect(node.textContent).toContain('2026-11-09 ~ 2026-11-15');
    expect(node.textContent).toContain('Asia/Seoul');
    expect(node.textContent).toContain('정의 버전v1');
    expect(node.textContent).toContain('저장 스냅숏 안내');
    expect(node.textContent).toContain('실행 중');
    expect(
      links()
        .find((link) => link.textContent === '작업 상세')
        ?.getAttribute('href'),
    ).toBe('/jobs/' + JOB);
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([
      API + '/' + ID,
      '/api/v1/admin/jobs/' + JOB,
    ]);
  });

  it('상세를 새로 고치면 나중에 도착한 AI 요약을 원문 순서의 평문으로 표시한다', async () => {
    const detail = { ...META, jobId: null, result: result(), notices: ['저장 스냅숏 안내'] };
    const lines = ['  첫 번째 요약  ', '<strong>두 번째 요약</strong>', '**세 번째 요약**'];
    let respond!: (response: Response) => void;
    const refreshed = new Promise<Response>((resolve) => {
      respond = resolve;
    });
    fetchMock.mockResolvedValueOnce(ok(detail)).mockReturnValueOnce(refreshed);
    await render(<SalesReportDetail reportId={ID} />);

    const summaryHeading = () =>
      [...node.querySelectorAll('h2')].find((heading) => heading.textContent === 'AI 요약');
    const krw = () => node.querySelector('[aria-label="KRW 매출"]');
    expect(summaryHeading()).toBeUndefined();
    expect(krw()?.textContent).toContain('9,000원');
    expect(fetchMock).toHaveBeenCalledTimes(1);

    const refresh = [...node.querySelectorAll('button')].find(
      (button) => button.textContent === '새로 고침',
    );
    expect(refresh?.disabled).toBe(false);
    await act(async () => refresh!.click());
    expect(refresh?.disabled).toBe(true);
    await act(async () => respond(ok({ ...detail, aiSummary: { lines } })));

    const heading = summaryHeading();
    const summary = heading?.closest('section');
    const notices = node.querySelector('[aria-label="리포트 안내"]');
    expect(heading?.id).toBeTruthy();
    expect(summary?.getAttribute('aria-labelledby')).toBe(heading?.id);
    expect(notices?.compareDocumentPosition(summary!)).toBe(Node.DOCUMENT_POSITION_FOLLOWING);
    expect(summary?.compareDocumentPosition(krw()!)).toBe(Node.DOCUMENT_POSITION_FOLLOWING);
    expect([...summary!.querySelectorAll('ul > li')].map((line) => line.textContent)).toEqual(
      lines,
    );
    expect(summary?.querySelector('li *')).toBeNull();
    expect(krw()?.textContent).toContain('9,000원');
    expect(refresh?.disabled).toBe(false);
    expect(
      fetchMock.mock.calls.map(([path, init]) => [path, init?.method ?? 'GET', init?.cache]),
    ).toEqual([
      [API + '/' + ID, 'GET', 'no-store'],
      [API + '/' + ID, 'GET', 'no-store'],
    ]);
  });

  it.each([
    { label: 'null', aiSummary: null },
    { label: 'lines 누락', aiSummary: {} },
    { label: '배열이 아닌 lines', aiSummary: { lines: '요약' } },
    { label: '빈 배열', aiSummary: { lines: [] } },
    { label: '빈 문자열', aiSummary: { lines: ['표시할 문장', ''] } },
    { label: '공백 문자열', aiSummary: { lines: ['표시할 문장', ' \t\n'] } },
    { label: '문자열이 아닌 항목', aiSummary: { lines: ['표시할 문장', 1] } },
  ])('AI 요약이 $label 형식이면 요약만 숨기고 기존 지표를 표시한다', async ({ aiSummary }) => {
    fetchMock.mockResolvedValue(
      ok({ ...META, jobId: null, result: result(), notices: [], aiSummary }),
    );
    await render(<SalesReportDetail reportId={ID} />);

    expect([...node.querySelectorAll('h2')].map((heading) => heading.textContent)).not.toContain(
      'AI 요약',
    );
    expect(node.textContent).not.toContain('표시할 문장');
    expect(node.querySelector('[aria-label="KRW 매출"]')?.textContent).toContain('9,000원');
    expect(node.textContent).toContain('매출 리포트 CSV 받기');
  });

  it.each(['v1', 'v2'] as const)(
    '%s의 기존 CSV를 추가 요청 없이 저장한다',
    async (definitionVersion) => {
      const snapshot = result();
      snapshot.currencies[0]!.topProducts[0]!.productName = ' =SUM(1,2), "예시"';
      snapshot.currencies[1]!.totals.netAmount = -Number.MAX_SAFE_INTEGER;
      const currencies =
        definitionVersion === 'v2'
          ? snapshot.currencies.map((section) => ({
              ...section,
              dailyNetSales: [{ date: '2026-11-20', netAmount: section.totals.netAmount }],
            }))
          : snapshot.currencies;
      fetchMock.mockResolvedValue(
        ok({
          ...META,
          jobId: null,
          definitionVersion,
          result: {
            ...snapshot,
            currencies,
            truncatedDates: ['2026-11-19'],
            previousMissingDateCount: 2,
          },
          notices: ['저장 스냅숏 안내', '＋1', '\t문구', '@합계', '쉼표, 인용부호 "와" 줄바꿈\r\n'],
        }),
      );
      await render(<SalesReportDetail reportId={ID} />);

      const createObjectURL = vi
        .fn<(blob: Blob) => string>()
        .mockImplementationOnce(() => {
          throw new Error('Blob URL을 만들 수 없음');
        })
        .mockReturnValue('blob:report');
      const revokeObjectURL = vi.fn();
      const clicked = vi.fn<(filename: string, href: string) => void>();
      const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (
        this: HTMLAnchorElement,
      ) {
        clicked(this.download, this.href);
      });
      vi.stubGlobal(
        'URL',
        Object.assign(class extends URL {}, { createObjectURL, revokeObjectURL }),
      );
      vi.stubGlobal('Blob', NodeBlob);
      vi.useFakeTimers();
      try {
        const button = [...node.querySelectorAll('button')].find(
          (item) => item.textContent === '매출 리포트 CSV 받기',
        );
        expect(button).toBeDefined();
        await act(async () => button!.click());
        expect(node.querySelector('[role="alert"]')?.textContent).toContain('내려받지 못했습니다');
        expect(clicked).not.toHaveBeenCalled();

        await act(async () => button!.click());
        expect(node.querySelector('[role="alert"]')).toBeNull();
        expect(clicked).toHaveBeenCalledExactlyOnceWith(
          `sales-report-2026-11-16-2026-11-22-${ID}.csv`,
          'blob:report',
        );

        const blob = createObjectURL.mock.calls[1]![0];
        expect(blob.type).toBe('text/csv;charset=utf-8');
        expect([...new Uint8Array(await blob.slice(0, 3).arrayBuffer())]).toEqual([239, 187, 191]);
        const csv = await blob.text();
        expect(csv).toContain('"기본 정보","","","정의 버전","' + definitionVersion + '",""');
        expect(csv).not.toContain('2026-11-20');
        expect(csv).toContain('"이번 기간 합계","KRW","","순매출",9000,"원"');
        expect(csv).toContain('"기본 정보","","","상품 집계 일부인 날짜","2026-11-19",""');
        expect(csv).toContain('"기본 정보","","","직전 기간 기록 없는 날짜 수",2,"일"');
        expect(csv).toContain('"안내","\'＋1",""\r\n');
        expect(csv).toContain('"안내","\'\t문구",""\r\n');
        expect(csv).toContain('"안내","\'@합계",""\r\n');
        expect(csv).toContain('"안내","쉼표, 인용부호 ""와"" 줄바꿈\r\n",""\r\n');
        expect(csv).toContain('"상위 상품","KRW","\' =SUM(1,2), ""예시"""');
        expect(csv).toContain('"이번 기간 합계","USD","","순매출",-9007199254740991,"센트"');
        expect(csv).toContain('"이번 기간 합계","USD","","객단가",,"센트"');
        expect(csv).toContain('"기본 정보","","","기록 없는 날짜","2026-11-18",""');
        expect(fetchMock.mock.calls.map(([url]) => url)).toEqual([API + '/' + ID]);
        vi.runAllTimers();
        expect(revokeObjectURL).toHaveBeenCalledWith('blob:report');
      } finally {
        vi.useRealTimers();
        click.mockRestore();
      }
    },
  );

  it('읽을 수 없는 버전에서는 CSV 버튼을 표시하지 않는다', async () => {
    fetchMock.mockResolvedValue(
      ok({ ...META, jobId: null, definitionVersion: 'v3', result: result(), notices: [] }),
    );
    await render(<SalesReportDetail reportId={ID} />);
    expect(node.textContent).toContain('저장된 리포트 내용을 표시할 수 없습니다.');
    expect(node.textContent).not.toContain('매출 리포트 CSV 받기');
  });

  const reportTable = (currency: string, title: string) =>
    [...node.querySelectorAll<HTMLTableElement>(`[aria-label="${currency} 매출"] table`)].find(
      (table) => table.caption?.textContent?.startsWith(title),
    );
  const trendTable = (currency: string) => reportTable(currency, '일별 순매출 추이');

  it('v1의 기존 합계와 CSV를 표시하며 일별 값은 읽지 않는다', async () => {
    const content = result();
    fetchMock.mockResolvedValue(
      ok({
        ...META,
        jobId: null,
        result: {
          ...content,
          currencies: content.currencies.map((section) => ({
            ...section,
            dailyNetSales: [{ date: META.startDate, netAmount: 9000 }],
          })),
        },
        notices: [],
      }),
    );
    await render(<SalesReportDetail reportId={ID} />);

    expect(node.textContent).toContain('이 리포트에는 일별 순매출이 저장되지 않았습니다.');
    expect(node.textContent).toContain('매출 리포트 CSV 받기');
    expect(node.textContent).toContain('9,000원');
    expect(trendTable('KRW')).toBeUndefined();
    expect(trendTable('USD')).toBeUndefined();
  });

  it('v2는 같은 통화의 실제 일별 금액과 기록 없음, 저장된 0을 구분한다', async () => {
    const content = result();
    const [krw, usd] = content.currencies;
    const largest = Number.MAX_SAFE_INTEGER;
    fetchMock.mockResolvedValue(
      ok({
        ...META,
        jobId: null,
        definitionVersion: 'v2',
        result: {
          ...content,
          truncatedDates: ['2026-11-19'],
          currencies: [
            {
              ...krw,
              dailyNetSales: [
                { date: META.startDate, netAmount: 6000 },
                { date: '2026-11-17', netAmount: 0 },
                { date: META.endDate, netAmount: 3000 },
              ],
            },
            {
              ...usd,
              totals: {
                ...usd!.totals,
                grossAmount: 0,
                refundedAmount: largest,
                netAmount: -largest,
              },
              comparison: {
                ...usd!.comparison,
                previousNetAmount: 0,
                netAmount: { difference: -largest, rate: null },
              },
              dailyNetSales: [{ date: META.endDate, netAmount: -largest }],
            },
          ],
        },
        notices: [],
      }),
    );
    await render(<SalesReportDetail reportId={ID} />);

    const krwHeader = node.querySelector('[aria-label="KRW 매출"] > div:first-child');
    expect(krwHeader?.textContent).toContain('이번 기간 부분 관측');
    expect(trendTable('KRW')?.caption?.textContent).toContain('KRW · 부분 관측 · 7일 중 3일 기록');
    expect(trendTable('USD')?.caption?.textContent).toContain('USD · 부분 관측 · 7일 중 1일 기록');
    const krwRows = trendTable('KRW')!.tBodies[0]!.rows;
    const usdRows = trendTable('USD')!.tBodies[0]!.rows;
    const fill = (cell: HTMLTableCellElement) =>
      cell.querySelector<HTMLElement>('[aria-hidden="true"] [style]');
    expect(krwRows).toHaveLength(7);
    expect(krwRows[0]!.cells[0]!.getAttribute('scope')).toBe('row');
    expect(krwRows[0]!.cells[0]!.querySelector('time')?.dateTime).toBe(META.startDate);
    expect(krwRows[0]!.cells[1]!.textContent).toBe('6,000원');
    expect(fill(krwRows[0]!.cells[1]!)?.style.width).toBe('50%');
    expect(krwRows[1]!.cells[1]!.textContent).toBe('0원');
    expect(fill(krwRows[1]!.cells[1]!)).toBeNull();
    expect(krwRows[2]!.cells[1]!.textContent).toBe('기록 없음');
    expect(krwRows[2]!.cells[1]!.querySelector('[aria-hidden]')).toBeNull();
    expect(krwRows[3]!.cells[1]!.textContent).toBe('기록 없음');
    expect(krwRows[6]!.cells[0]!.textContent).toBe(META.endDate);
    expect(fill(krwRows[6]!.cells[1]!)?.style.width).toBe('25%');
    expect(usdRows[0]!.cells[1]!.textContent).toBe('기록 없음');
    expect(usdRows[6]!.cells[1]!.textContent).toBe('-$90,071,992,547,409.91');
    expect(fill(usdRows[6]!.cells[1]!)?.style.width).toBe('50%');
    expect(fill(usdRows[6]!.cells[1]!)?.classList.contains('right-1/2')).toBe(true);
    expect(node.textContent).toContain('상품 집계가 일부인 날짜');
    expect(node.textContent).toContain('직전 기간 대비');
    expect(node.textContent).toContain('매출 리포트 CSV 받기');
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([API + '/' + ID]);
  });

  it('통화 섹션이 없는 저장 리포트에는 빈 안내와 CSV만 남긴다', async () => {
    const content = result();
    fetchMock.mockResolvedValue(
      ok({
        ...META,
        jobId: null,
        definitionVersion: 'v2',
        result: {
          ...content,
          currencies: [],
          missingDates: Array.from({ length: 7 }, (_, index) => `2026-11-${16 + index}`),
          previousMissingDateCount: 7,
          sourceDefinitionVersions: [],
        },
        notices: [],
      }),
    );
    await render(<SalesReportDetail reportId={ID} />);

    expect(node.textContent).toContain('저장된 매출 수치가 없습니다.');
    expect(guide()?.textContent).not.toContain('통화별 매출과 직전 기간 비교');
    expect(guide()?.textContent).toContain('CSV 받기');
    expect(findSteps(SALES_DETAIL_GUIDE_STEPS)).toHaveLength(2);
    expect(node.textContent).toContain('매출 리포트 CSV 받기');
    expect(node.querySelector('table')).toBeNull();
    expect(node.querySelector('[aria-label="KRW 매출"], [aria-label="USD 매출"]')).toBeNull();
  });

  it('전역 누락일이 없어도 완전 관측과 결제수단만 존재하는 통화를 구분한다', async () => {
    const content = result();
    const [krw, usd] = content.currencies;
    const dates = Array.from({ length: 7 }, (_, index) => `2026-11-${16 + index}`);
    fetchMock.mockResolvedValue(
      ok({
        ...META,
        jobId: null,
        definitionVersion: 'v2',
        result: {
          ...content,
          missingDates: [],
          truncatedDates: [META.startDate],
          currencies: [
            {
              ...krw,
              dailyNetSales: dates.map((date, index) => ({ date, netAmount: index ? 1500 : 0 })),
            },
            {
              ...usd,
              totals: noCurrent,
              shippingScopes: [],
              paymentMethods: [{ method: 'PAYPAL', approvalCount: 1, grossApprovedAmount: 125 }],
              dailyNetSales: [],
            },
          ],
        },
        notices: [],
      }),
    );
    await render(<SalesReportDetail reportId={ID} />);

    const krwTrend = trendTable('KRW')!;
    const usdTrend = trendTable('USD')!;
    expect(krwTrend.caption?.textContent).toContain('KRW · 전체 날짜 관측 · 7일 중 7일 기록');
    expect(krwTrend.tBodies[0]?.rows[0]?.cells[1]?.textContent).toBe('0원');
    expect(usdTrend.caption?.textContent).toContain('USD · 미관측 · 7일 중 0일 기록');
    expect(usdTrend.textContent).toContain('이 기간에 저장된 일별 순매출 기록이 없습니다.');
    expect(usdTrend.querySelector('[aria-hidden]')).toBeNull();
    const usdSection = node.querySelector('[aria-label="USD 매출"]');
    expect(usdSection?.textContent).toContain('이번 기간에 이 통화의 매출 요약 기록이 없습니다.');
    expect(usdSection?.textContent).toContain('$1.25');
    expect(usdSection?.textContent).not.toContain('$0.00');
    const usdComparison = reportTable('USD', '직전 기간 대비')!;
    expect(usdComparison.caption?.textContent).toContain('직전 기간 날짜별 관측 범위 확인 불가');
    const usdNet = usdComparison.tBodies[0]!.rows[2]!.cells;
    expect([...usdNet].map((cell) => cell.textContent)).toEqual([
      '순매출',
      '기록 없음',
      '$10.00',
      '—',
      '—',
    ]);
    expect(usdNet[1]?.querySelector('[aria-hidden]')).toBeNull();
  });

  it.each([
    { missing: 0, label: '전체 날짜 관측', previous: '0원' },
    { missing: 6, label: '부분 관측', previous: '0원' },
    { missing: 7, label: '미관측', previous: '기록 없음' },
  ])('단일 통화에서 직전 요약일이 $missing일 비어 있을 때의 비교', async (testCase) => {
    const content = result();
    const [krw] = content.currencies;
    const previousOrders = 7 - testCase.missing;
    const previousGross = previousOrders * 1000;
    fetchMock.mockResolvedValue(
      ok({
        ...META,
        jobId: null,
        result: {
          ...content,
          missingDates: [],
          previousMissingDateCount: testCase.missing,
          currencies: [
            {
              ...krw,
              comparison: {
                previousOrderCount: previousOrders,
                previousGrossAmount: previousGross,
                previousNetAmount: 0,
                orderCount: { difference: 2 - previousOrders, rate: null },
                grossAmount: { difference: 12000 - previousGross, rate: null },
                netAmount: { difference: 9000, rate: null },
              },
            },
          ],
        },
        notices: [],
      }),
    );
    await render(<SalesReportDetail reportId={ID} />);
    const comparison = reportTable('KRW', '직전 기간 대비')!;
    expect(comparison.caption?.textContent).toContain('이번 기간 날짜별 관측 범위 확인 불가');
    expect(comparison.caption?.textContent).toContain('직전 기간 ' + testCase.label);
    const net = comparison.tBodies[0]!.rows[2]!.cells;
    expect(net[2]?.textContent).toBe(testCase.previous);
    expect(net[3]?.textContent).toBe(testCase.missing === 7 ? '—' : '9,000원');
  });

  it.each([
    {
      label: '월간 윤일',
      periodType: { code: 'MONTHLY', name: '월간', description: '' },
      startDate: '2024-02-01',
      endDate: '2024-02-29',
      previousStartDate: '2024-01-01',
      previousEndDate: '2024-01-31',
      dayCount: 29,
    },
    {
      label: '일간 연초',
      periodType: { code: 'DAILY', name: '일간', description: '' },
      startDate: '2027-01-01',
      endDate: '2027-01-01',
      previousStartDate: '2026-12-31',
      previousEndDate: '2026-12-31',
      dayCount: 1,
    },
  ])(
    '매장 달력의 $label 날짜와 빈 통화 추이를 구분한다',
    async ({ periodType, startDate, endDate, previousStartDate, previousEndDate, dayCount }) => {
      const content = result();
      fetchMock.mockResolvedValue(
        ok({
          ...META,
          jobId: null,
          definitionVersion: 'v2',
          periodType,
          startDate,
          endDate,
          result: {
            ...content,
            periodType: periodType.code,
            startDate,
            endDate,
            previousStartDate,
            previousEndDate,
            zone: 'America/Los_Angeles',
            missingDates: [],
            currencies: [
              { ...content.currencies[0], dailyNetSales: [{ date: endDate, netAmount: 100 }] },
              {
                ...content.currencies[1],
                totals: noCurrent,
                shippingScopes: [],
                dailyNetSales: [],
              },
            ],
          },
          notices: [],
        }),
      );
      await render(<SalesReportDetail reportId={ID} />);

      const rows = trendTable('KRW')!.tBodies[0]!.rows;
      expect(rows).toHaveLength(dayCount);
      expect(rows[0]!.cells[0]!.textContent).toBe(startDate);
      expect(rows[dayCount - 1]!.cells[0]!.querySelector('time')?.dateTime).toBe(endDate);
      expect(rows[dayCount - 1]!.cells[1]!.textContent).toBe('100원');
      expect(trendTable('USD')?.textContent).toContain(
        '이 기간에 저장된 일별 순매출 기록이 없습니다.',
      );
      expect(node.textContent).toContain('America/Los_Angeles');
    },
  );

  it.each([
    { label: '필드 누락', points: undefined },
    { label: '없는 달력 날짜', points: [{ date: '2026-11-31', netAmount: 1 }] },
    { label: '기간 밖 날짜', points: [{ date: '2026-11-15', netAmount: 1 }] },
    { label: '누락일 충돌', points: [{ date: '2026-11-18', netAmount: 1 }] },
    {
      label: '중복 날짜',
      points: [
        { date: META.startDate, netAmount: 1 },
        { date: META.startDate, netAmount: 2 },
      ],
    },
    {
      label: '역순 날짜',
      points: [
        { date: META.endDate, netAmount: 1 },
        { date: META.startDate, netAmount: 2 },
      ],
    },
    {
      label: '안전 정수 초과',
      points: [{ date: META.startDate, netAmount: Number.MAX_SAFE_INTEGER + 1 }],
    },
  ])('v2의 $label 추이는 제외하고 다른 통화와 기존 결과를 표시한다', async ({ points }) => {
    const content = result();
    fetchMock.mockResolvedValue(
      ok({
        ...META,
        jobId: null,
        definitionVersion: 'v2',
        result: {
          ...content,
          currencies: [
            { ...content.currencies[0], dailyNetSales: points },
            {
              ...content.currencies[1],
              dailyNetSales: [{ date: META.startDate, netAmount: -125 }],
            },
          ],
        },
        notices: [],
      }),
    );
    await render(<SalesReportDetail reportId={ID} />);

    expect(trendTable('KRW')).toBeUndefined();
    expect(node.querySelector('[aria-label="KRW 매출"]')?.textContent).toContain(
      '일별 순매출을 표시할 수 없습니다.',
    );
    expect(trendTable('USD')?.textContent).toContain('-$1.25');
    expect(node.textContent).toContain('9,000원');
    expect(node.textContent).toContain('매출 리포트 CSV 받기');
  });

  it('저장된 기간·카테고리 값을 같은 통화 안에서 부호가 있는 막대로 표시한다', async () => {
    const content = result();
    const [krw, usd] = content.currencies;
    const largest = Number.MAX_SAFE_INTEGER;
    const krwCategories = [
      ...krw!.categories,
      {
        rootCategoryId: '11',
        rootCategoryName: '환불을 반영한 긴 카테고리 이름',
        classified: true,
        quantity: 1,
        lineAmount: -6000,
      },
      {
        rootCategoryId: '12',
        rootCategoryName: '영 원',
        classified: true,
        quantity: 0,
        lineAmount: 0,
      },
    ];
    fetchMock.mockResolvedValue(
      ok({
        ...META,
        jobId: null,
        result: {
          ...content,
          previousMissingDateCount: 1,
          truncatedDates: ['2026-11-19'],
          currencies: [
            {
              ...krw,
              comparison: {
                ...krw!.comparison,
                previousNetAmount: 4500,
                netAmount: { difference: 4500, rate: 1 },
              },
              categories: krwCategories,
            },
            {
              ...usd,
              totals: {
                ...usd!.totals,
                grossAmount: 0,
                refundedAmount: largest,
                netAmount: -largest,
              },
              comparison: {
                ...usd!.comparison,
                previousGrossAmount: 0,
                previousNetAmount: 0,
                grossAmount: { difference: 0, rate: null },
                netAmount: { difference: -largest, rate: null },
              },
            },
          ],
        },
        notices: [],
      }),
    );
    await render(<SalesReportDetail reportId={ID} />);

    const fill = (cell: HTMLTableCellElement) =>
      cell.querySelector<HTMLElement>('[aria-hidden="true"] [style]');
    const krwComparison = reportTable('KRW', '직전 기간 대비')!;
    const usdComparison = reportTable('USD', '직전 기간 대비')!;
    expect(krwComparison.tHead?.textContent).toContain('이번 기간 (2026-11-16 ~ 2026-11-22)');
    expect(krwComparison.tHead?.textContent).toContain('직전 기간 (2026-11-09 ~ 2026-11-15)');
    expect(krwComparison.caption?.textContent).toContain('기록이 없는 날짜');
    const krwNet = krwComparison.tBodies[0]!.rows[2]!.cells;
    expect(krwNet[1]!.textContent).toBe('9,000원');
    expect(krwNet[2]!.textContent).toBe('4,500원');
    expect(fill(krwNet[1]!)?.style.width).toBe('50%');
    expect(fill(krwNet[2]!)?.style.width).toBe('25%');
    expect(fill(krwNet[1]!)?.classList.contains('left-1/2')).toBe(true);
    const usdNet = usdComparison.tBodies[0]!.rows[2]!.cells;
    expect(usdNet[1]!.textContent).toBe('-$90,071,992,547,409.91');
    expect(usdNet[2]!.textContent).toBe('$0.00');
    expect(usdNet[4]!.textContent).toBe('—');
    expect(fill(usdNet[1]!)?.style.width).toBe('50%');
    expect(fill(usdNet[1]!)?.classList.contains('right-1/2')).toBe(true);
    expect(fill(usdNet[2]!)).toBeNull();

    const categories = reportTable('KRW', '카테고리별 매출')!;
    expect(categories.caption?.textContent).toContain('상품 집계가 일부인 날짜');
    const [positive, negative, zero] = [...categories.tBodies[0]!.rows];
    expect(positive!.cells[0]!.getAttribute('scope')).toBe('row');
    expect(negative!.cells[0]!.textContent).toBe('환불을 반영한 긴 카테고리 이름');
    expect(negative!.cells[2]!.textContent).toBe('-6,000원');
    expect(fill(positive!.cells[2]!)?.style.width).toBe('50%');
    expect(fill(negative!.cells[2]!)?.style.width).toBe('25%');
    expect(fill(negative!.cells[2]!)?.classList.contains('right-1/2')).toBe(true);
    expect(zero!.cells[2]!.textContent).toBe('0원');
    expect(fill(zero!.cells[2]!)).toBeNull();
    expect(reportTable('USD', '카테고리별 매출')?.textContent).toContain(
      '저장된 카테고리 금액이 없습니다.',
    );
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([API + '/' + ID]);
  });

  it.each([
    { amount: Number.MAX_SAFE_INTEGER, displayed: '$90,071,992,547,409.91' },
    { amount: -Number.MAX_SAFE_INTEGER, displayed: '-$90,071,992,547,409.91' },
  ])('큰 USD 저장 금액의 마지막 센트와 부호를 보존한다', async ({ amount, displayed }) => {
    const content = result();
    const usd = content.currencies.find((section) => section.currency === 'USD')!;
    usd.totals = {
      ...usd.totals,
      grossAmount: Math.max(amount, 0),
      refundedAmount: -Math.min(amount, 0),
      netAmount: amount,
    };
    fetchMock.mockResolvedValue(ok({ ...META, jobId: null, result: content, notices: [] }));

    await render(<SalesReportDetail reportId={ID} />);

    expect(node.querySelector('[aria-label="USD 매출"]')?.textContent).toContain(displayed);
  });

  it.each(['unknown version', 'unsafe amount', 'different period'])(
    '과거 스냅숏 %s는 금액을 그리지 않고 메타데이터를 남긴다',
    async (caseName) => {
      const content = result();
      if (caseName === 'unsafe amount')
        content.currencies[0]!.totals = { ...totals, netAmount: Number.MAX_SAFE_INTEGER + 1 };
      if (caseName === 'different period') content.endDate = '2026-11-23';
      fetchMock.mockResolvedValue(
        ok({
          ...META,
          jobId: null,
          definitionVersion: caseName === 'unknown version' ? 'v3' : 'v1',
          result: content,
          notices: ['저장 스냅숏 안내'],
        }),
      );
      await render(<SalesReportDetail reportId={ID} />);
      expect(node.textContent).toContain('저장된 리포트 내용을 표시할 수 없습니다.');
      expect(node.textContent).toContain('2026-11-16 ~ 2026-11-22');
      expect(node.textContent).toContain('저장 스냅숏 안내');
      expect(node.textContent).not.toContain('12,000원');
      expect(node.querySelector('[aria-label="KRW 매출"] table')).toBeNull();
    },
  );

  it('작업 조회 실패도 저장된 리포트 내용과 독립적으로 표시한다', async () => {
    fetchMock.mockImplementation(async (input) =>
      input === API + '/' + ID ? ok({ ...META, result: result(), notices: [] }) : fail(404),
    );
    await render(<SalesReportDetail reportId={ID} />);
    expect(node.textContent).toContain('작업 상태를 확인할 수 없습니다.');
    expect(node.textContent).toContain('12,000원');
  });

  it.each([
    [403, '이 기능을 사용할 권한이 없습니다.'],
    [404, '리포트를 찾을 수 없습니다.'],
    [503, '불러오지 못했습니다.'],
  ] as const)('상세 GET %s는 빈 데이터와 구분한다', async (status, notice) => {
    fetchMock.mockResolvedValue(fail(status));
    await render(<SalesReportDetail reportId={ID} />);
    expect(node.textContent).toContain(notice);
    expect(node.textContent).not.toContain('저장됨');
    expect(node.textContent).not.toContain('매출 리포트 CSV 받기');
    expect(node.textContent).not.toContain('일별 순매출');
  });
});
