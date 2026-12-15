// @vitest-environment jsdom

import { act, type ComponentProps, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import JobPage from '@/app/(console)/jobs/[jobId]/page';
import ContributionMarginReportPage from '@/app/(console)/reports/contribution-margins/[reportId]/page';
import { JobDetailView } from '@/components/job/JobDetailView';
import { jobApiPath } from '@/lib/job/detail';
import { trackedJobs } from '@/lib/job/tracked-jobs';
import {
  MARGIN_OTHER_PRODUCT_ID,
  MARGIN_PRODUCT_ID,
  MARGIN_REPORT_ID,
  marginReport,
} from '@/lib/contribution-margin/test-fixtures';
import { ContributionMarginJobResult } from './ContributionMarginJobResult';
import { ContributionMarginReportDetail } from './ContributionMarginReportDetail';

const readCookie = vi.hoisted(() => vi.fn());
vi.mock('next/headers', () => ({ cookies: async () => ({ get: readCookie }) }));
vi.mock('next/link', () => ({
  default: (props: ComponentProps<'a'>) => <a {...props} />,
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn() }) }));

const ID = MARGIN_REPORT_ID;
const API = '/api/v1/admin/reports/contribution-margins/' + ID;
const job = {
  jobId: ID,
  type: 'CONTRIBUTION_MARGIN_REPORT',
  typeName: '공헌이익 리포트 생성',
  status: { code: 'SUCCEEDED', name: '성공', description: '' },
  progressPercent: 100,
  progressMessage: null,
  notice: null,
  cancellable: false,
  requestedAt: '2026-12-01T01:00:00Z',
  finishedAt: '2026-12-01T01:30:00Z',
};

function reply(dataBody: unknown, status = 200, code: string | null = null) {
  return Response.json(
    { dataHeader: { success: status < 400, resultCode: code }, dataBody },
    { status },
  );
}

describe('어드민 공헌이익 리포트 상세', () => {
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
    trackedJobs.untrack(ID);
    node.remove();
    vi.unstubAllGlobals();
  });
  const render = (content: ReactNode) => act(async () => root.render(content));
  const section = (name: string) =>
    [...node.querySelectorAll('section')].find(
      (item) => item.querySelector('h2')?.textContent === name,
    );
  const table = (caption: string) =>
    [...node.querySelectorAll('table')].find((item) =>
      item.querySelector('caption')?.textContent?.startsWith(caption),
    );
  const buttons = () => [...node.querySelectorAll('button')];

  it('회계 순이익이 아니라는 안내와 서버 안내, 기간 · 통화 · 계산 기준 버전 · 작업 링크를 보인다', async () => {
    fetchMock.mockResolvedValueOnce(reply(marginReport()));
    await render(<ContributionMarginReportDetail reportId={ID} />);

    const notice = section('회계상 순이익이 아닙니다');
    expect(notice?.textContent).toContain('광고비 · 고정비 · 실제 택배비 등은 빼지 않았으므로');
    expect(notice?.textContent).toContain('공헌이익은 회계 순이익과 다른 지표입니다.');
    expect(node.textContent).toContain('결제 승인 기간 (한국 시간)');
    expect(node.textContent).toContain('부터');
    expect(node.textContent).toContain('전까지');
    // 2026-11-01T00:00Z 는 한국 시간 2026-11-01 09:00 이다
    expect(node.querySelector('time[datetime="2026-11-01T00:00:00Z"]')?.textContent).toMatch(
      /9:00/,
    );
    expect(node.textContent).toContain('대상 통화전체 통화');
    expect(node.textContent).toContain('계산 기준 버전1');
    // 마이크로초까지 있는 생성 시각도 한국 시간으로 읽는다
    expect(node.querySelector('time[datetime="2026-12-01T01:30:00.123456Z"]')?.textContent).toMatch(
      /10:30/,
    );
    expect(node.querySelector('a[href="/jobs/' + ID + '"]')?.textContent).toBe('작업 상세');
    expect(node.textContent).not.toMatch(/UTC|Instant|COMPLETE|INCOMPLETE|GOODS_COST_MISSING/);
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([API]);
  });

  it('통화마다 합계를 나눠 서버 금액만 보이고 산식 밖 수입은 따로 표시한다', async () => {
    fetchMock.mockResolvedValueOnce(reply(marginReport()));
    await render(<ContributionMarginReportDetail reportId={ID} />);

    const krw = section('원화(KRW) 공헌이익');
    const usd = section('달러(USD) 공헌이익');
    expect(node.textContent).toContain('통화끼리 더하거나 환산하지 않습니다.');
    const totals = table('원화(KRW) 합계');
    expect(totals?.textContent).toContain('120,000원');
    expect(totals?.textContent).toContain('40,000원');
    expect(totals?.textContent).toContain('3,000원');
    expect(totals?.textContent).toContain('3,800원');
    expect(totals?.textContent).toContain('73,200원');
    expect(totals?.textContent).toContain('잠정');
    expect(totals?.textContent).not.toContain('환급이 수수료보다 커서');
    expect(totals?.textContent).not.toContain('7,000원');
    const excluded = [...(krw?.querySelectorAll('table') ?? [])].find((item) =>
      item.querySelector('caption')?.textContent?.startsWith('공헌이익에 포함하지 않는 수입'),
    );
    expect(excluded?.textContent).toContain('7,000원');
    expect(excluded?.textContent).toContain('2,500원');
    expect(excluded?.textContent).toContain('더하지 않았습니다');
    expect(usd?.textContent).toContain('$89.50');
    const usdTotals = table('달러(USD) 합계');
    expect(usdTotals?.textContent).toContain('-$0.45');
    expect(usdTotals?.textContent).toContain('-$0.10');
    expect(usdTotals?.textContent).toContain('환급이 수수료보다 커서 이익에 더해졌습니다.');
    expect(usd?.textContent).not.toMatch(/\d원/);
  });

  it('미완성은 금액 대신 계산할 수 없음과 서버 사유를 보인다', async () => {
    fetchMock.mockResolvedValueOnce(reply(marginReport()));
    await render(<ContributionMarginReportDetail reportId={ID} />);

    const totals = table('달러(USD) 합계');
    expect(totals?.textContent).toContain('계산할 수 없음');
    expect(totals?.textContent).toContain('미완성');
    const usd = section('달러(USD) 공헌이익');
    const reasons = usd?.querySelector('ul[aria-label="계산 상태 사유"]');
    expect(reasons?.textContent).toContain('상품 원가 누락');
    expect(reasons?.textContent).toContain('해당 비용의 확정 근거를 확인할 수 없습니다.');
    expect(reasons?.textContent).toContain('수수료 미배분');
    expect(usd?.textContent).toContain('확인되지 않은 비용이 있어 공헌이익을 표시하지 않습니다.');
  });

  it('순위 표는 상품 상세로 링크하고 잠정 상태와 빈 순위를 구분한다', async () => {
    fetchMock.mockResolvedValueOnce(reply(marginReport()));
    await render(<ContributionMarginReportDetail reportId={ID} />);

    const sales = table('원화(KRW) 상품 순매출 순위');
    expect(sales?.querySelectorAll('tbody tr')).toHaveLength(2);
    const productLink = sales?.querySelector(`a[href="/products/${MARGIN_PRODUCT_ID}"]`);
    expect(productLink?.textContent).toBe(`상품 ${MARGIN_PRODUCT_ID}`);
    expect(productLink?.getAttribute('aria-label')).toBe(`상품 ${MARGIN_PRODUCT_ID} 상세 보기`);
    expect(
      sales?.querySelector(`a[href="/products/${MARGIN_OTHER_PRODUCT_ID}"]`)?.closest('th'),
    ).not.toBeNull();
    expect(sales?.textContent).toContain('잠정');
    expect(sales?.textContent).toContain('47,440원');
    expect(sales?.textContent).toContain('19,240원');
    // 상태 설명 · 사유 설명은 툴팁이 아니라 본문에 있다
    const secondRow = sales?.querySelectorAll('tbody tr')[1];
    expect(secondRow?.textContent).toContain('잠정 수수료');
    expect(secondRow?.textContent).toContain('조회 시점의 수수료이며 아직 확정되지 않았습니다.');
    expect(secondRow?.textContent).toContain('잠정 수수료를 포함한 금액입니다.');
    expect(sales?.querySelector('[title]')).toBeNull();
    expect([...(sales?.querySelectorAll('thead th') ?? [])].map((th) => th.textContent)).toEqual([
      '순번',
      '상품',
      '상품 순매출',
      '상품 원가',
      '포장비',
      '결제 수수료',
      '공헌이익',
      '상태',
    ]);
    expect(sales?.querySelector('thead th')?.getAttribute('scope')).toBe('col');
    expect(sales?.parentElement?.className).toContain('overflow-x-auto');

    const margins = table('원화(KRW) 공헌이익 순위');
    expect(margins?.querySelectorAll('tbody tr')).toHaveLength(1);
    expect(margins?.textContent).toContain('확정');
    expect(margins?.textContent).toContain('필요한 비용이 모두 확인됐습니다.');
    expect(table('달러(USD) 공헌이익 순위')?.textContent).toContain(
      '확정된 공헌이익 상품이 없습니다.',
    );
    const usdSales = table('달러(USD) 상품 순매출 순위');
    expect(usdSales?.textContent).toContain('계산할 수 없음');
    expect(usdSales?.textContent).toContain('-$0.35');
    expect(usdSales?.textContent).toContain('환급이 수수료보다 커서 이익에 더해졌습니다.');
  });

  it('통화를 정한 리포트는 그 통화 이름을 보이고 집계가 없으면 빈 안내를 보인다', async () => {
    fetchMock.mockResolvedValueOnce(reply({ ...marginReport(), currency: 'KRW', currencies: [] }));
    await render(<ContributionMarginReportDetail reportId={ID} />);
    expect(node.textContent).toContain('대상 통화원화(KRW)');
    expect(node.textContent).toContain('이 기간에 집계된 결제가 없습니다.');
    expect(node.querySelector('table')).toBeNull();
  });

  it.each([
    [403, 'SECURITY_005', '이 기능을 사용할 권한이 없습니다.'],
    [404, 'CONTRIBUTION_MARGIN_004', '리포트를 찾을 수 없습니다.'],
    [503, 'CONTRIBUTION_MARGIN_503', '불러오지 못했습니다.'],
  ] as const)('상세 GET %s 는 리포트 내용 없이 상태만 안내한다', async (status, code, text) => {
    fetchMock.mockResolvedValueOnce(reply(null, status, code));
    await render(<ContributionMarginReportDetail reportId={ID} />);
    expect(node.textContent).toContain(text);
    expect(node.textContent).not.toContain('회계상 순이익이 아닙니다');
    expect(node.querySelector('table')).toBeNull();
    expect(buttons().some((button) => button.textContent === '다시 불러오기')).toBe(status === 503);
  });

  it('실패 뒤 다시 불러오기와 새로 고침은 같은 상세를 다시 읽는다', async () => {
    fetchMock.mockResolvedValueOnce(reply(null, 503)).mockResolvedValue(reply(marginReport()));
    await render(<ContributionMarginReportDetail reportId={ID} />);
    await act(async () =>
      buttons()
        .find((b) => b.textContent === '다시 불러오기')
        ?.click(),
    );
    expect(node.textContent).toContain('73,200원');
    await act(async () =>
      buttons()
        .find((b) => b.textContent === '새로 고침')
        ?.click(),
    );
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([API, API, API]);
  });

  it.each([
    ['다른 리포트 ID', { ...marginReport(), reportId: '7' }],
    [
      '알 수 없는 상태',
      {
        ...marginReport(),
        currencies: [
          {
            ...marginReport().currencies[0],
            totals: {
              ...marginReport().currencies[0]!.totals,
              status: { code: 'NEW', name: '새 상태', description: '' },
            },
          },
        ],
      },
    ],
  ])('읽을 수 없는 응답(%s)은 조회 실패로 보인다', async (_, body) => {
    fetchMock.mockResolvedValueOnce(reply(body));
    await render(<ContributionMarginReportDetail reportId={ID} />);
    expect(node.textContent).toContain('불러오지 못했습니다.');
    expect(node.querySelector('table')).toBeNull();
  });

  it('잘못된 리포트 주소는 서버에 묻지 않고 찾을 수 없음을 보인다', async () => {
    await render(
      await ContributionMarginReportPage({
        params: Promise.resolve({ reportId: '0' }),
      } as PageProps<'/reports/contribution-margins/[reportId]'>),
    );
    expect(node.textContent).toContain('리포트를 찾을 수 없습니다.');
    expect(fetchMock).not.toHaveBeenCalled();
  });
});

describe('공헌이익 리포트 작업 연결', () => {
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
    trackedJobs.untrack(ID);
    node.remove();
    vi.unstubAllGlobals();
    readCookie.mockReset();
  });
  const render = (content: ReactNode) => act(async () => root.render(content));
  const roleToken = (role: string) =>
    `header.${btoa(JSON.stringify({ sub: '4611686018427387960', role }))}.signature`;
  const renderJobPage = async () =>
    render(await JobPage({ params: Promise.resolve({ jobId: ID }) } as PageProps<'/jobs/[jobId]'>));
  const reportLink = () => node.querySelector('a[href^="/reports/contribution-margins/"]');

  it('성공한 공헌이익 작업 상세에서 작업 ID 로 리포트에 간다(추가 조회 없음)', async () => {
    fetchMock.mockResolvedValueOnce(reply(job));
    await render(<JobDetailView jobId={ID} canViewContributionMargin />);
    expect(reportLink()?.getAttribute('href')).toBe('/reports/contribution-margins/' + ID);
    expect(reportLink()?.textContent).toBe('공헌이익 리포트 보기');
    expect(node.querySelector('a[href^="/reports/sales"]')).toBeNull();
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([jobApiPath(ID)]);
  });

  it.each([
    { ...job, type: 'SALES_REPORT' },
    { ...job, status: { ...job.status, code: 'FAILED' } },
    { ...job, status: { ...job.status, code: 'RUNNING' } },
    { ...job, status: { ...job.status, code: 'CANCELLED' } },
    { ...job, jobId: '7' },
  ])('성공한 공헌이익 작업에서만 링크를 보인다 (%#)', async (candidate) => {
    await render(<ContributionMarginJobResult jobId={ID} job={candidate} canView />);
    expect(reportLink()).toBeNull();
  });

  it('잘못된 작업 ID 에는 링크를 만들지 않는다', async () => {
    await render(<ContributionMarginJobResult jobId="0" job={{ ...job, jobId: '0' }} canView />);
    expect(reportLink()).toBeNull();
  });

  it.each([
    ['OWNER', true],
    ['ADMIN', true],
    ['MANAGER', false],
    ['STAFF', false],
  ] as const)(
    '작업 상세 화면은 리포트 화면에 들어갈 수 있는 역할에만 링크를 보인다 (%s)',
    async (role, shown) => {
      readCookie.mockReturnValue({ value: roleToken(role) });
      fetchMock.mockResolvedValueOnce(reply(job));
      await renderJobPage();
      expect(node.textContent).toContain('공헌이익 리포트 생성');
      expect(reportLink() !== null).toBe(shown);
    },
  );

  it('역할을 읽지 못하면 링크를 숨기지 않고 서버 안내에 맡긴다', async () => {
    readCookie.mockReturnValue(undefined);
    fetchMock.mockResolvedValueOnce(reply(job));
    await renderJobPage();
    expect(reportLink()?.getAttribute('href')).toBe('/reports/contribution-margins/' + ID);
  });

  it('작업 상세 컴포넌트는 권한을 넘겨받지 않으면 링크를 숨긴다', async () => {
    fetchMock.mockResolvedValueOnce(reply(job));
    await render(<JobDetailView jobId={ID} />);
    expect(node.textContent).toContain('공헌이익 리포트 생성');
    expect(reportLink()).toBeNull();
  });
});
