import { brand } from '@cf/brand';
import Link from 'next/link';
import type { ReactNode } from 'react';
import { permissionsOf, visibleNav, type OperatorRole } from '@/lib/auth/permissions';
import { legalDraftGenerationEnabled } from '@/lib/env';
import { AccountMenu } from './AccountMenu';
import { JobTray } from './job/JobTray';
import { NavLinks, type NavGroup } from './NavLinks';
import { NotificationCenter } from './notification/NotificationCenter';
import { RouteGate } from './RouteGate';
import { MAIN_ID, SkipLink } from './SkipLink';
import { HelpMenu } from './tour/HelpMenu';
import { TourRunner } from './tour/TourRunner';

/** 메뉴. 화면이 생길 때마다 여기에 더한다(상품 등록 `/products/new` 은 상품 목록 안 버튼 — 메뉴 '상품 목록' 이 하위 경로까지 켜진다. 주문 상세 `/orders/{id}` 도 '주문 목록' 이 켜진다) */
const NAV: NavGroup[] = [
  {
    title: '상품',
    items: [
      { label: '상품 목록', href: '/products' },
      { label: '카테고리', href: '/categories' },
      { label: '재고', href: '/stocks' },
      { label: '재주문 추천', href: '/stocks/reorder-suggestions' },
      { label: '원가', href: '/sku-costs' },
      { label: '사이즈표', href: '/size-charts' },
      { label: '사이즈표 템플릿', href: '/size-chart-templates' },
    ],
  },
  {
    title: '주문',
    items: [
      { label: '주문 목록', href: '/orders' },
      { label: '결제 확인', href: '/payments' },
      { label: '수동 환불 대사', href: '/payments/refund-reconciliations' },
      { label: '정산 조회', href: '/settlements' },
      { label: '클레임', href: '/claims' },
    ],
  },
  {
    title: '전시 관리',
    items: [
      { label: '메인', href: '/displays/main' },
      { label: '룩', href: '/displays/looks' },
    ],
  },
  {
    title: '배송',
    items: [
      { label: '국내 배송비 정책', href: '/shipping-policies/domestic' },
      { label: '해외 배송비 정책', href: '/shipping-policies/international' },
    ],
  },
  {
    title: '회원',
    items: [{ label: '회원 목록', href: '/members' }],
  },
  {
    title: 'CS',
    items: [
      { label: '상담 인박스', href: '/support/conversations' },
      { label: '지식 관리', href: '/support/knowledge' },
    ],
  },
  {
    title: '쇼핑몰 설정',
    items: [
      { label: '쇼핑몰 정보', href: '/store/profile' },
      { label: '약관 · 개인정보처리방침', href: '/store/legal-documents' },
      { label: '푸터', href: '/store/footer' },
      { label: '메뉴', href: '/store/navigation' },
      { label: '브랜드 이미지', href: '/store/brand-assets' },
    ],
  },
  {
    title: '분석',
    items: [
      { label: '방문 분석', href: '/analytics' },
      { label: '매출 리포트', href: '/reports/sales' },
    ],
  },
  {
    title: 'AI 운영 비서',
    // 출고 · 주문 · 정산 조회 중 하나만 있어도 보인다(`ROUTE_PERMISSIONS` any-of)
    items: [{ label: '탐지 결과', href: '/assistant/findings' }],
  },
  {
    title: '운영',
    items: [
      { label: '백그라운드 작업', href: '/jobs' },
      { label: '관리자 계정', href: '/admins' },
      { label: '관리자 감사 로그', href: '/audit-logs' },
    ],
  },
];

/**
 * 어드민 콘솔 화면 틀 — 상단 바(홈 · 작업 진행 · 알림 · 도움말 · 계정 메뉴) · 왼쪽 메뉴 · 본문. 좁은 화면에서는 메뉴가 본문 위로 온다.
 * 작업 진행(`JobTray`)과 알림(`NotificationCenter`)은 이 틀에 붙어 화면을 옮겨도 이어진다(#214).
 * 도움말(`HelpMenu`)과 온보딩 투어(`TourRunner`, #228)도 여기 붙는다 — 투어가 가리키는 요소에는 `data-tour` 를 단다.
 * 맨 앞에 키보드용 "본문으로 건너뛰기"(`SkipLink`)가 있다.
 * 로그인 화면은 이 틀 밖이다(`app/login`).
 * 운영자 역할(#237)로 권한 없는 메뉴를 빼고, 그런 화면에 주소로 들어오면 `RouteGate` 가 403 안내를 그린다 — 인가의 정본은 서버다.
 */
export function AdminShell({
  role,
  quickReferenceHref,
  children,
}: {
  role: OperatorRole | null;
  quickReferenceHref: string | null;
  children: ReactNode;
}) {
  const permissions = permissionsOf(role);
  const navigation = visibleNav(NAV, permissions, role);
  const helpMenuItems = navigation.flatMap(({ items }) =>
    items.flatMap(({ href, label }) => (href ? [{ href, label }] : [])),
  );
  return (
    <div className="flex min-h-dvh flex-col">
      <SkipLink />
      <header className="flex h-14 items-center print:hidden justify-between gap-4 bg-primary px-4 text-primary-fg">
        <Link href="/" className="text-sm font-semibold">
          {brand.name} 어드민
        </Link>
        <div className="flex items-center gap-1 sm:gap-2">
          <JobTray />
          <div data-tour="notifications">
            <NotificationCenter />
          </div>
          <div data-tour="help">
            <HelpMenu
              menu={helpMenuItems}
              role={role}
              quickReferenceHref={quickReferenceHref}
              features={{ legalDraftGeneration: legalDraftGenerationEnabled }}
            />
          </div>
          <AccountMenu />
        </div>
      </header>
      <div className="flex flex-1 flex-col md:flex-row">
        <aside data-tour="nav" className="bg-muted px-3 print:hidden py-6 md:w-56 md:shrink-0">
          <NavLinks groups={navigation} />
        </aside>
        {/* tabIndex 를 두지 않는다 — 브라우저가 #main 을 다음 Tab 의 시작점으로 삼는다. tabIndex -1 이면 본문 빈 곳을 누를 때마다
            main 이 포커스를 받아 투어가 끝난 뒤 그리로 돌아간다 */}
        <main id={MAIN_ID} className="min-w-0 flex-1 px-4 py-8 md:px-10">
          <RouteGate permissions={permissions} role={role}>
            {children}
          </RouteGate>
        </main>
      </div>
      <TourRunner role={role} />
    </div>
  );
}
