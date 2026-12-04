import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import type { HomeTask } from '@/lib/home/tasks';
import { HomeTaskCards } from './HomeTaskCards';

vi.mock('@/components/product/RefreshButton', () => ({
  RefreshButton: ({ children }: { children: string }) => <button type="button">{children}</button>,
}));

const paid: HomeTask = {
  id: 'paid',
  description: null,
  unit: '건',
  note: null,
  title: '결제 완료 주문',
  href: '/orders?status=PAID',
  state: { kind: 'ready', count: 0 },
};
const preparing: HomeTask = {
  id: 'preparing',
  description: null,
  unit: '건',
  note: null,
  title: '상품 준비 중 주문',
  href: '/orders?status=PREPARING',
  state: { kind: 'ready', count: 1_024 },
};
const handoff: HomeTask = {
  id: 'handoff',
  description: null,
  unit: '건',
  note: null,
  title: '상담 이관 대기',
  href: null,
  state: { kind: 'unauthorized' },
};
const reorder: HomeTask = {
  id: 'reorder',
  title: '지금 주문이 필요한 SKU',
  description: '최근 판매량과 납기로 계산한 재주문 추천입니다.',
  unit: '개',
  note: null,
  href: null,
  state: { kind: 'forbidden' },
};

const lowStock: HomeTask = {
  id: 'lowStock',
  title: '품절 임박 SKU',
  description: '기준 수량을 정해 둔 SKU 중 판매 가능 수량이 기준 이하인 SKU 입니다.',
  unit: '개',
  note: '어느 SKU 인지 보여 주는 목록 화면은 아직 없습니다.',
  href: null,
  state: { kind: 'ready', count: 0 },
};

describe('HomeTaskCards', () => {
  it('실제 0건과 전체 건수를 목록 링크와 함께 보여 주고 세션이나 권한이 없으면 링크를 숨긴다', () => {
    const html = renderToStaticMarkup(
      <HomeTaskCards tasks={[paid, preparing, handoff, reorder]} />,
    );
    expect(html).toContain('0건');
    expect(html).toContain('1,024건');
    expect(html).toContain('href="/orders?status=PAID"');
    expect(html).toContain('href="/orders?status=PREPARING"');
    expect(html).toContain('aria-label="결제 완료 주문 목록 보기"');
    expect(html).toContain('로그인이 만료되었습니다. 다시 로그인해 주세요.');
    expect(html).toContain('조회 권한이 없습니다.');
    expect(html).toContain('href="/login"');
    expect(html.match(/목록 보기"/g)).toHaveLength(2);
  });

  it.each([
    { kind: 'notCalculated' as const, message: '아직 추천이 계산되지 않았습니다.' },
    { kind: 'stale' as const, message: '최근 추천 계산이 오래되었습니다.' },
  ])(
    '재주문 추천이 없거나 오래됐으면 상태와 기존 추천 목록 링크를 표시한다 ($kind)',
    ({ kind, message }) => {
      const href = '/stocks/reorder-suggestions?status=REORDER_NOW';
      const html = renderToStaticMarkup(
        <HomeTaskCards tasks={[{ ...reorder, href, state: { kind } }]} />,
      );
      expect(html).toContain(message);
      expect(html).toContain(`href="${href}"`);
      expect(html).not.toContain('0개');
    },
  );

  it('조회 오류 항목이 있어도 나머지 건수를 보이고 다시 불러오는 버튼을 둔다', () => {
    const html = renderToStaticMarkup(
      <HomeTaskCards tasks={[paid, { ...preparing, state: { kind: 'error' } }]} />,
    );
    expect(html).toContain('0건');
    expect(html).toContain('업무 건수를 불러오지 못했습니다.');
    expect(html).toContain('>업무 건수 다시 불러오기</button>');
  });

  it('품절 임박은 SKU 단위 건수와 정의 · 목록 화면이 없다는 안내를 보이고 링크를 두지 않는다', () => {
    const html = renderToStaticMarkup(
      <HomeTaskCards
        tasks={[
          {
            ...reorder,
            href: '/stocks/reorder-suggestions?status=REORDER_NOW',
            state: { kind: 'ready', count: 3 },
          },
          lowStock,
        ]}
      />,
    );
    expect(html).toContain('품절 임박 SKU');
    expect(html).toContain('최근 판매량과 납기로 계산한 재주문 추천입니다.');
    expect(html).toContain('판매 가능 수량이 기준 이하인 SKU 입니다.');
    expect(html).toContain('3개');
    expect(html).toContain('0개');
    expect(html).toContain('목록 화면은 아직 없습니다.');
    expect(html).not.toContain('aria-label="품절 임박 SKU 목록 보기"');
    expect(html.match(/목록 보기"/g)).toHaveLength(1);
  });

  it('품절 임박 권한이 없으면 목록 화면 안내 없이 권한 문구만 보인다', () => {
    const html = renderToStaticMarkup(
      <HomeTaskCards tasks={[{ ...lowStock, state: { kind: 'forbidden' } }]} />,
    );
    expect(html).toContain('조회 권한이 없습니다.');
    expect(html).not.toContain('목록 화면은 아직 없습니다.');
  });
});
