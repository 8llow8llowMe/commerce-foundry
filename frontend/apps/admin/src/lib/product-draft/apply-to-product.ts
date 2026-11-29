import type { FormErrors } from '@/lib/api-errors';
import type { AdminProductDetail } from '@/lib/product/detail';
import {
  headerRequest,
  updatedProductHref,
  type ProductHeaderUpdateResponse,
} from '@/lib/product/update';
import { addError } from '@/lib/product/form-text';
import { allConfirmed, CONFIRM_REQUIRED, unconfirmedFactsOf, type ApplyDraft } from './apply';
import type { ApplyToProductFailure } from './errors';
import { productDraftHref, productDraftPath } from './form';

// AI 상품 초안을 기존 상품에 적용(#360 PR2 · BE #797) — 상품 고르기 → 검토 → 확인 흐름의 상태 · 본문 · 비교.
// 계약 정본은 `backend/docs/api-design-guide.md` §2-14 "기존 상품 적용 (#797)" 과 BE `ProductDraftApplyToProductRequest` 다.
// 국문 상품명 · 요약 · 상세 설명만 덮어쓴다. 처음 값은 지금 상품 값이고, AI 제안은 "제안 쓰기" 로만 들어간다(값이 있으면 확인을 받는다).
// 운영자가 바꾼 칸만 운영자 값으로 지키고, 손대지 않은 칸은 언제나 지금 대상 상품 값을 따른다(`ApplyToProductState`).

export const applyToProductPath = (draftId: string) =>
  `${productDraftPath(draftId)}/apply-to-product`;
/** 상품 고르기 화면 — `ProductPicker` 가 `{이 주소}/{productId}` 로 보낸다 */
export const applyToProductHref = (draftId: string) =>
  `${productDraftHref(draftId)}/apply-to-product`;

/** 적용 대상 상품 — 클라이언트로 넘기는 칸만(만든 회원 아이디 같은 값은 싣지 않는다, #305) */
export type ApplyTarget = {
  productId: string;
  /** 운영자가 보고 있던 상품 버전 — 본문에 그대로 싣는다. 다르면 409 `PRODUCT_010` */
  version: number;
  name: string;
  summary: string | null;
  descriptionHtml: string | null;
};

/** 상세 → 대상. 수정 기준 버전이 없으면(이관 · 시드 데이터) 적용할 수 없어 null */
export function toApplyTarget(product: AdminProductDetail): ApplyTarget | null {
  if (product.version === null) return null;
  return {
    productId: product.productId,
    version: product.version,
    name: product.name,
    summary: product.summary,
    descriptionHtml: product.descriptionHtml,
  };
}

/** 흐름 컴포넌트의 React key — 회차나 고른 상품이 바뀌면 새로 마운트해 옛 입력 · 확인을 섞지 않는다 */
export const applyToProductFlowKey = (
  draft: Pick<ApplyDraft, 'draftId' | 'generationNo'>,
  productId: string,
) => `${draft.draftId}:${draft.generationNo}:${productId}`;

export type ApplyToProductStep = 'review' | 'confirm';

/** 실제 순서라 번호를 붙여 보인다. 상품 고르기는 앞 화면(`ProductPicker`)이다 */
export const APPLY_TO_PRODUCT_STEPS: readonly {
  step: ApplyToProductStep | 'pick';
  title: string;
}[] = [
  { step: 'pick', title: '상품 고르기' },
  { step: 'review', title: '검토' },
  { step: 'confirm', title: '확인' },
];

/** 덮어쓸 세 칸(국문) */
export type ApplyTextForm = { name: string; summary: string; descriptionHtml: string };
export type ApplyTextField = keyof ApplyTextForm;
export const APPLY_TEXT_FIELDS: readonly ApplyTextField[] = ['name', 'summary', 'descriptionHtml'];

/**
 * 이 화면의 상태. **운영자가 바꾼 칸(`edited`)만** 운영자 값으로 들고, 손대지 않은 칸은 들지 않는다 —
 * 화면 · 본문의 그 칸은 언제나 **지금 대상 상품 값**(`textFormFor`)이다. 그래서 대상이 바뀌면(409 뒤 다시 읽기 · `router.refresh` · 저장한 입력 복원)
 * 손대지 않은 칸은 새 상품 값을 따르고, 운영자가 바꾼 칸만 지킨다("운영자 입력 우선" 의 정의). 손대지 않은 칸의 옛 값으로 다른 사람의 수정을 되돌리지 않는다.
 */
export type ApplyToProductState = {
  step: ApplyToProductStep;
  /** 운영자가 바꾼 칸과 그 값 — 직접 입력 · "제안 쓰기" 모두. 원래 값으로 되돌려 써도 바꾼 칸이다 */
  edited: Partial<ApplyTextForm>;
  /**
   * 바꾼 칸마다 운영자가 처음 고친 때(복원한 칸은 이 화면을 연 때)의 상품 값 — 메모리에만 둔다(저장하지 않는다).
   * 대상의 그 칸이 이 값과 달라졌으면 "다른 곳에서도 바뀐 칸" 이다(`changedElsewhere`).
   */
  baseline: Partial<ApplyTextForm>;
  /** 운영자가 "직접 확인했습니다" 를 누른 `unconfirmedFacts` 의 코드 */
  confirmed: string[];
};

/** 저장소에 남기는 부분 — 상품 값(`baseline`)은 담지 않는다 */
export type ApplyToProductSaved = Pick<ApplyToProductState, 'step' | 'edited' | 'confirmed'>;

/** 지금 상품 값 → 폼. 상세 설명은 서버가 저장한 원문 그대로다(textarea 에만 넣고 렌더링하지 않는다) */
export const textFormOf = (target: ApplyTarget): ApplyTextForm => ({
  name: target.name,
  summary: target.summary ?? '',
  descriptionHtml: target.descriptionHtml ?? '',
});

/** 화면 · 본문의 세 칸 — 바꾼 칸은 운영자 값, 손대지 않은 칸은 지금 대상 상품 값 */
export const textFormFor = (
  target: ApplyTarget,
  state: Pick<ApplyToProductState, 'edited'>,
): ApplyTextForm => ({ ...textFormOf(target), ...state.edited });

/**
 * 처음 상태 — **지금 상품 값**에서 시작한다. AI 제안은 넣지 않는다.
 * 저장한 입력(`saved`)을 이어 받으면 그 바꾼 칸의 기준값은 지금(이 화면을 연 때) 상품 값이다 — 저장 전 기준값은 담지 않았으므로 모른다.
 */
export function initialApplyToProductState(
  target: ApplyTarget,
  saved: ApplyToProductSaved | null = null,
): ApplyToProductState {
  if (saved === null) return { step: 'review', edited: {}, baseline: {}, confirmed: [] };
  const now = textFormOf(target);
  const baseline: Partial<ApplyTextForm> = {};
  for (const field of APPLY_TEXT_FIELDS) {
    if (saved.edited[field] !== undefined) baseline[field] = now[field];
  }
  return { ...saved, baseline };
}

/**
 * 운영자가 칸을 바꿨다 → 그 칸을 "바꾼 칸" 으로 둔다. 처음 고치는 칸이면 지금 대상 값을 기준값으로 남긴다
 * (이미 바꾼 칸은 기준값을 그대로 둔다 — 다른 곳에서 바뀐 것을 계속 알린다).
 */
export function editText(
  state: ApplyToProductState,
  target: ApplyTarget,
  patch: Partial<ApplyTextForm>,
): ApplyToProductState {
  const now = textFormOf(target);
  const edited = { ...state.edited };
  const baseline = { ...state.baseline };
  for (const field of APPLY_TEXT_FIELDS) {
    const value = patch[field];
    if (value === undefined) continue;
    edited[field] = value;
    if (baseline[field] === undefined) baseline[field] = now[field];
  }
  return { ...state, edited, baseline };
}

/**
 * 운영자가 바꾼 칸인데 그사이 상품 쪽에서도 그 칸이 바뀐 칸 — 확인 단계 비교 행에 "다른 곳에서도 바뀐 칸입니다" 를 붙인다.
 * 운영자 값이 지금 상품 값과 같으면(같게 고쳤으면) 덮어쓸 것이 없어 알리지 않는다.
 */
export function changedElsewhere(
  target: ApplyTarget,
  state: Pick<ApplyToProductState, 'edited' | 'baseline'>,
): ApplyTextField[] {
  const now = textFormOf(target);
  return APPLY_TEXT_FIELDS.filter((field) => {
    const mine = state.edited[field];
    const base = state.baseline[field];
    return mine !== undefined && base !== undefined && now[field] !== base && mine !== now[field];
  });
}

/**
 * 쓸 대상 — 409 뒤 다시 읽은 대상(`reloaded`)과 서버 페이지가 그린 대상(`loaded`, `router.refresh` 로 바뀔 수 있다) 중 **새 버전**.
 * 버전이 같으면 다시 읽은 쪽이다(같은 버전은 같은 값이다).
 */
export const pickTarget = (loaded: ApplyTarget, reloaded: ApplyTarget | null): ApplyTarget =>
  reloaded !== null && reloaded.version >= loaded.version ? reloaded : loaded;

// ---------- 본문 ----------

/** `POST .../{draftId}/apply-to-product` 본문. 이미지 · 대체 텍스트 · 판매 상태 · 노출 칸은 없다 */
export type ProductDraftApplyToProductBody = {
  productId: string;
  version: number;
  name: string;
  /** 비우면 null — 서버도 빈 요약을 지운다 */
  summary: string | null;
  descriptionHtml: string | null;
  confirmedFacts: string[];
};

export type BuildApplyToProduct =
  { ok: true; body: ProductDraftApplyToProductBody } | { ok: false; errors: FormErrors };

/**
 * 상태 → 본문. 칸 규칙은 상품 기본 정보 수정과 같아(서버도 같은 검증) `headerRequest` 를 그대로 쓴다 —
 * 판매 상태 · 노출은 그 함수의 필수 인자일 뿐 본문에 싣지 않는다(서버가 상품의 지금 값을 그대로 둔다).
 * 같은 상태 · 같은 대상은 늘 같은 본문이다 — 서버가 본문 hash 로 멱등을 판정하므로 같은 본문 재시도는 상품을 다시 바꾸지 않는다.
 * 손대지 않은 칸은 대상 상품 값이라(`textFormFor`) 대상이 바뀌면 본문도 바뀐다.
 * `confirmedFacts` 는 `unconfirmedFacts` 전부다(모두 확인해야 넘어가므로 체크 순서와 상관없다).
 */
export function applyToProductBody(
  draft: ApplyDraft,
  target: ApplyTarget,
  state: Pick<ApplyToProductState, 'edited' | 'confirmed'>,
): BuildApplyToProduct {
  const errors: FormErrors = {};
  if (!allConfirmed(draft, state.confirmed)) addError(errors, 'confirmed', CONFIRM_REQUIRED);
  const built = headerRequest(
    { ...textFormFor(target, state), saleStatus: 'ON_SALE', visible: true },
    target.version,
  );
  if (!built.ok) Object.assign(errors, built.errors);
  if (!built.ok || Object.keys(errors).length > 0) return { ok: false, errors };
  return {
    ok: true,
    body: {
      productId: target.productId,
      version: target.version,
      name: built.request.name,
      summary: built.request.summary,
      descriptionHtml: built.request.descriptionHtml,
      confirmedFacts: unconfirmedFactsOf(draft).map((fact) => fact.code),
    },
  };
}

/** 결과 모름 판정용 본문 문자열. 본문을 만들 수 없으면 null */
export const applyToProductBodyKey = (built: BuildApplyToProduct): string | null =>
  built.ok ? JSON.stringify(built.body) : null;

// ---------- 확인 단계 비교 ----------

export type CompareRow = {
  field: ApplyTextField;
  label: string;
  before: string;
  after: string;
  /** false 면 화면에 "그대로" */
  changed: boolean;
  /** 바뀌지만 앞뒤 공백만 다르다 — "앞뒤 공백 정리" 를 붙인다(손대지 않은 칸도 본문은 앞뒤 공백을 뺀다) */
  trimmedOnly: boolean;
  /** 운영자가 바꾼 칸인데 상품 쪽에서도 바뀌었다 — "다른 곳에서도 바뀐 칸입니다" 를 붙인다 */
  changedElsewhere: boolean;
};

/**
 * 칸별 지금 값 → 바뀔 값. 비교는 서버로 보낼 본문 기준이다(상품명 · 요약은 앞뒤 공백을 뺀 값, 빈 요약 · 설명은 지움).
 * 상세 설명은 저장할 때 서버가 다시 정제하므로 실제 저장 값은 조금 다를 수 있다.
 * `elsewhere` 는 `changedElsewhere` 결과 — 그 칸 행에 표시를 붙인다.
 */
export function compareRows(
  target: ApplyTarget,
  body: ProductDraftApplyToProductBody,
  elsewhere: readonly ApplyTextField[] = [],
): CompareRow[] {
  const row = (field: ApplyTextField, label: string, before: string, after: string) => {
    const changed = before !== after;
    return {
      field,
      label,
      before,
      after,
      changed,
      trimmedOnly: changed && before.trim() === after.trim(),
      changedElsewhere: elsewhere.includes(field),
    } satisfies CompareRow;
  };
  return [
    row('name', '상품명', target.name, body.name),
    row('summary', '요약', target.summary ?? '', body.summary ?? ''),
    row('descriptionHtml', '상세 설명', target.descriptionHtml ?? '', body.descriptionHtml ?? ''),
  ];
}

/** 비교 행 보조 표시 문구 */
export const TRIMMED_ONLY = '앞뒤 공백 정리';
export const CHANGED_ELSEWHERE = '다른 곳에서도 바뀐 칸입니다';

/** 바뀌는 칸이 하나도 없을 때의 안내 — 막지는 않는다(초안만 적용됨이 된다) */
export const NOTHING_CHANGES =
  '바뀌는 칸이 없습니다. 적용하면 상품 문구는 그대로이고 초안만 적용됨으로 바뀝니다.';

/** 이 적용이 바꾸지 않는 것 — 운영자 언어로(서버 계약의 "바꾸지 않는 것") */
export const UNCHANGED_ITEMS: readonly string[] = [
  '판매 상태',
  '스토어 노출',
  '영문 상품명 · 요약 · 상세 설명',
  '가격',
  '재고 수량',
  '옵션 · SKU',
  '카테고리',
  '맞춤 제작 설정',
  '예약 판매 설정',
  '이미지',
];

/** 이미지 대체 텍스트 안내 — AI 제안은 초안 사진 순서라 기존 이미지와 짝이 맞는다는 보장이 없어 옮기지 않는다 */
export const ALT_TEXT_NOTE =
  '이미지 대체 텍스트도 바꾸지 않습니다. 대체 텍스트는 상품의 이미지 수정 화면에서 고쳐 주세요.';

// ---------- 화면 판정 ----------

/**
 * 확인 단계 문구. `danger` 는 실패 · 충돌 · 결과 모름(`role="alert"` · 위험 색), `info` 는 다시 읽기 성공 같은 안내(`role="status"` · 중립 색)다.
 */
export type ApplyToProductMessage = { tone: 'danger' | 'info'; text: string };
export const dangerMessages = (texts: readonly string[]): ApplyToProductMessage[] =>
  texts.map((text) => ({ tone: 'danger', text }));
export const infoMessage = (text: string): ApplyToProductMessage[] => [{ tone: 'info', text }];

/**
 * 흐름 컴포넌트가 매 렌더 계산하는 화면 상태(순수 함수 — 시험으로 고정한다).
 * - `form` — 화면 칸 값(바꾼 칸은 운영자 값, 나머지는 지금 대상 값)
 * - `step` — 확인 단계인데 본문을 만들 수 없으면(예: 복원한 값이 검증에 걸림) 검토 단계를 그린다
 * - `uncertain` — 결과 모름 뒤 본문이 그때와 같다. 본문이 바뀌면(대상 버전이 바뀌는 등) 풀린다
 * - `locked` — 적용 중 · 결과 모름이면 "이전" · "다른 상품 고르기" 를 막는다
 */
export function applyToProductView(input: {
  draft: ApplyDraft;
  target: ApplyTarget;
  state: ApplyToProductState;
  uncertainKey: string | null;
  saving: boolean;
}) {
  const { draft, target, state, uncertainKey, saving } = input;
  const built = applyToProductBody(draft, target, state);
  const step: ApplyToProductStep = state.step === 'confirm' && !built.ok ? 'review' : state.step;
  const rows = built.ok ? compareRows(target, built.body, changedElsewhere(target, state)) : null;
  const uncertain = uncertainKey !== null && uncertainKey === applyToProductBodyKey(built);
  return {
    built,
    form: textFormFor(target, state),
    step,
    rows,
    uncertain,
    locked: saving || uncertain,
  };
}

/** 단계를 옮길 때 확인 단계 문구 — 결과 모름이 아니면 비운다(검토로 가도 옛 충돌 · 실패 문구가 남지 않게) */
export const messagesAfterMove = (
  messages: ApplyToProductMessage[],
  uncertain: boolean,
): ApplyToProductMessage[] => (uncertain ? messages : []);

// ---------- 결과 처리 ----------

/** 적용 실패 뒤 화면 상태 — 흐름 컴포넌트는 이 값을 그대로 상태에 옮긴다 */
export type ApplyToProductOutcome = {
  step: ApplyToProductStep;
  /** 검토 단계 칸 오류(`confirmed` · `name` · `summary` · `descriptionHtml`, 그 단계에서 났으면 `form`) */
  reviewErrors: FormErrors;
  /** 확인 단계 문구 */
  messages: string[];
  /** 적용됐는지 모른다 — 같은 본문으로만 다시 적용한다 */
  uncertain: boolean;
  /** 더 적용할 수 없다 — 초안(`draft`)이 끝났거나 상품(`product`)이 없다 */
  gone: 'draft' | 'product' | null;
  /** 보존한 입력을 지운다 */
  clearStorage: boolean;
  /** 초안 화면을 다시 읽는다(`router.refresh`) */
  refresh: boolean;
  /** 상품 상세를 다시 읽어 버전 · 비교를 새로 고친다(입력은 지킨다) */
  reload: boolean;
};

/** 적용 실패(`applyToProductFailure`) → 화면 상태 */
export function applyToProductOutcome(
  failure: Extract<ApplyToProductFailure, { kind: 'errors' }>,
): ApplyToProductOutcome {
  const review: FormErrors = {};
  for (const [key, messages] of Object.entries(failure.errors)) {
    if (key !== 'form') review[key] = messages;
  }
  const messages = failure.errors.form ?? [];
  if (messages.length > 0 && failure.step === 'review') review.form = messages;
  return {
    step: failure.step,
    reviewErrors: review,
    messages,
    uncertain: failure.uncertain,
    gone: failure.gone,
    clearStorage: failure.gone !== null,
    refresh: failure.refresh,
    reload: failure.reload,
  };
}

/** 적용 성공 — 보존한 입력을 지우고 그 상품 상세로 옮긴다(상세 설명을 정리해 저장했으면 상세가 한 번 알린다) */
export function afterAppliedToProduct(
  saved: ProductHeaderUpdateResponse,
  deps: { clear: () => void; replace: (href: string) => void },
) {
  deps.clear();
  deps.replace(updatedProductHref(saved));
}
