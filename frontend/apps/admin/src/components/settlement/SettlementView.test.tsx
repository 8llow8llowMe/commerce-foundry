// @vitest-environment jsdom

import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  MAX_MISMATCH_PAGE,
  parseSettlementQuery,
  settlementPeriodError,
} from '@/lib/settlement/query';
import { SettlementView } from './SettlementView';

const replace = vi.hoisted(() => vi.fn());
vi.mock('next/link', () => ({
  default: ({ prefetch, ...props }: ComponentProps<'a'> & { prefetch?: boolean }) => (
    <a {...props} data-prefetch={prefetch?.toString()} />
  ),
}));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace }) }));

const now = new Date('2026-12-01T15:00:00Z');
const API = '/api/v1/admin/settlements';
const range = { from: '2026-11-29', to: '2026-12-01' };
const money = (amount: number, currency = 'KRW') => ({ amount, currency });
const status = (code: string, name: string) => ({ code, name, description: '' });
const day = {
  soldDate: '2026-12-01',
  status: status('FAILED', '실행 실패'),
  pgAmountTotal: money(-12_345),
  feeTotal: money(-120),
  payOutTotal: money(-12_225),
  itemCount: 2,
  mismatchCount: 1,
  collectedAt: '2026-12-01T01:00:00Z',
  reconciledAt: null,
};
const discrepancy = {
  mismatchId: '4611686018427387904',
  soldDate: '2026-11-29',
  paymentKey: 'fixture1***',
  paymentId: null,
  type: status('CANCEL_TOTAL', '취소 금액 불일치'),
  status: status('RESOLVED', '해결'),
  expected: money(125, 'USD'),
  actual: money(-Number.MAX_SAFE_INTEGER, 'USD'),
  detectedAt: '2026-12-01T02:00:00Z',
  resolvedAt: '2026-12-01T03:00:00Z',
  resolution: status('MANUAL', '직접 확인 후 해소'),
  resolutionNote: '합성 자료 확인',
};

function ok(dataBody: unknown) {
  return Response.json({ dataHeader: { success: true }, dataBody });
}
function fail(status: number) {
  return Response.json({ dataHeader: { success: false }, dataBody: null }, { status });
}
function mismatchPage(contents: unknown[], page = 0, totalElements = 21) {
  return ok({ contents, page, size: 20, totalElements, totalPages: Math.ceil(totalElements / 20) });
}

describe('정산 조회 기간 및 페이지', () => {
  it('한국 시간 자정부터 어제까지 최근 닫힌 7일을 기본으로 삼는다', () => {
    const result = parseSettlementQuery({}, now);
    expect(result.latestDate).toBe('2026-12-01');
    expect(result.query).toMatchObject({ from: '2026-11-25', to: '2026-12-01' });
  });

  it.each([
    { from: '2026-09-01', to: '2026-12-01' },
    { from: '2024-02-29', to: '2024-02-29' },
  ])('양 끝을 포함한 유효 기간을 받는다 (%o)', (range) => {
    const { query, latestDate } = parseSettlementQuery(range, now);
    expect(settlementPeriodError(query, latestDate)).toBeNull();
  });

  it('정수 오프셋을 넘기는 페이지와 허용되지 않는 필터를 보내지 않는다', () => {
    expect(parseSettlementQuery({ page: String(MAX_MISMATCH_PAGE) }, now).query.page).toBe(
      MAX_MISMATCH_PAGE,
    );
    expect(
      parseSettlementQuery(
        { page: String(MAX_MISMATCH_PAGE + 1), status: 'UNKNOWN', type: 'toString' },
        now,
      ).query,
    ).toMatchObject({
      page: 0,
      status: '',
      type: '',
    });
  });
});

describe('정산 조회 화면', () => {
  const fetchMock = vi.fn<typeof fetch>();
  let node: HTMLDivElement;
  let root: Root;
  beforeEach(() => {
    fetchMock.mockReset();
    replace.mockReset();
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

  function show(params: Record<string, string | undefined> = range) {
    const props = parseSettlementQuery(params, now);
    return act(async () => root.render(<SettlementView {...props} canManage={null} />));
  }

  it('매출일별 수집 자료와 해소 상태를 표시하고 두 경로로 조회만 한다', async () => {
    fetchMock.mockImplementation(async (path) =>
      String(path).includes('/mismatches') ? mismatchPage([discrepancy]) : ok([day]),
    );
    await show({ ...range, type: 'CANCEL_TOTAL', status: 'RESOLVED' });
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([
      API + '?from=2026-11-29&to=2026-12-01',
      API +
        '/mismatches?from=2026-11-29&to=2026-12-01&status=RESOLVED&type=CANCEL_TOTAL&page=0&size=20',
    ]);
    expect(fetchMock.mock.calls.every(([, init]) => (init?.method ?? 'GET') === 'GET')).toBe(true);
    expect(fetchMock.mock.calls.every(([, init]) => init?.cache === 'no-store')).toBe(true);
    const summary = node.querySelector('section[aria-labelledby="settlement-days"]')!;
    expect(summary.getAttribute('aria-describedby')).toBe('settlement-days-source');
    expect(
      summary.querySelector('[role="region"][aria-label="일별 정산 표"]')?.getAttribute('tabindex'),
    ).toBe('0');
    const source = summary.querySelector('#settlement-days-source')?.textContent;
    expect(source).toContain('매출일별 마지막 수집 성공분의 합계');
    expect(source).toContain('매출일(거래 집계 기준일)');
    expect(source).toContain('마지막 PG 수집 성공 시각(자료를 가져온 시각)');
    expect(source).toMatch(
      /PG 지급 예정일은\s+마지막 수집 성공분의 토스페이먼츠 정산 자료에서 가져오며/,
    );
    expect(source).toMatch(/매출일 조회 기간 밖의 날짜도\s+표시합니다/);
    expect(source).toContain('실제 입금 여부·시각·금액은 수취 계좌 거래 내역에서 확인합니다.');
    expect(source).toMatch(/나머지\s+수집·대사 항목은 기록이 없으면 —로 표시합니다./);
    const payout = summary.querySelector('tbody tr td:nth-child(6)');
    expect([...payout!.children].map((child) => child.textContent)).toEqual([
      '-12,225원',
      '마지막 수집 성공분',
    ]);
    expect(
      [...summary.querySelectorAll('th[scope="col"]')].map((header) => header.textContent),
    ).toEqual(
      expect.arrayContaining([
        '매출일 (KST)',
        '수집·대사 실행 상태',
        'PG 지급 금액',
        'PG 지급 예정일',
        '마지막 PG 수집 성공 (KST)',
      ]),
    );
    const followUp = summary.querySelector('a');
    expect(followUp?.textContent).toBe('미해결 대사 불일치 보기');
    expect(followUp?.getAttribute('href')).toBe(
      '/settlements?from=2026-11-29&to=2026-12-01&status=OPEN&page=0#settlement-mismatches',
    );
    expect(followUp?.getAttribute('data-prefetch')).toBe('false');
    expect(node.querySelector('select[name="status"]')?.closest('label')?.textContent).toContain(
      '불일치 처리 상태',
    );
    expect(
      node.querySelector('section[aria-labelledby="settlement-mismatches"] thead')?.textContent,
    ).toContain('불일치 처리 상태');
    for (const value of [
      '실행 실패',
      '미수집',
      '-12,345원',
      '-12,225원',
      '$1.25',
      '-$90,071,992,547,409.91',
      'fixture1***',
      '직접 확인 후 해소',
      '합성 자료 확인',
    ]) {
      expect(node.textContent).toContain(value);
    }
    expect(node.querySelector('td[colspan="9"]')?.textContent).toBe('미수집');
    expect(summary.querySelector('tbody tr td:nth-child(7)')?.textContent).toBe(
      '지급 예정일 표시 불가',
    );
    expect(node.querySelector('time[datetime="2026-12-01T02:00:00Z"]')).not.toBeNull();
    expect(node.querySelector('time[datetime="2026-12-01T03:00:00Z"]')).not.toBeNull();
    expect(node.querySelector('a[href$="&page=1"]')?.textContent).toBe('다음');
    expect(node.querySelector('input[name="page"]')).toBeNull();
  });

  it('첫 수집 실패, 수집·대사의 0, 미수집 날짜를 구분한다', async () => {
    const initialized = {
      ...day,
      pgAmountTotal: money(0),
      feeTotal: money(0),
      payOutTotal: money(0),
      itemCount: 0,
      mismatchCount: 0,
      collectedAt: null,
      payoutSchedule: null,
    };
    const collected = {
      ...initialized,
      soldDate: '2026-11-30',
      status: status('RECONCILED', '대사 완료'),
      collectedAt: day.collectedAt,
      reconciledAt: day.collectedAt,
      payoutSchedule: {
        dates: [],
        undatedItemCount: 0,
        source: 'TOSS_SETTLEMENT',
        observedAt: day.collectedAt,
      },
    };
    fetchMock.mockImplementation(async (path) =>
      String(path).includes('/mismatches') ? mismatchPage([]) : ok([initialized, collected]),
    );
    await show();
    const [failed, reconciled, missing] = [...node.querySelectorAll('tbody tr')];
    expect(failed?.textContent).toContain('실행 실패');
    expect([...failed!.querySelectorAll('td')].slice(1, 7).map((cell) => cell.textContent)).toEqual(
      ['—', '—', '—', '수집 성공 기록 없음', '예정일 미수집', '—'],
    );
    expect(
      [...reconciled!.querySelectorAll('td')].slice(1, 7).map((cell) => cell.textContent),
    ).toEqual(['0', '0원', '0원', '0원마지막 수집 성공분', '수집 거래 0건', '0']);
    expect(reconciled?.querySelector('td')?.textContent).toBe('대사 완료');
    expect(missing?.querySelector('td')?.textContent).toBe('미수집');
  });

  it('거래 수가 맞지 않아 비어 있는 근거와 잘못된 예정일 근거를 구분한다', async () => {
    const malformed = {
      ...day,
      soldDate: '2026-11-30',
      payoutSchedule: {
        dates: ['2026-12-04'],
        undatedItemCount: 0,
        source: 'TOSS_SETTLEMENT',
        observedAt: '2026-12-01T01:01:00Z',
      },
    };
    fetchMock.mockResolvedValueOnce(ok([{ ...day, payoutSchedule: null }, malformed]));
    fetchMock.mockResolvedValueOnce(mismatchPage([discrepancy]));
    await show();

    const summary = node.querySelector('section[aria-labelledby="settlement-days"]')!;
    expect(
      [...summary.querySelectorAll('tbody tr td:nth-child(7)')].map((cell) => cell.textContent),
    ).toEqual(['지급 예정일 표시 불가수집 거래 수 불일치', '지급 예정일 표시 불가']);
    expect(
      [...summary.querySelectorAll('tbody time')].map((time) => time.getAttribute('datetime')),
    ).toEqual([day.collectedAt, day.collectedAt]);
    expect(summary.querySelectorAll('td:nth-child(6) span:first-child')).toHaveLength(2);
    expect(summary.querySelector('td:nth-child(6) span:first-child')?.textContent).toBe(
      '-12,225원',
    );
    expect(node.textContent).toContain('$1.25');
    expect(summary.querySelector('[role="alert"]')).toBeNull();
  });

  it.each([
    { from: '2026-08-31', to: '2026-12-01' },
    { from: '2026-12-01', to: '2026-12-02' },
    { from: '2026-02-29', to: '2026-12-01' },
    { from: '2026-12-01' },
    { from: '2026-12-01', to: '2026-11-29' },
  ])('유효하지 않은 기간으로 조회하지 않는다 (%o)', async (period) => {
    await show(period);
    expect(node.querySelector('[role=alert]')).not.toBeNull();
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('빈 페이지를 전체 건수와 구분하고 처음 페이지와 이전 페이지를 연결한다', async () => {
    fetchMock.mockResolvedValueOnce(ok([])).mockResolvedValueOnce(mismatchPage([], 2));
    await show({ ...range, page: '2' });
    expect(node.textContent).toContain('수집된 정산 기록이 없습니다');
    expect(node.textContent).toContain('이 페이지에 표시할 불일치가 없습니다');
    expect(node.textContent).toContain('전체 21건');
    const links = [...node.querySelectorAll('a')].map((a) => [
      a.textContent,
      a.getAttribute('href'),
    ]);
    expect(links).toContainEqual(['이전', '/settlements?from=2026-11-29&to=2026-12-01&page=1']);
    expect(node.querySelector('a[href$="&page=0"]')?.textContent).toBe('첫 페이지로');
  });

  it('장애가 난 조회만 재요청하며 다른 패널의 정상 응답을 유지한다', async () => {
    fetchMock
      .mockResolvedValueOnce(fail(503))
      .mockResolvedValueOnce(mismatchPage([], 0, 0))
      .mockResolvedValueOnce(ok([day]));
    await show();
    const summary = node.querySelector('section[aria-labelledby="settlement-days"]');
    expect(summary?.querySelector('[role="alert"]')?.textContent).toContain(
      'PG 지급 관측 정보를 조회하지 못했습니다.',
    );
    expect(summary?.querySelector('table')).toBeNull();
    expect(summary?.querySelector('a')?.textContent).toBe('미해결 대사 불일치 보기');
    expect(node.textContent).toContain('조회 조건에 맞는 불일치가 없습니다.');
    await act(async () => node.querySelector<HTMLButtonElement>('button[type="button"]')?.click());
    expect(node.textContent).toContain('실행 실패');
    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual([
      API + '?from=2026-11-29&to=2026-12-01',
      API + '/mismatches?from=2026-11-29&to=2026-12-01&page=0&size=20',
      API + '?from=2026-11-29&to=2026-12-01',
    ]);
  });

  it.each([401, 403])('확정 접근 거절 %s 후 앞서 도착한 금융 데이터를 숨긴다', async (status) => {
    let deny!: () => void;
    fetchMock.mockResolvedValueOnce(ok([day])).mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          deny = () => resolve(fail(status));
        }),
    );
    await show();
    expect(node.textContent).toContain('-12,345원');
    expect(node.querySelector('section[aria-labelledby="settlement-days"] a')).toBeNull();

    await act(async () => deny());

    expect(node.querySelector('table')).toBeNull();
    expect(node.textContent).not.toContain('-12,345원');
    expect(node.querySelector('section[aria-labelledby="settlement-days"]')).toBeNull();
    if (status === 401) expect(replace).toHaveBeenCalledOnce();
    if (status === 403) expect(node.textContent).toContain('권한이 없습니다');
  });

  it('필터를 바꾸면 늦게 도착하는 이전 페이지를 무시한다', async () => {
    let deliver!: () => void;
    fetchMock
      .mockResolvedValueOnce(ok([day]))
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            deliver = () => resolve(mismatchPage([discrepancy]));
          }),
      )
      .mockResolvedValueOnce(mismatchPage([], 0, 0));
    await show();
    const oldSignal = fetchMock.mock.calls[1]?.[1]?.signal;
    await show({ ...range, status: 'OPEN' });
    await act(async () => deliver());

    expect(oldSignal?.aborted).toBe(true);
    expect(node.textContent).not.toContain('fixture1***');
    expect(node.textContent).toContain('조회 조건에 맞는 불일치가 없습니다.');
  });

  it.each([
    { ...discrepancy, actual: money(Number.MAX_SAFE_INTEGER + 1, 'USD') },
    { ...discrepancy, actual: money(1, 'EUR') },
    { ...discrepancy, paymentKey: 'fixture-invalid-unmasked' },
  ])('정확한 금액 또는 마스킹이 보장되지 않은 데이터는 목록 오류로 표시한다', async (invalid) => {
    fetchMock.mockResolvedValueOnce(ok([day])).mockResolvedValueOnce(mismatchPage([invalid]));
    await show();
    expect(node.textContent).toContain('불러오지 못했습니다');
    expect(node.textContent).toContain('-12,345원');
    expect(node.querySelector('section[aria-labelledby="settlement-days"] a')).toBeNull();
    expect(node.textContent).not.toContain('fixture-invalid-unmasked');
    expect(node.textContent).not.toContain('fixture1***');
  });
});
