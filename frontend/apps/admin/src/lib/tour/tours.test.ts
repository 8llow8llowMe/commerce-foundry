import { describe, expect, it } from 'vitest';
import { driveSteps, escapeHtml } from './steps';
import {
  ALL_TOURS,
  CONSOLE_TOUR,
  helpTopicFor,
  PRODUCT_NEW_TOUR,
  toursFor,
  type Tour,
} from './tours';

describe('helpTopicFor · toursFor', () => {
  it('재고 목록은 빈 검색 결과에서도 안내하고, 상세는 재고 표가 있어야 시작한다', () => {
    const list = helpTopicFor('/stocks');
    const detail = helpTopicFor('/stocks/42');
    expect(list).toMatchObject({ title: '재고', tour: { id: 'stocks-v1' } });
    expect(detail).toMatchObject({ title: '옵션별 재고', tour: { id: 'stock-detail-v1' } });
    expect(driveSteps(list.tour!, (target) => target === 'product-search')).toHaveLength(1);
    expect(driveSteps(detail.tour!, () => false)).toBeNull();
    expect(driveSteps(detail.tour!, (target) => target === 'stock-table')).toHaveLength(2);
  });

  it('경로마다 도움말을 고르고, 없는 경로는 기본 도움말이다', () => {
    expect(helpTopicFor('/size-charts/42').title).toBe('사이즈표 입력');
    expect(helpTopicFor('/size-charts').title).toBe('상품 사이즈표');
    // 일괄 화면은 상품별 입력 패턴(`/size-charts/{상품}`)보다 먼저 맞아 편집기 투어가 뜨지 않는다
    expect(helpTopicFor('/size-charts/batch').title).toBe('여러 상품 AI 초안 요청');
    expect(helpTopicFor('/size-charts/batch').tour).toBeNull();
    expect(helpTopicFor('/stocks/7').title).toBe('옵션별 재고');
    // 재주문 추천은 옵션별 재고 패턴(`/stocks/{상품}`)보다 먼저 맞아 재고 상세 투어가 뜨지 않는다(#841)
    expect(helpTopicFor('/stocks/reorder-suggestions').title).toBe('재주문 추천');
    expect(toursFor('/stocks/reorder-suggestions').map((tour) => tour.id)).toEqual([
      CONSOLE_TOUR.id,
    ]);
    expect(helpTopicFor('/stocks/low')).toMatchObject({ title: '품절 임박 SKU', tour: null });
    expect(helpTopicFor('/jobs/9').title).toBe('백그라운드 작업');
    expect(helpTopicFor('/practice').title).toBe('샘플 주문 업무 연습');
    expect(helpTopicFor('/practice').tour).toBeNull();
    expect(helpTopicFor('/nope').title).toBe('도움말');
  });

  it('방문 분석 도움말은 현재 집계와 조회 조작을 설명하고 서버 등록 전에는 화면 투어를 열지 않는다', () => {
    const { title, summary, faq, tour } = helpTopicFor('/analytics');
    expect(title).toBe('방문 분석');
    expect(summary).toContain('최대 31일');
    expect(faq.find(({ question }) => question.includes('일별 조회수'))?.answer).toContain(
      '표로 보기',
    );
    expect(faq.find(({ question }) => question.includes('평균 체류 시간'))?.answer).toContain(
      '체류 시간 표본이 없으면 대시',
    );
    expect(faq.find(({ question }) => question.includes('UTM 유입'))?.answer).toContain(
      '첫 페이지 조회',
    );
    expect(tour).toBeNull();
    expect(toursFor('/analytics')).toEqual([CONSOLE_TOUR]);
  });

  it('콘솔 투어가 먼저, 화면 투어가 있으면 그다음이다', () => {
    expect(toursFor('/members').map((tour) => tour.id)).toEqual([CONSOLE_TOUR.id]);
    expect(toursFor('/stocks').map((tour) => tour.id)).toEqual([CONSOLE_TOUR.id, 'stocks-v1']);
    expect(toursFor('/orders').map((tour) => tour.id)).toEqual([CONSOLE_TOUR.id, 'orders-v2']);
    expect(toursFor('/orders/42').map((tour) => tour.id)).toEqual([
      CONSOLE_TOUR.id,
      'order-detail-v2',
    ]);
    expect(toursFor('/products/new').map((tour) => tour.id)).toEqual([
      CONSOLE_TOUR.id,
      PRODUCT_NEW_TOUR.id,
    ]);
    expect(toursFor('/products').map((tour) => tour.id)).toEqual([CONSOLE_TOUR.id, 'products-v1']);
    expect(toursFor('/products/42').map((tour) => tour.id)).toEqual([
      CONSOLE_TOUR.id,
      'product-detail-v1',
    ]);
    expect(toursFor('/claims').map((tour) => tour.id)).toEqual([CONSOLE_TOUR.id, 'claims-v1']);
    expect(toursFor('/claims/42').map((tour) => tour.id)).toEqual([
      CONSOLE_TOUR.id,
      'claim-detail-v2',
    ]);
    expect(toursFor('/products/42/edit').map((tour) => tour.id)).toEqual([
      CONSOLE_TOUR.id,
      'product-edit-v1',
    ]);
    expect(toursFor('/payments').map((tour) => tour.id)).toEqual([CONSOLE_TOUR.id, 'payments-v1']);
  });

  it('상품 상세 · 수정 · 결제 확인 화면에 도움말이 있다(상품 등록 경로가 상세 패턴에 먹히지 않는다)', () => {
    expect(helpTopicFor('/products/new').title).toBe('상품 등록');
    expect(helpTopicFor('/products/42').title).toBe('상품 상세');
    expect(helpTopicFor('/products/42/edit').title).toBe('상품 기본 정보 수정');
    expect(helpTopicFor('/products/42/edit/pricing').title).toBe('상품 구역 수정');
    expect(toursFor('/products/42/edit/options').map((tour) => tour.id)).toEqual([CONSOLE_TOUR.id]);
    expect(helpTopicFor('/payments').title).toBe('결제 확인');
  });

  it('클레임 목록 · 상세에 도움말이 있고, 목록 투어는 표가 빈 목록이면 없어 선택이며 처리 준비 중 안내는 가운데에 뜬다', () => {
    expect(helpTopicFor('/claims').title).toBe('클레임');
    expect(helpTopicFor('/claims/42').title).toBe('클레임 상세');
    expect(
      toursFor('/claims')[1]?.steps.map((step) => [step.target, step.optional ?? false]),
    ).toEqual([
      ['claim-filters', false],
      ['claim-table', true],
      [null, false],
    ]);
  });

  it('클레임 상세 투어는 늘 있는 접수 내용 · 항목만 필수이고, 결제 후 취소에만 있는 처리 상황 · 다시 시도는 선택이다', () => {
    const tour = toursFor('/claims/42')[1];
    expect(tour?.steps.map((step) => [step.target, step.optional ?? false])).toEqual([
      ['claim-summary', false],
      ['claim-items', false],
      ['claim-recovery', true],
      ['claim-retry', true],
      ['claim-decisions', true],
      [null, false],
    ]);
    // 반품 접수(처리 상황 · 다시 시도 없음)에서도 필수 요소만으로 돈다
    const steps = driveSteps(
      tour!,
      (target) => target === 'claim-summary' || target === 'claim-items',
    );
    expect(steps?.map((step) => step.element ?? null)).toEqual([
      '[data-tour="claim-summary"]',
      '[data-tour="claim-items"]',
      null,
    ]);
  });

  it('상품 목록 · 상세 투어는 등록 시작점 · 수정 링크 같은 늘 있는 요소를 필수로, 빈 표 · 삭제 칸은 선택으로 가리킨다', () => {
    const targets = (pathname: string) =>
      toursFor(pathname)[1]?.steps.map((step) => [step.target, step.optional ?? false]);
    expect(targets('/products')).toEqual([
      ['product-create', false],
      ['product-filters', false],
      ['product-table', true],
    ]);
    expect(targets('/products/42')).toEqual([
      ['product-edit-links', false],
      ['product-related', false],
      ['product-detail-skus', false],
      ['product-delete', true],
    ]);
  });

  it('사이즈표 입력 투어(v2)는 AI 초안 단계를 필수로, 검토 칸은 초안을 불러왔을 때만 있어 선택으로 가리킨다', () => {
    const tour = toursFor('/size-charts/42')[1];
    expect(tour?.id).toBe('size-chart-editor-v2');
    expect(tour?.steps.map((step) => [step.target, step.optional ?? false])).toEqual([
      ['size-template', false],
      ['size-ai-draft', false],
      ['size-grid', true],
      ['size-ai-review', true],
      ['size-save', false],
    ]);
  });

  it('알림 센터 투어는 늘 있는 알림 버튼만 필수이고, 작업 목록 조건 · 표는 선택이라 작업 상세에서도 돈다', () => {
    for (const pathname of ['/jobs', '/jobs/9']) {
      const tour = toursFor(pathname)[1];
      expect(tour?.id).toBe('jobs-v1');
      expect(tour?.steps.map((step) => [step.target, step.optional ?? false])).toEqual([
        ['notifications', false],
        ['job-filters', true],
        ['job-table', true],
        [null, false],
      ]);
    }
  });

  it('결제 확인 투어는 표가 빈 목록이면 없어 선택이고, 읽기 전용 안내는 가운데에 뜬다', () => {
    expect(
      toursFor('/payments')[1]?.steps.map((step) => [step.target, step.optional ?? false]),
    ).toEqual([
      ['payment-filters', false],
      ['payment-table', true],
      [null, false],
    ]);
  });

  it('송장 단계는 주문 투어의 상태 변경 뒤 · 이력 앞에 있고, 상세의 송장은 준비중 주문에만 있어 선택이다', () => {
    const targets = (pathname: string) =>
      toursFor(pathname)[1]?.steps.map((step) => [step.target, step.optional ?? false]);
    expect(targets('/orders')).toEqual([
      ['order-filters', false],
      ['order-table', true],
      ['order-bulk', false],
      ['order-picking', false],
      ['order-shipment-bulk', false],
    ]);
    expect(targets('/picking/42')).toEqual([
      ['picking-list', false],
      ['picking-checks', false],
      ['picking-check-all', false],
      [null, false],
    ]);
    expect(helpTopicFor('/picking/42').title).toBe('출고 작업대');
    expect(targets('/orders/42')).toEqual([
      ['order-status', false],
      ['order-status-actions', false],
      ['order-shipment', true],
      ['order-histories', false],
    ]);
  });

  it('상품 등록 투어(v2)는 폼 구역 순서대로 이미지 칸을 포함한 필수 앵커만 가리키고, 문구는 평문이다', () => {
    expect(PRODUCT_NEW_TOUR.id).toBe('product-new-v2');
    expect(PRODUCT_NEW_TOUR.steps.map((step) => [step.target, step.optional ?? false])).toEqual([
      ['product-basic', false],
      ['product-images', false],
      ['product-price', false],
      ['product-options', false],
      ['product-skus', false],
      ['product-submit', false],
    ]);
    for (const step of PRODUCT_NEW_TOUR.steps) {
      expect(`${step.title}${step.body}`).not.toMatch(/[<>&]/);
    }
  });

  it('메뉴 화면 투어는 트리 · 상세 · 저장 · 미리보기를 필수로, 저장 뒤에만 있는 게시 구역은 선택으로 가리킨다', () => {
    expect(helpTopicFor('/store/navigation').title).toBe('메뉴');
    expect(toursFor('/store/navigation').map((tour) => tour.id)).toEqual([
      CONSOLE_TOUR.id,
      'store-navigation-v1',
    ]);
    expect(
      toursFor('/store/navigation')[1]?.steps.map((step) => [step.target, step.optional ?? false]),
    ).toEqual([
      ['nav-tree', false],
      ['nav-detail', false],
      ['nav-save', false],
      ['nav-preview', false],
      ['nav-publish', true],
    ]);
    // 푸터 화면은 메뉴 도움말을 쓰지 않는다
    expect(helpTopicFor('/store/footer').title).not.toBe('메뉴');
  });

  it('투어 아이디는 겹치지 않는다', () => {
    const ids = ALL_TOURS.map((tour) => tour.id);
    expect(new Set(ids).size).toBe(ids.length);
  });

  it('투어 문구에는 HTML 로 읽힐 글자가 없다(driver.js 가 innerHTML 로 넣는다)', () => {
    for (const step of ALL_TOURS.flatMap((tour) => tour.steps)) {
      expect(`${step.title}${step.body}`).not.toMatch(/[<>&]/);
    }
  });

  it('투어마다 필수 요소를 가리키는 단계가 하나 이상 있거나, 가리키는 요소가 없다', () => {
    for (const tour of ALL_TOURS) {
      const targeted = tour.steps.filter((step) => step.target !== null);
      if (targeted.length > 0) expect(targeted.some((step) => !step.optional)).toBe(true);
    }
  });
});

describe('driveSteps', () => {
  const tour: Tour = {
    id: 't',
    steps: [
      { target: null, title: '처음', body: '<b>안내</b>' },
      { target: 'a', title: 'A', body: 'a', side: 'right' },
      { target: 'b', title: 'B', body: 'b', optional: true },
    ],
  };

  it('없는 선택 요소 단계를 빼고 문구를 이스케이프한다', () => {
    const steps = driveSteps(tour, (target) => target === 'a');
    expect(steps).toEqual([
      { popover: { title: '처음', description: '&lt;b&gt;안내&lt;/b&gt;' } },
      { element: '[data-tour="a"]', popover: { title: 'A', description: 'a', side: 'right' } },
    ]);
    expect(driveSteps(tour, () => true)).toHaveLength(3);
  });

  it('필수 요소가 없으면 시작하지 않는다', () => {
    expect(driveSteps(tour, (target) => target === 'b')).toBeNull();
    const centered: Tour = { id: 'c', steps: [{ target: null, title: 'x', body: 'y' }] };
    expect(driveSteps(centered, () => false)).toHaveLength(1);
  });

  it('escapeHtml', () => {
    expect(escapeHtml(`a&b<"'>`)).toBe('a&amp;b&lt;&quot;&#39;&gt;');
  });
});
