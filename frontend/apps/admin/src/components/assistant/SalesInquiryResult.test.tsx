// @vitest-environment jsdom
import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { formatDateTime } from '@/lib/display/text';
import { SalesInquiryResult } from './SalesInquiryResult';

vi.mock('next/link', () => ({
  default: ({ href, children }: ComponentProps<'a'>) => <a href={href}>{children}</a>,
}));

const ID = '9250000000000001';
const code = (value: string, name: string, description = '') => ({
  code: value,
  name,
  description,
});
const AVAILABLE = code('AVAILABLE', '전체 기록 확인', '모든 날짜에 기록이 있습니다.');
const PARTIAL = code('PARTIAL', '일부 날짜 기록', '기록이 있는 날짜만 계산했습니다.');
const answer = (extra: Record<string, unknown> = {}) => ({
  kind: code('NET_SALES', '순매출'),
  unsupportedReason: null,
  period: {
    code: 'THIS_WEEK',
    name: '이번 주',
    startDate: '2026-12-28',
    endDate: '2026-12-29',
    zone: 'Asia/Seoul',
    clamped: true,
  },
  requestedCurrency: null,
  evidence: AVAILABLE,
  periodDays: 2,
  recordedDays: 2,
  missingDates: [],
  truncatedDates: [],
  currencies: [
    { currency: 'KRW', netSales: { amount: -12000, currency: 'KRW' }, orderCount: 3, rows: [] },
    { currency: 'USD', netSales: { amount: 8950, currency: 'USD' }, orderCount: 1, rows: [] },
  ],
  text: '서버가 쓴 답입니다.',
  notices: ['둘째로 정한 안내', '첫째 같은 안내'],
  answeredAt: '2026-12-30T01:00:00Z',
  ...extra,
});
const row = (rank: number, name: string, amount: number, currency = 'KRW') => ({
  rank,
  name,
  quantity: 1200,
  amount: { amount, currency },
});

describe('매출 질문 결과 화면', () => {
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

  async function render(value: unknown, extra: Record<string, unknown> = {}) {
    fetchMock.mockResolvedValueOnce(
      Response.json({
        dataHeader: { success: true },
        dataBody: {
          inquiryId: ID,
          status: code('SUCCEEDED', '완료', '답을 만들었습니다.'),
          retryScheduledAt: null,
          failureNotice: null,
          answer: value,
          ...extra,
        },
      }),
    );
    await act(async () => root.render(<SalesInquiryResult inquiryId={ID} />));
  }
  const text = () => node.textContent ?? '';
  const tables = () =>
    [...node.querySelectorAll('table')].map((table) => ({
      caption: table.querySelector('caption')?.textContent,
      rows: [...table.querySelectorAll('tbody tr')].map((tr) =>
        [...tr.children].map((cell) => cell.textContent),
      ),
    }));

  it('순매출은 통화별로 나누고 음수도 그대로 보인다. 문장이 없음을 알린다', async () => {
    await render(answer());
    expect(fetchMock).toHaveBeenCalledExactlyOnceWith(
      '/api/v1/admin/assistant/sales-inquiries/' + ID,
      expect.objectContaining({ cache: 'no-store' }),
    );
    expect(tables()).toEqual([
      {
        caption: '통화별 순매출과 주문 수',
        rows: [
          ['원화(KRW)', '-12,000원', '3'],
          ['달러(USD)', '$89.50', '1'],
        ],
      },
    ]);
    expect(text()).toContain('질문 문장은 서버가 돌려주지 않아');
    expect(text()).toContain('이번 주 · 2026-12-28 ~ 2026-12-29 (Asia/Seoul)');
    // 숫자가 있는 답은 서버 안내가 같은 말을 하므로 두 번 적지 않는다
    expect(text()).not.toContain('종료일을 앞당겼습니다');
    expect(text()).toContain('전체 기록 확인');
    // 서버 문장이 먼저, 안내는 받은 순서대로
    const order = ['서버가 쓴 답입니다.', '둘째로 정한 안내', '첫째 같은 안내', '종류순매출'];
    expect(order.map((part) => text().indexOf(part))).toEqual(
      order.map((part) => text().indexOf(part)).toSorted((a, b) => a - b),
    );
    expect(text()).not.toContain('결과 화면 열기');
  });

  it.each([
    ['TOP_PRODUCTS', '많이 팔린 상품', '상품'],
    ['CATEGORY_SALES', '카테고리별 매출', '카테고리'],
  ])(
    '%s는 통화마다 따로 순위를 보이고 환불을 빼지 않은 금액임을 적는다',
    async (kind, name, label) => {
      await render(
        answer({
          kind: code(kind, name),
          evidence: PARTIAL,
          recordedDays: 1,
          missingDates: ['2026-12-28'],
          currencies: [
            {
              currency: 'KRW',
              netSales: null,
              orderCount: null,
              rows: [row(1, '가상 저고리', 30000), row(2, '가상 치마', 0)],
            },
            {
              currency: 'USD',
              netSales: null,
              orderCount: null,
              rows: [row(1, '가상 저고리', 100, 'USD')],
            },
          ],
        }),
      );
      expect(tables()).toEqual([
        {
          caption: '원화(KRW) · 환불을 빼지 않은 주문 금액',
          rows: [
            ['1', '가상 저고리', '1,200', '30,000원'],
            ['2', '가상 치마', '1,200', '0원'],
          ],
        },
        {
          caption: '달러(USD) · 환불을 빼지 않은 주문 금액',
          rows: [['1', '가상 저고리', '1,200', '$1.00']],
        },
      ]);
      expect(node.querySelectorAll('thead th')[1]?.textContent).toBe(label);
      expect(text()).toContain('매출 기록이 없는 날짜2026-12-28');
      expect(text()).toContain('(2일 중 1일)');
    },
  );

  it.each([
    ['EMPTY', '기록 없음', { missingDates: ['2026-12-28'], currencies: [], recordedDays: 1 }],
    [
      'TRUNCATED',
      '상품 기록 일부 누락',
      {
        truncatedDates: ['2026-12-28'],
        currencies: [{ currency: 'KRW', netSales: null, orderCount: null, rows: [] }],
      },
    ],
  ])('%s는 표와 금액 없이 문장으로 알린다', async (evidence, name, extra) => {
    await render(
      answer({
        kind: code('TOP_PRODUCTS', '많이 팔린 상품'),
        evidence: code(evidence, name),
        ...extra,
      }),
    );
    expect(text()).toContain('서버가 쓴 답입니다.');
    expect(text()).toContain(name);
    expect(text()).toContain('2026-12-28');
    expect(node.querySelector('table')).toBeNull();
    expect(text()).not.toMatch(/\d원|\$/);
  });

  it('답할 수 없는 질문은 오류가 아니라 답으로 보인다', async () => {
    await render(
      answer({
        kind: code('UNSUPPORTED', '답할 수 없는 질문'),
        unsupportedReason: code('CHANNEL', '판매 채널'),
        period: null,
        evidence: code('NOT_APPLICABLE', '해당 없음'),
        periodDays: null,
        recordedDays: null,
        currencies: [],
        notices: [],
      }),
    );
    expect(text()).toContain('서버가 쓴 답입니다.');
    expect(node.querySelector('[role="alert"]')?.textContent).toBe('');
    expect(text()).not.toContain('근거 상태');
  });

  it('끝났는데 답이 null이면 없음이나 0으로 읽히지 않게 알린다', async () => {
    await render(null);
    expect(node.querySelector('[role="status"]')?.textContent).toBe(
      '끝났지만 저장된 결과를 읽을 수 없습니다.',
    );
    expect(text()).not.toMatch(/0원|답을 만들었습니다/);
  });

  it.each([
    [
      '실패는 서버 안내 그대로',
      { status: code('FAILED', '실패', '설명'), failureNotice: '표현을 바꿔 다시 질문해 주세요.' },
      '실패 — 표현을 바꿔 다시 질문해 주세요.',
    ],
    [
      '취소',
      { status: code('CANCELLED', '취소', '질문이 취소되었습니다.') },
      '취소 — 질문이 취소되었습니다.',
    ],
    [
      '실행 시간 만료',
      { status: code('LEASE_EXPIRED', '실행 시간 만료', '새로 질문해 주세요.') },
      '실행 시간 만료 — 새로 질문해 주세요.',
    ],
    [
      '재시도 대기는 예약 시각과 함께',
      {
        status: code('RETRY_WAITING', '재시도 대기', '예약한 시각에 다시 시도합니다.'),
        retryScheduledAt: '2026-12-30T01:05:00Z',
      },
      '다시 시도할 시각(이 기기 기준) ' + formatDateTime('2026-12-30T01:05:00Z'),
    ],
  ])('%s', async (_label, extra, expected) => {
    await render(null, extra);
    expect(text()).toContain(expected);
    expect(node.querySelector('table')).toBeNull();
  });
});
