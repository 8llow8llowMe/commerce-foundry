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
});
