import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { activeNavHref, type NavGroup } from '@/components/NavLinks';
import {
  NEEDS_LEAD_TIME,
  type ReorderSuggestion,
  type ReorderSuggestionList,
} from '@/lib/stock/reorder';
import { CalculationSummary, StatusFilter } from './ReorderSuggestions';
import { ReorderTable } from './ReorderTable';

const list = (patch: Partial<ReorderSuggestionList>): ReorderSuggestionList => ({
  calculatedAt: '2026-11-29T10:00:00Z',
  stale: false,
  salesWindowDays: 28,
  defaultLeadTimeDays: null,
  safetyDays: 7,
  coverDays: 14,
  suggestions: { contents: [], page: 0, size: 20, totalElements: 0, totalPages: 0 },
  ...patch,
});

const row = (patch: Partial<ReorderSuggestion> = {}): ReorderSuggestion => ({
  skuId: '4611686018427387904',
  productId: '4611686018427387000',
  productName: '생활한복 저고리',
  optionValueKey: '11:21',
  optionName: '색상: 쪽빛 · 크기: L',
  availableQuantity: 30,
  netSoldQuantity: 56,
  effectiveDays: 28,
  daysOfCover: 15,
  leadTimeDays: 14,
  leadTimeSource: {
    code: 'SKU',
    name: '상품별 납기',
    description: '이 상품 옵션에 입력한 납기를 썼습니다.',
  },
  incomingQuantity: 10,
  reorderPointQuantity: 42,
  recommendedQuantity: 30,
  recentSoldQuantity: 36,
  previousSoldQuantity: 20,
  status: {
    code: 'REORDER_NOW',
    name: '지금 주문 필요',
    description: '입고까지 버틸 재고가 부족합니다.',
  },
  uncertainties: [
    {
      code: 'INCOMING_POSSIBLY_STALE',
      name: '입고 예정 확인 필요',
      description: '입고 예정 수량을 고쳐 주세요.',
    },
  ],
  ...patch,
});

const table = (rows: ReorderSuggestion[]) =>
  renderToStaticMarkup(<ReorderTable rows={rows} openSkuId={null} onOpenSetting={() => {}} />);
const explanation = '<strong>입고 예정 수량 확인</strong> (서버 추천 수량 999개)';
const explanationGeneratedAt = '2026-11-29T18:20:00.123456Z';

describe('계산 상태 안내', () => {
  it('계산 전 · 오래됨 · 최신 세 상태가 구분돼 보인다', () => {
    const before = renderToStaticMarkup(
      <CalculationSummary
        list={list({ calculatedAt: null, stale: true, salesWindowDays: null })}
      />,
    );
    expect(before).toContain('아직 계산 전입니다');
    expect(before).not.toContain('마지막 계산');

    const stale = renderToStaticMarkup(<CalculationSummary list={list({ stale: true })} />);
    expect(stale).toContain('최근 계산이 오래됐습니다');
    expect(stale).toContain('마지막 계산');

    const fresh = renderToStaticMarkup(<CalculationSummary list={list({})} />);
    expect(fresh).toContain('마지막 계산');
    expect(fresh).not.toContain('오래됐습니다');
  });

  it('계산 기준을 보이고 기본 납기가 없으면 "없음" 이다', () => {
    const html = renderToStaticMarkup(<CalculationSummary list={list({})} />);
    expect(html).toContain('판매 기간');
    expect(html).toContain('28일');
    expect(html).toContain('안전 일수');
    expect(html).toContain('보충 주기');
    expect(html).toMatch(/기본 납기<\/dt><dd[^>]*>없음/);
  });
});

describe('재주문 추천 표', () => {
  it('서버 이름 · 설명을 보이고 영문 코드 · 옵션 아이디는 보이지 않는다', () => {
    const html = table([row()]);
    expect(html).toContain('지금 주문 필요');
    expect(html).toContain('상품별 납기');
    expect(html).toContain('입고 예정 확인 필요');
    expect(html).toContain('색상: 쪽빛 · 크기: L');
    expect(html).toContain('30개');
    for (const raw of ['REORDER_NOW', 'INCOMING_POSSIBLY_STALE', '>SKU<', '11:21']) {
      expect(html).not.toContain(raw);
    }
  });

  it('추천 수량이 없으면(납기 없음) 납기 입력으로 이어 준다', () => {
    const html = table([
      row({
        leadTimeDays: null,
        reorderPointQuantity: null,
        recommendedQuantity: null,
        incomingQuantity: null,
        daysOfCover: null,
      }),
    ]);
    expect(html).toContain(NEEDS_LEAD_TIME);
    expect(html).toContain('모름');
    expect(html).toContain('판매 없음');
  });

  it('금액 · 원가 · 공급처 칸이 없다', () => {
    const html = table([row()]);
    for (const word of ['원가', '금액', '공급처', '₩']) expect(html).not.toContain(word);
  });

  it('확인할 점에 설명을 일반 텍스트와 한국 시각으로 표시하고 서버 수량을 유지한다', () => {
    const html = table([row({ explanation, explanationGeneratedAt })]);

    expect(html).toContain('AI 설명');
    expect(html).toContain('&lt;strong&gt;입고 예정 수량 확인&lt;/strong&gt;');
    expect(html).not.toContain('<strong>입고 예정 수량 확인</strong>');
    expect(html).toMatch(
      /<time[^>]* dateTime="2026-11-29T18:20:00\.123Z">2026\. 11\. 30\. 오전 3:20<\/time>/i,
    );
    expect(html).toContain('입고 예정 확인 필요');
    expect(html).toContain('font-semibold tabular-nums">30개</span>');
  });

  it.each<Partial<ReorderSuggestion>>([
    {},
    { explanation: null, explanationGeneratedAt: null },
    { explanation },
    { explanationGeneratedAt },
    { explanation: ' \n ', explanationGeneratedAt },
    { explanation, explanationGeneratedAt: 'invalid' },
    { explanation, explanationGeneratedAt: '2026-02-30T01:00:00Z' },
  ])('설명이나 생성 시각을 표시할 수 없으면 기존 행을 유지한다 (%j)', (fields) => {
    expect(table([row(fields)])).toBe(table([row()]));
  });
});

describe('상태 고르기', () => {
  it('지금 상태를 표시하고, 고르면 첫 페이지로 간다', () => {
    const html = renderToStaticMarkup(<StatusFilter query={{ status: 'SUFFICIENT', page: 3 }} />);
    expect(html).toMatch(/aria-current="page"[^>]*>재고 충분/);
    expect(html).toContain('href="/stocks/reorder-suggestions?status=REORDER_NOW"');
    expect(html).toContain('href="/stocks/reorder-suggestions"');
  });
});

describe('메뉴 강조', () => {
  const groups: NavGroup[] = [
    {
      title: '상품',
      items: [
        { label: '재고', href: '/stocks' },
        { label: '재주문 추천', href: '/stocks/reorder-suggestions' },
        { label: '준비 중' },
      ],
    },
  ];

  it('겹치는 메뉴 중 가장 긴 주소 하나만 켠다', () => {
    expect(activeNavHref(groups, '/stocks/reorder-suggestions')).toBe(
      '/stocks/reorder-suggestions',
    );
    expect(activeNavHref(groups, '/stocks/42')).toBe('/stocks');
    expect(activeNavHref(groups, '/stocks')).toBe('/stocks');
    expect(activeNavHref(groups, '/orders')).toBeNull();
  });
});
