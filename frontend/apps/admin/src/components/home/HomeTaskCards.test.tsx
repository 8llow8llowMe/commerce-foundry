import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import type { HomeTask } from '@/lib/home/tasks';
import { HomeTaskCards } from './HomeTaskCards';

vi.mock('@/components/product/RefreshButton', () => ({
  RefreshButton: ({ children }: { children: string }) => <button type="button">{children}</button>,
}));

const paid: HomeTask = {
  id: 'paid',
  description: '결제가 끝나 제작 또는 상품 준비를 시작해야 하는 주문입니다.',
  unit: '건',
  title: '결제 완료 주문',
  href: '/orders?status=PAID',
  state: { kind: 'ready', count: 0 },
};
const preparing: HomeTask = {
  id: 'preparing',
  description: '준비를 마치면 송장을 등록하고 출고해야 하는 주문입니다.',
  unit: '건',
  title: '상품 준비 중 주문',
  href: '/orders?status=PREPARING',
  state: { kind: 'ready', count: 1_024 },
};
const handoff: HomeTask = {
  id: 'handoff',
  description: '고객이 상담원 연결을 기다리고 있는 상담입니다.',
  unit: '건',
  title: '상담 이관 대기',
  href: null,
  state: { kind: 'unauthorized' },
};
const reorder: HomeTask = {
  id: 'reorder',
  title: '지금 주문이 필요한 SKU',
  description: '최근 판매량과 납기로 계산한 재주문 추천입니다.',
  unit: '개',
  href: null,
  state: { kind: 'forbidden' },
};

const lowStock: HomeTask = {
  id: 'lowStock',
  title: '품절 임박 SKU',
  description: '기준 수량을 정해 둔 SKU 중 판매 가능 수량이 기준 이하인 SKU 입니다.',
  unit: '개',
  href: '/stocks/low',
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

  it('품절 임박은 SKU 단위 건수와 정의와 목록 링크를 보인다', () => {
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
    expect(html).toContain('href="/stocks/low"');
    expect(html).toContain('aria-label="품절 임박 SKU 목록 보기"');
    expect(html.match(/목록 보기"/g)).toHaveLength(2);
  });

  it('품절 임박 권한이 없으면 링크 없이 권한 문구만 보인다', () => {
    const html = renderToStaticMarkup(
      <HomeTaskCards tasks={[{ ...lowStock, href: null, state: { kind: 'forbidden' } }]} />,
    );
    expect(html).toContain('조회 권한이 없습니다.');
    expect(html).not.toContain('href="/stocks/low"');
  });

  it('건수를 읽은 시각을 한국 시간으로 표시하고 시각이 없으면 기준 문구를 생략한다', () => {
    // 2026-12-14T15:05Z → 서울 12월 15일 00:05 (날짜 경계)
    const checkedAt = new Date('2026-12-14T15:05:00Z');
    const html = renderToStaticMarkup(<HomeTaskCards tasks={[paid]} checkedAt={checkedAt} />);
    expect(html).toContain('dateTime="2026-12-14T15:05:00.000Z"');
    expect(html).toContain('12월 15일');
    expect(html).toContain('00:05');
    expect(html).toContain('(한국 시간) 기준 건수입니다.');

    expect(renderToStaticMarkup(<HomeTaskCards tasks={[paid]} />)).not.toContain('기준 건수');
    // 표시된 건수가 하나도 없으면 기준 시각도 보이지 않는다
    expect(
      renderToStaticMarkup(<HomeTaskCards tasks={[handoff, reorder]} checkedAt={checkedAt} />),
    ).not.toContain('기준 건수');
  });

  it('확인할 탐지 결과는 건 단위 건수와 탐지 결과 목록 링크를 보이고, 권한이 없으면 링크를 숨긴다', () => {
    const findings: HomeTask = {
      id: 'findings',
      title: '확인할 탐지 결과',
      description: 'AI 운영 비서가 찾은 출고 지연 주문 · 미처리 반품 등 확인이 필요한 업무입니다.',
      unit: '건',
      href: '/assistant/findings',
      state: { kind: 'ready', count: 12 },
    };
    const html = renderToStaticMarkup(<HomeTaskCards tasks={[findings]} />);
    expect(html).toContain('확인할 탐지 결과');
    expect(html).toContain('12건');
    expect(html).toContain('href="/assistant/findings"');
    expect(html).toContain('aria-label="확인할 탐지 결과 목록 보기"');

    const denied = renderToStaticMarkup(
      <HomeTaskCards tasks={[{ ...findings, href: null, state: { kind: 'forbidden' } }]} />,
    );
    expect(denied).toContain('조회 권한이 없습니다.');
    expect(denied).not.toContain('href="/assistant/findings"');
  });

  it('카드마다 확인해야 하는 이유를 한 줄로 보여 준다', () => {
    const html = renderToStaticMarkup(<HomeTaskCards tasks={[paid, preparing, handoff]} />);
    expect(html).toContain('제작 또는 상품 준비를 시작해야 하는 주문입니다.');
    expect(html).toContain('송장을 등록하고 출고해야 하는 주문입니다.');
    expect(html).toContain('상담원 연결을 기다리고 있는 상담입니다.');
  });
});
