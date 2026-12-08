import { canAccessPath, permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { isReportId } from '@/lib/sales-report/query';
import { findHelpTopic, type HelpTopic } from './tours';

export type GuideMenuItem = { href: string; label: string };

export type GuideFeatures = Readonly<{ legalDraftGeneration: boolean }>;

type ScreenGuide = {
  keywords: readonly string[];
  summary?: string;
  actions?: readonly string[];
  result?: string;
};

/** 메뉴의 이름과 경로는 AdminShell에서 받는다. 이 목록은 업무 검색어와 화면 도움말을 보강한다. */
const SCREEN_GUIDES: Readonly<Partial<Record<string, ScreenGuide>>> = {
  '/orders': {
    keywords: ['송장', '출고', '배송 준비'],
    result: '주문 상세의 배송과 변경 이력을 확인하세요.',
  },
  '/claims': { keywords: ['취소', '반품', '교환', '환불'] },
  '/payments/refund-reconciliations': { keywords: ['환불 불일치', '결제 대사'] },
  '/shipping-policies/domestic': {
    keywords: ['배송비', '무료배송', '도서산간'],
    result: '저장 후 정책 변경 이력을 확인하세요.',
  },
  '/shipping-policies/international': {
    keywords: ['배송비', '해외배송'],
    result: '정책의 변경 이력을 확인하세요.',
  },
  '/support/conversations': {
    keywords: ['상담', '고객 문의', '상담원 이관'],
    summary: '고객 문의 목록과 상담 상태를 확인합니다.',
    actions: ['문의 목록에서 상담을 찾아 상세를 엽니다.'],
    result: '상담 상세에서 대화와 처리 상태를 확인하세요.',
  },
  '/support/knowledge': { keywords: ['상담 지식', 'FAQ'] },
  '/store/navigation': { keywords: ['스토어 메뉴', '헤더', '메뉴 게시'] },
  '/store/legal-documents': { keywords: ['약관', '개인정보 처리방침'] },
  '/jobs': { keywords: ['알림', '작업 결과', '실패 작업'] },
};

type GuideFeatureEntry = {
  key: string;
  href: string;
  label: string;
  keywords: readonly string[];
  feature: keyof GuideFeatures;
};

const FEATURE_GUIDES: readonly GuideFeatureEntry[] = [
  {
    key: 'legal-draft-generation',
    href: '/store/legal-documents',
    label: '약관 AI 초안 생성',
    keywords: ['약관 생성', '개인정보 초안'],
    feature: 'legalDraftGeneration',
  },
];

export type GuideIndexItem = GuideMenuItem & { key: string; keywords: readonly string[] };

/** 역할을 읽지 못한 경우 권한이 필요한 가이드의 실행 링크를 접는다. API 인가는 기존 서버가 맡는다. */
export function canShowScreenGuide(role: OperatorRole | null, pathname: string): boolean {
  return canAccessPath(permissionsOf(role) ?? [], pathname, role);
}

export function guideIndexOf(
  menu: readonly GuideMenuItem[],
  role: OperatorRole | null,
  features: GuideFeatures,
): GuideIndexItem[] {
  const visible = menu.filter(({ href }) => canShowScreenGuide(role, href));
  const items = visible.map(({ href, label }) => ({
    key: href,
    href,
    label,
    keywords: SCREEN_GUIDES[href]?.keywords ?? [],
  }));
  for (const { feature, ...entry } of FEATURE_GUIDES) {
    if (features[feature] && visible.some(({ href }) => href === entry.href)) items.push(entry);
  }
  return items;
}

export function searchGuides(items: readonly GuideIndexItem[], query: string): GuideIndexItem[] {
  const words = query.normalize('NFC').trim().toLowerCase().split(/\s+/).filter(Boolean);
  return items.filter(({ label, keywords }) => {
    const text = [label, ...keywords].join(' ').normalize('NFC').toLowerCase();
    return words.every((word) => text.includes(word));
  });
}

export type ScreenHelp = HelpTopic & {
  actions: readonly string[];
  result?: string;
};

/** 상세 화면에서는 목록의 조작 설명을 물려받지 않는다. */
function detailTitleFor(pathname: string): string | undefined {
  const [, area, screen, id, subpage] = pathname.split('/');
  if (area === 'support' && screen === 'conversations') {
    if (pathname === '/support/conversations/metrics') return '상담 일별 지표';
    if (id && /^[1-9]\d{0,18}$/.test(id) && pathname === `/support/conversations/${id}`) {
      return '상담 상세';
    }
  }
  if (area === 'support' && screen === 'knowledge') {
    if (pathname === '/support/knowledge/new') return '지식 문서 등록';
    if (id && /^\d{1,19}$/.test(id)) {
      if (pathname === `/support/knowledge/${id}`) return '지식 문서 상세';
      if (subpage === 'edit' && pathname === `/support/knowledge/${id}/edit`)
        return '지식 문서 수정';
    }
  }
  if (area === 'reports' && screen === 'sales' && id && isReportId(id)) {
    if (pathname === `/reports/sales/${id}`) return '매출 리포트 상세';
  }
}

export function screenHelpFor(
  pathname: string,
  menu: readonly GuideMenuItem[],
  role: OperatorRole | null,
): ScreenHelp | null {
  if (!canShowScreenGuide(role, pathname)) return null;
  const topic = findHelpTopic(pathname);
  const title = menu.find(({ href }) => href === pathname)?.label ?? detailTitleFor(pathname);
  const metadata = SCREEN_GUIDES[pathname];
  const help =
    topic ?? (title ? { title, summary: metadata?.summary ?? '', faq: [], tour: null } : null);
  if (!help) return null;
  return {
    ...help,
    actions: metadata?.actions ?? help.tour?.steps.map(({ title }) => title) ?? [],
    result: metadata?.result,
  };
}
