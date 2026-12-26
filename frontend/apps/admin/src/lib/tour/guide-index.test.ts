import { describe, expect, it } from 'vitest';
import { guideIndexOf, screenHelpFor, searchGuides } from './guide-index';

const menu = [
  { href: '/orders', label: '주문 목록' },
  { href: '/shipping-policies/domestic', label: '국내 배송비 정책' },
  { href: '/shipping-policies/international', label: '해외 배송비 정책' },
  { href: '/support/conversations', label: '상담 인박스' },
  { href: '/payments/refund-reconciliations', label: '수동 환불 대사' },
  { href: '/analytics', label: '방문 분석' },
  { href: '/store/legal-documents', label: '약관 · 개인정보처리방침' },
  { href: '/displays/main', label: '메인' },
  { href: '/displays/looks', label: '룩' },
];
const enabled = { legalDraftGeneration: true };
const disabled = { legalDraftGeneration: false };

describe('업무별 가이드', () => {
  it('메뉴명과 업무 별칭으로 정적 진입 경로를 찾고, 일치하지 않으면 빈 결과다', () => {
    const guides = guideIndexOf(menu, 'OWNER', disabled);
    expect(searchGuides(guides, '  송장  ').map(({ href }) => href)).toEqual(['/orders']);
    expect(searchGuides(guides, '해외 배송비').map(({ href }) => href)).toEqual([
      '/shipping-policies/international',
    ]);
    expect(searchGuides(guides, '고객 문의').map(({ href }) => href)).toEqual([
      '/support/conversations',
    ]);
    expect(searchGuides(guides, '주문 목록').map(({ href }) => href)).toEqual(['/orders']);
    expect(searchGuides(guides, '존재하지 않는 업무')).toEqual([]);
  });

  it('분해된 한글과 공백을 정규화하고 메뉴명과 별칭의 모든 검색어를 적용한다', () => {
    const guides = guideIndexOf(menu, 'OWNER', disabled);
    expect(searchGuides(guides, '\t  ')).toEqual(guides);
    expect(
      searchGuides(guides, '주문 목록\u3000송장'.normalize('NFD')).map(({ href }) => href),
    ).toEqual(['/orders']);
    expect(searchGuides(guides, '주문 목록 송장 상담')).toEqual([]);
  });

  it('결제 실패를 찾으면 결제 화면과 탐지 결과를 함께 보이고, 권한이 없으면 결제 화면을 뺀다', () => {
    const items = [
      { href: '/payments', label: '결제 확인' },
      { href: '/assistant/findings', label: '탐지 결과' },
    ];
    const hrefs = (role: 'OWNER' | 'STAFF') =>
      searchGuides(guideIndexOf(items, role, disabled), '결제 실패').map(({ href }) => href);
    expect(hrefs('OWNER')).toEqual(['/payments', '/assistant/findings']);
    expect(hrefs('STAFF')).toEqual(['/assistant/findings']);
  });

  it('역할과 기존 기능 플래그로 노출을 제한하고 기본 메뉴는 유지한다', () => {
    expect(searchGuides(guideIndexOf(menu, 'STAFF', enabled), '수동 환불 대사')).toEqual([]);
    expect(searchGuides(guideIndexOf(menu, 'MANAGER', enabled), '방문 분석')).toEqual([]);
    expect(searchGuides(guideIndexOf(menu, null, enabled), '송장')).toEqual([]);
    expect(
      searchGuides(guideIndexOf(menu, 'OWNER', disabled), '약관').map(({ label }) => label),
    ).toEqual(['약관 · 개인정보처리방침']);
    expect(
      searchGuides(guideIndexOf(menu, 'OWNER', enabled), '약관').map(({ label }) => label),
    ).toEqual(['약관 · 개인정보처리방침', '약관 AI 초안 생성']);
    expect(searchGuides(guideIndexOf(menu, 'MANAGER', enabled), '약관')).toEqual([]);
    expect(searchGuides(guideIndexOf([], 'OWNER', enabled), '약관')).toEqual([]);
  });

  it('목록과 실제 상세를 구별하고 임의의 하위 경로에는 상위 투어를 붙이지 않는다', () => {
    expect(screenHelpFor('/orders', menu, 'STAFF')?.title).toBe('주문');
    expect(screenHelpFor('/orders/42', menu, 'STAFF')).toMatchObject({
      title: '주문 상세',
      tour: { id: 'order-detail-v2' },
    });
    expect(screenHelpFor('/support/conversations/42', menu, 'STAFF')).toMatchObject({
      title: '상담 상세',
      actions: [],
    });
    expect(screenHelpFor('/support/conversations/metrics', menu, 'STAFF')).toMatchObject({
      title: '상담 일별 지표',
      actions: [],
    });
    expect(screenHelpFor('/support/conversations/quality', menu, 'STAFF')).toMatchObject({
      title: 'AI 답변 품질',
      actions: [],
    });
    const absent = [
      '/support/conversations/slug',
      '/support/conversations/42/edit',
      '/support/conversation/42',
      '/jobs/cafe24-preflight',
      '/jobs/not-an-id',
      '/orders/9223372036854775808',
      '/products/drafts',
      '/products/not-an-id',
      '/products/42/edit/not-a-page',
      '/payments/refund-reconciliations',
      '/analytics',
    ];
    for (const pathname of absent) expect(screenHelpFor(pathname, menu, 'STAFF')).toBeNull();
    expect(screenHelpFor('/analytics', menu, 'MANAGER')).toBeNull();
    expect(screenHelpFor('/analytics', menu, 'ADMIN')?.title).toBe('방문 분석');
  });

  it('리포트 상세는 실제 양수 Long 경로와 조회 역할의 교집합에서만 안내한다', () => {
    const largestId = '/reports/sales/9223372036854775807';
    expect(screenHelpFor(largestId, menu, 'MANAGER')).toMatchObject({
      title: '매출 리포트 상세',
      actions: [],
      tour: null,
    });
    expect(screenHelpFor(largestId, menu, 'STAFF')).toBeNull();
    for (const suffix of ['0', '9223372036854775808', '42/edit']) {
      expect(screenHelpFor(`/reports/sales/${suffix}`, menu, 'OWNER')).toBeNull();
    }
  });

  it('메인과 룩에서 저장 결과를 확인할 위치를 안내하고 실제 메뉴만 검색한다', () => {
    const guides = guideIndexOf(menu, 'STAFF', disabled);
    expect(searchGuides(guides, '섹션 배치').map(({ href }) => href)).toEqual(['/displays/main']);
    expect(searchGuides(guides, '코디').map(({ href }) => href)).toEqual(['/displays/looks']);
    expect(searchGuides(guides, '페이지 초안')).toEqual([]);

    const main = screenHelpFor('/displays/main', menu, 'STAFF');
    expect(main?.actions.join(' ')).toContain('순서 저장');
    expect(main?.result).toContain('쇼핑몰 메인');
    expect(main?.faq.map(({ question }) => question)).toContain('미리보기가 비어 있어요.');
    expect(main?.tour).toBeNull();
    expect(screenHelpFor('/displays/looks', menu, 'STAFF')?.result).toContain('SHOP THE LOOK');
  });

  it('페이지 초안 진입과 실제 편집 경로를 구별하고 대표 관리자에게 조작 순서를 안내한다', () => {
    const entry = screenHelpFor('/displays/pages', menu, 'OWNER');
    const editor = screenHelpFor('/displays/pages/9007199254740993', menu, 'ADMIN');
    expect(entry?.actions.join(' ')).toContain('페이지 ID');
    expect(editor?.actions.join(' ')).toMatch(/최신 초안 조회.*미리보기.*초안 저장.*게시 및 복원/);
    expect(editor?.result).toContain('/pages/공개주소');
    expect(editor?.tour).toBeNull();
    for (const role of ['MANAGER', 'STAFF'] as const) {
      expect(screenHelpFor('/displays/pages/42', menu, role)).toMatchObject({
        summary: expect.stringContaining('상품 관리 권한'),
        actions: [],
      });
    }
    expect(screenHelpFor('/displays/pages', menu, null)).toBeNull();
    for (const invalid of ['0', '0042', '9223372036854775808', '42/edit', '[pageId]']) {
      expect(screenHelpFor(`/displays/pages/${invalid}`, menu, 'OWNER')).toBeNull();
    }
  });
});
