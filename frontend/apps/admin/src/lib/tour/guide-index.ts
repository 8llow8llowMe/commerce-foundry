import { canAccessPath, permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { isLongId } from '@/lib/product/query';
import { isReportId } from '@/lib/sales-report/query';
import { findHelpTopic, type HelpTopic } from './tours';

export type GuideMenuItem = { href: string; label: string };

export type GuideFeatures = Readonly<{ legalDraftGeneration: boolean }>;

type ScreenGuide = {
  keywords: readonly string[];
  title?: string;
  summary?: string;
  actions?: readonly string[];
  result?: string;
  faq?: HelpTopic['faq'];
};

const PAGE_DRAFT_PATH = '/displays/pages';

/** 메뉴의 이름과 경로는 AdminShell에서 받는다. 이 목록은 업무 검색어와 화면 도움말을 보강한다. */
const SCREEN_GUIDES: Readonly<Partial<Record<string, ScreenGuide>>> = {
  '/displays/main': {
    keywords: ['메인 전시', '섹션 배치', '전시 미리보기'],
    actions: [
      '전시 관리의 메인에서 섹션을 추가하거나 수정해 문구와 상품을 바꿉니다.',
      '미리보기가 표시되면 PC·모바일에서 저장 전 화면을 확인합니다.',
      '메인에 노출과 노출 기간을 확인해 섹션을 저장하세요. 목록에서도 노출을 바꿀 수 있고, 배치 변경에는 순서 저장을 누릅니다.',
    ],
    result:
      '저장 후 약 1분 뒤 고객용 쇼핑몰 메인에서 확인하세요. 예약 섹션은 노출 기간에 보입니다. 기본 메인 화면을 대체한다는 안내가 나오면 적용 범위를 확인하세요.',
    faq: [
      {
        question: '미리보기가 비어 있어요.',
        answer:
          '섹션이 숨김이거나 노출 기간 밖인지, 선택한 상품이 공개 상태인지 확인하세요. 미리보기 버튼이 없으면 담당자에게 미리보기 연결을 확인해 주세요.',
      },
      {
        question: '저장하거나 미리볼 수 없어요.',
        answer: '섹션 편집·저장·미리보기에는 대표 관리자의 상품 관리 권한이 필요합니다.',
      },
      {
        question: '별도 기획전 페이지는 어디서 편집하나요?',
        answer:
          '대표 관리자는 페이지 초안 화면(/displays/pages)에서 기획전을 만들거나 페이지 ID로 열 수 있습니다.',
      },
    ],
  },
  '/displays/looks': {
    keywords: ['룩 전시', '상품 상세', '코디', 'SHOP THE LOOK'],
    summary: '대표 이미지와 함께 입은 상품을 묶어 상품 상세의 SHOP THE LOOK에 표시합니다.',
    actions: [
      '전시 관리의 룩에서 룩 추가 또는 수정을 열고 대표 이미지와 구성 상품을 확인합니다.',
      '편집 화면에서 이미지를 확인하고 고객에게 노출과 저장을 선택합니다. 목록에서 순서를 바꿨다면 순서 저장을 누릅니다.',
    ],
    result:
      '룩 기능이 켜진 쇼핑몰에서는 저장 후 약 1분 뒤 공개된 구성 상품의 상세에서 SHOP THE LOOK을 확인하세요. 노출 중인 메인 룩 섹션에 선택된 공개 룩은 쇼핑몰 메인에서도 확인할 수 있습니다.',
    faq: [
      {
        question: '저장할 수 없거나 고객 화면에 룩이 없어요.',
        answer:
          '저장과 노출 변경에는 대표 관리자의 상품 관리 권한이 필요합니다. 삭제된 구성 상품은 수정 화면에서 빼고, 룩 기능·룩의 노출·구성 상품의 공개 상태를 확인하세요.',
      },
    ],
  },
  [PAGE_DRAFT_PATH]: {
    keywords: ['기획전 초안', '페이지 초안'],
    title: '페이지 초안',
    summary: '새 기획전 페이지의 초안을 만들거나 페이지 ID로 기존 초안을 엽니다.',
    actions: [
      '새 페이지 만들기에서 페이지 제목과 공개 주소를 입력한 뒤 초안 만들고 편집하기를 누릅니다. 공개 주소는 생성 뒤 고정됩니다.',
      '이미 만든 페이지는 기존 초안 열기에서 페이지 ID로 편집기로 이동합니다.',
    ],
    result: '새 초안은 편집기에서 확인할 수 있습니다. 고객용 페이지에는 게시한 내용이 표시됩니다.',
  },
  '/orders': {
    keywords: ['송장', '출고', '배송 준비'],
    result: '주문 상세의 배송과 변경 이력을 확인하세요.',
  },
  '/claims': { keywords: ['취소', '반품', '교환', '환불'] },
  '/payments': { keywords: ['결제 실패'] },
  '/payments/refund-reconciliations': { keywords: ['환불 불일치', '결제 대사'] },
  '/shipping-policies/domestic': {
    keywords: ['배송비', '무료배송', '도서산간'],
    result:
      '정책이 저장되면 화면 상단의 마지막 저장 시각과 폼 아래 변경 이력에서 확인할 수 있습니다.',
  },
  '/shipping-policies/international': {
    keywords: ['배송비', '해외배송'],
    result:
      '화면 상단에서 마지막 저장 시각을 확인하세요. 화면을 다시 열면 저장된 현재 정책 값을 확인할 수 있습니다.',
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
  '/assistant/findings': {
    keywords: [
      '운영 비서',
      '탐지',
      '출고 지연',
      '미처리 반품',
      '고액 주문',
      '같은 배송지',
      '결제 실패',
    ],
    summary: 'AI 운영 비서가 찾은 확인이 필요한 업무를 상태와 종류로 골라 봅니다.',
    actions: [
      '상태와 종류를 고른 뒤 검색을 누릅니다.',
      '열기를 눌러 해당 업무 화면에서 처리합니다.',
    ],
  },
};

const PAGE_EDITOR_GUIDE: Omit<ScreenGuide, 'keywords'> = {
  title: '페이지 그리드 편집',
  summary: '기획전 페이지의 블록을 편집하고 초안과 공개본을 각각 확인합니다.',
  actions: [
    '최신 초안 조회로 저장된 초안 버전을 확인한 뒤 텍스트·그룹·상품·룩 블록을 추가하거나 배치합니다.',
    '미리보기에서 PC와 모바일 배치를 확인한 뒤 초안 저장을 누릅니다.',
    '공개할 준비가 되면 게시 및 복원에서 저장된 초안 번호가 맞는지 확인하고 해당 초안 번호의 게시 버튼을 누릅니다.',
  ],
  result:
    '게시 이력 조회에서 최근 확인한 게시본 번호를 확인하세요. 공개 페이지가 활성화된 스토어프론트에서는 /pages/공개주소 경로에서 확인할 수 있습니다.',
  faq: [
    {
      question: '미리보기가 비거나 게시 버튼을 누를 수 없어요.',
      answer:
        '최신 초안을 조회하고 블록이 있는지 확인하세요. 편집한 내용은 초안 저장을 마친 뒤 해당 버전을 게시할 수 있습니다.',
    },
    {
      question: '상품이나 룩 블록을 추가할 수 없어요.',
      answer:
        '최신 초안이 열렸는지, 선택한 상품이나 룩의 ID가 유효한지 확인하세요. 초안의 블록 수나 문서 크기 제한에 도달했다면 기존 내용을 줄여 주세요.',
    },
  ],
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
    if (pathname === '/support/conversations/quality') return 'AI 답변 품질';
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
  const pageEditor =
    pathname.startsWith(`${PAGE_DRAFT_PATH}/`) &&
    isLongId(pathname.slice(PAGE_DRAFT_PATH.length + 1));
  const metadata = pageEditor ? PAGE_EDITOR_GUIDE : SCREEN_GUIDES[pathname];
  const title =
    metadata?.title ??
    menu.find(({ href }) => href === pathname)?.label ??
    detailTitleFor(pathname);
  if ((pathname === PAGE_DRAFT_PATH || pageEditor) && role !== 'ADMIN' && role !== 'OWNER') {
    return {
      title: title ?? '페이지 초안',
      summary: '페이지 초안 생성·조회·저장·게시에는 대표 관리자의 상품 관리 권한이 필요합니다.',
      actions: [],
      faq: [],
      tour: null,
    };
  }
  const help =
    topic ?? (title ? { title, summary: metadata?.summary ?? '', faq: [], tour: null } : null);
  if (!help) return null;
  return {
    ...help,
    actions: metadata?.actions ?? help.tour?.steps.map(({ title }) => title) ?? [],
    result: metadata?.result,
    faq: metadata?.faq ? [...metadata.faq, ...help.faq] : help.faq,
  };
}
