import { ApiError } from '@cf/api-client';
import { accessDeniedOf, type AccessDenied } from '@/lib/api-errors';
import { flattenTree, type CategoryRow } from '@/lib/category/tree';
import { CATEGORIES_PATH, type CategoryTree } from '@/lib/category/types';
import { isLongId } from '@/lib/product/query';
import { productDraftPath, type DraftImageType } from './form';

// AI 상품 초안 상세(#360 · BE #359) — `GET /api/v1/admin/product-drafts/{draftId}` 응답과 화면 판정.
// 화면에는 운영자 문구(상태 `name` · `description`, 부족한 입력 `name`)만 보인다 — 초안 · 회원 아이디는 보이지 않는다(#305).

export type CodeNameDescription = { code: string; name: string; description: string };

export type DraftStatusCode =
  'REQUESTED' | 'GENERATING' | 'READY' | 'FAILED' | 'APPLIED' | 'REJECTED' | 'EXPIRED';

export type ProductDraftFacts = {
  nameHint: string | null;
  categoryId: string | null;
  materials: string[];
  careNotes: string[];
  measurementsNote: string | null;
  origin: string | null;
  certifications: string[];
  tone: string | null;
  mustInclude: string[];
  mustAvoid: string[];
};

/** 경고 — `index` 는 `MUST_INCLUDE_MISSING` 이면 `facts.mustInclude`, `MUST_AVOID_USED` 면 `facts.mustAvoid` 의 순번이다 */
export type DraftWarning = CodeNameDescription & { index: number };

/** `READY` 의 생성 결과(BE #359 B2b). 서버가 정제한 제안이다 — 화면은 평문(텍스트 노드)으로만 그린다 */
export type ProductDraftResult = {
  suggestion: {
    name: string | null;
    description: string | null;
    searchTags: string[];
    seoTitle: string | null;
    seoDescription: string | null;
    /** `index` 는 `images` 의 순번 */
    imageAlts: { index: number; altText: string }[];
  };
  /** AI 가 확정하지 않은 사실 — 운영자가 확인해야 한다 */
  unconfirmedFacts: CodeNameDescription[];
  warnings: DraftWarning[];
};

export type ProductDraft = {
  draftId: string;
  status: CodeNameDescription;
  facts: ProductDraftFacts;
  images: {
    url: string;
    imageType: DraftImageType | string;
    width: number | null;
    height: number | null;
  }[];
  missingRequiredInputs: CodeNameDescription[];
  requestedByMemberId: string;
  requestedAt: string;
  expiresAt: string;
  rejectedAt: string | null;
  /** `READY` 일 때만 있다 */
  result: ProductDraftResult | null;
  /** `FAILED` 일 때만 있는 운영자 안내 */
  failureNotice: string | null;
  /** 지금 AI 생성 회차(0 = 시작 전, 첫 생성 포함 최대 3) — 다시 만들 때 본문 `generationNo` 로 보낸다(BE #359 B3) */
  generationNo: number;
  /** 지금 "다시 만들기" 를 할 수 있는가(검토 대기 · 다시 만들 수 있는 실패이고 남은 회차가 있고 보관 기간 안) */
  regenerationAvailable: boolean;
  /**
   * 적용한 상품 아이디 — `APPLIED` 일 때만 있다(BE #359 C2 · #797, 응답 계약 `appliedProductId`).
   * 새로 만든 상품이거나 덮어쓴 기존 상품이다 — 응답만으로 어느 쪽인지 모른다.
   */
  appliedProductId: string | null;
};

/** 첫 생성을 포함한 회차 상한(BE 재생성 문단 — 3회차까지) */
export const GENERATION_MAX = 3;

/** 끝난 상태 — 거절할 수 없다(BE `ProductDraftStatus.isOpen` 의 반대) */
const CLOSED: ReadonlySet<string> = new Set(['APPLIED', 'REJECTED', 'EXPIRED']);
export const canReject = (status: CodeNameDescription) => !CLOSED.has(status.code);

/** 생성을 시작할 수 있다 — 서버는 `REQUESTED` 에서만 시작한다(`GENERATING` 은 그대로 200 이라 버튼을 두지 않는다) */
export const canGenerate = (status: CodeNameDescription) => status.code === 'REQUESTED';
/** 생성 작업 결과를 가져와 반영할 수 있다 — 서버는 기한이 남은 `GENERATING` 만 반영한다 */
export const canRefreshResult = (status: CodeNameDescription) => status.code === 'GENERATING';

/** 검토 대기만 상품으로 적용된다(BE C2 — 그 밖은 409 `060`) */
export const canApply = (status: CodeNameDescription) => status.code === 'READY';
/** 다시 만들기 — 검토 대기 · 실패이고 서버가 지금 가능하다고 알린 때만 */
export const canRegenerate = (draft: Pick<ProductDraft, 'status' | 'regenerationAvailable'>) =>
  (draft.status.code === 'READY' || draft.status.code === 'FAILED') && draft.regenerationAvailable;

/** 검토 대기 · 실패 초안의 회차 안내. 아직 만들지 않았으면 null */
export function generationLine(
  draft: Pick<ProductDraft, 'status' | 'generationNo' | 'regenerationAvailable'>,
): string | null {
  if (draft.status.code !== 'READY' && draft.status.code !== 'FAILED') return null;
  if (draft.generationNo < 1) return null;
  const count = `${draft.generationNo} / ${GENERATION_MAX}회 만들었습니다.`;
  return draft.regenerationAvailable ? count : `${count} 지금은 다시 만들 수 없습니다.`;
}

/** 다시 만들기 확인 문구 — 화면의 지금 회차 다음(n+1)이 몇 회차가 되는지 알린다 */
export const regenerateConfirmText = (generationNo: number) =>
  `같은 입력으로 AI 가 다시 만듭니다. 지금 제안은 사라지고 ${generationNo + 1} / ${GENERATION_MAX}회차가 됩니다. 상품에는 영향이 없습니다.`;

/** 적용한 상품(새로 만든 상품 또는 덮어쓴 기존 상품) 상세 주소. 아직 적용하지 않았으면 null */
export const appliedProductHref = (draft: Pick<ProductDraft, 'appliedProductId'>) =>
  draft.appliedProductId === null
    ? null
    : `/products/${encodeURIComponent(draft.appliedProductId)}`;

/** 상태별 화면 덧붙임 */
export function statusNote(status: CodeNameDescription): string | null {
  switch (status.code) {
    case 'REQUESTED':
      return '아직 생성을 시작하지 않았습니다. "생성 시작" 을 누르면 AI 가 입력한 사실과 사진으로 초안을 만듭니다. 그동안 상품은 상품 등록 화면에서 직접 등록할 수 있습니다.';
    case 'GENERATING':
      return 'AI 가 초안을 만들고 있습니다. 다른 화면에 다녀와도 됩니다. "결과 확인" 을 누르면 끝난 결과를 가져옵니다.';
    case 'READY':
      return '아래 제안을 검토한 뒤 "상품으로 등록하기" 로 새 상품을 만들거나 "기존 상품에 적용하기" 로 이미 있는 상품의 국문 문구를 바꿉니다. 적용하기 전에는 상품이 생기거나 바뀌지 않습니다. 확인이 필요한 사실은 직접 확인한 값만 쓰세요.';
    case 'FAILED':
      return '"다시 만들기" 가 보이면 같은 입력으로 다시 만들 수 있습니다. 보이지 않으면 새 초안을 요청하거나 상품을 직접 등록해 주세요.';
    case 'APPLIED':
      // 새 상품을 만들었거나 기존 상품 문구를 덮어썼다 — 응답만으로는 어느 쪽인지 모른다
      return '이 초안을 상품에 적용했습니다.';
    default:
      return null;
  }
}

/** 경고가 가리키는 운영자 입력 표현. 순번이 범위 밖이면 null */
export function warningPhrase(warning: DraftWarning, facts: ProductDraftFacts): string | null {
  const list =
    warning.code === 'MUST_INCLUDE_MISSING'
      ? facts.mustInclude
      : warning.code === 'MUST_AVOID_USED'
        ? facts.mustAvoid
        : [];
  return list[warning.index] ?? null;
}

export type ProductDraftLoad =
  | { kind: 'ok'; draft: ProductDraft }
  | { kind: 'notFound' }
  | { kind: 'denied'; denied: AccessDenied }
  | { kind: 'failed' };

/** 형식이 틀린 주소(양수 아님 `127` · 타입 불일치 `198`)도 없는 초안으로 본다 */
const INVALID_PATH_CODES = new Set(['PRODUCT_DRAFT_127', 'PRODUCT_198']);

export async function loadProductDraft(
  draftId: string,
  load: <T>(path: string) => Promise<T>,
): Promise<ProductDraftLoad> {
  if (!isLongId(draftId)) return { kind: 'notFound' };
  try {
    return { kind: 'ok', draft: await load<ProductDraft>(productDraftPath(draftId)) };
  } catch (cause) {
    const denied = accessDeniedOf(cause);
    if (denied) return { kind: 'denied', denied };
    if (cause instanceof ApiError) {
      if (cause.kind === 'notFound') return { kind: 'notFound' };
      if (cause.code !== null && INVALID_PATH_CODES.has(cause.code)) return { kind: 'notFound' };
    }
    return { kind: 'failed' };
  }
}

const dateTime = new Intl.DateTimeFormat('ko-KR', {
  dateStyle: 'medium',
  timeStyle: 'short',
  timeZone: 'Asia/Seoul',
});

/** 시각(UTC ISO) → 한국 시각. 없거나 읽을 수 없으면 대시 */
export function formatDraftTime(value: string | null): string {
  if (value === null) return '—';
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? '—' : dateTime.format(date);
}

/** 사실 칸 이름(입력한 값만 보인다) */
export const FACT_LABELS = {
  nameHint: '상품명 후보',
  categoryId: '카테고리',
  materials: '소재',
  careNotes: '세탁 · 관리 방법',
  measurementsNote: '치수 메모',
  origin: '원산지',
  certifications: '인증',
  tone: '문구 분위기',
  mustInclude: '꼭 넣을 표현',
  mustAvoid: '쓰지 않을 표현',
} as const satisfies Record<keyof ProductDraftFacts, string>;

export const CATEGORY_UNKNOWN = '고른 카테고리 (이름을 불러오지 못했습니다)';
export const CATEGORY_MISSING = '삭제됐거나 찾을 수 없는 카테고리';

/** 사실의 카테고리 → 경로 이름. 고르지 않았으면 null. 아이디 원문은 보이지 않는다(#305) */
export function categoryLabel(
  categoryId: string | null,
  rows: readonly CategoryRow[] | null,
): string | null {
  if (categoryId === null) return null;
  if (rows === null) return CATEGORY_UNKNOWN;
  const row = rows.find((item) => item.node.categoryId === categoryId);
  return row ? row.path.join(' > ') : CATEGORY_MISSING;
}

/** 카테고리 이름 — 트리를 못 읽어도 화면은 보인다(곁가지). 카테고리를 고르지 않았으면 null */
export async function loadDraftCategoryName(
  facts: Pick<ProductDraftFacts, 'categoryId'>,
  load: <T>(path: string) => Promise<T>,
): Promise<string | null> {
  if (facts.categoryId === null) return null;
  const rows = await load<CategoryTree>(CATEGORIES_PATH).then(
    (tree) => flattenTree(tree.categories),
    () => null,
  );
  return categoryLabel(facts.categoryId, rows);
}

/** 운영자가 입력한 사실 — 입력한 칸만 `[칸 이름, 평문 값]` 으로(상세 · 적용 검토 화면 공용) */
export function filledFacts(
  facts: ProductDraftFacts,
  categoryName: string | null,
): [label: string, value: string][] {
  const text = (value: string | null) => (value === null || value === '' ? null : value);
  const list = (items: string[]) => (items.length === 0 ? null : items.join(', '));
  const rows: [string, string | null][] = [
    [FACT_LABELS.nameHint, text(facts.nameHint)],
    [FACT_LABELS.categoryId, categoryName],
    [FACT_LABELS.materials, list(facts.materials)],
    [FACT_LABELS.careNotes, list(facts.careNotes)],
    [FACT_LABELS.measurementsNote, text(facts.measurementsNote)],
    [FACT_LABELS.origin, text(facts.origin)],
    [FACT_LABELS.certifications, list(facts.certifications)],
    [FACT_LABELS.tone, text(facts.tone)],
    [FACT_LABELS.mustInclude, list(facts.mustInclude)],
    [FACT_LABELS.mustAvoid, list(facts.mustAvoid)],
  ];
  return rows.flatMap(([label, value]) => (value === null ? [] : [[label, value]]));
}

/** 검색 태그 · 검색 노출 제목 · 설명 옆에 붙이는 문구 — 상품 등록 본문에 이 칸들이 없어 저장되지 않는다 */
export const REFERENCE_ONLY = '상품에 저장되지 않는 참고 정보입니다';
