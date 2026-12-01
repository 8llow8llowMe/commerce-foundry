import { formatMoney } from '@cf/api-client';
import type { FormErrors } from '@/lib/api-errors';
import {
  ALT_TEXT_INVALID,
  ALT_TEXT_MAX,
  emptyProductForm,
  productRequest,
  SALE_STATUS_LABELS,
  type ProductCreateForm,
  type ProductCreateRequest,
} from '@/lib/product/create';
import { addError, isPlainText } from '@/lib/product/form-text';
import type { CodeNameDescription, ProductDraft } from './detail';
import type { ApplyFailure } from './errors';
import { productDraftHref, productDraftPath } from './form';

// AI 상품 초안 적용(#360 PR1 · BE #359 C2) — 검토 → 상품 정보 → 확인 흐름의 상태 · 본문 · 요약.
// 계약 정본은 `backend/docs/api-design-guide.md` §2-14 "상품 적용(C2)" 와 BE `ProductDraftApplyRequest` 다.
// 운영자가 입력한 값이 우선이다 — AI 제안은 운영자가 "제안 쓰기" 를 눌러야 들어가고, 값이 있으면 확인 없이 덮어쓰지 않는다.

export const applyPath = (draftId: string) => `${productDraftPath(draftId)}/apply`;
export const applyHref = (draftId: string) => `${productDraftHref(draftId)}/apply`;

/** 적용 화면이 쓰는 초안 필드만 — 클라이언트 컴포넌트로 넘기므로 만든 회원 아이디 같은 값은 싣지 않는다(#305) */
export type ApplyDraft = Pick<
  ProductDraft,
  'draftId' | 'status' | 'facts' | 'images' | 'missingRequiredInputs' | 'result' | 'generationNo'
>;

export const toApplyDraft = (draft: ProductDraft): ApplyDraft => ({
  draftId: draft.draftId,
  status: draft.status,
  facts: draft.facts,
  images: draft.images,
  missingRequiredInputs: draft.missingRequiredInputs,
  result: draft.result,
  generationNo: draft.generationNo,
});

/**
 * 흐름 컴포넌트의 React key — 다른 탭에서 다시 만들어 회차가 바뀐 뒤 화면을 다시 읽으면(`router.refresh`) 흐름을 새로 마운트한다.
 * 옛 회차에서 넣은 입력 · 확인 · 오류를 새 회차 제안에 섞지 않는다(가격 · 옵션 입력도 버리고 새로 시작한다).
 */
export const applyFlowKey = (draft: Pick<ApplyDraft, 'draftId' | 'generationNo'>) =>
  `${draft.draftId}:${draft.generationNo}`;

export type ApplyStep = 'review' | 'product' | 'confirm';

/** 실제 순서라 번호를 붙여 보인다 */
export const APPLY_STEPS: readonly { step: ApplyStep; title: string }[] = [
  { step: 'review', title: '검토' },
  { step: 'product', title: '상품 정보' },
  { step: 'confirm', title: '확인' },
];

export type ApplyState = {
  step: ApplyStep;
  form: ProductCreateForm;
  /** 초안 사진과 같은 순서 · 개수. 빈 칸은 보내지 않는다(null) */
  altTexts: string[];
  /** 운영자가 "확인했습니다" 를 누른 `unconfirmedFacts` 의 코드 */
  confirmed: string[];
};

/**
 * 처음 상품 값. 상품명은 운영자가 넣은 상품명 후보(`nameHint`), 카테고리는 운영자가 고른 값이다.
 * **AI 제안(상품명 · 설명 · 대체 텍스트)은 넣지 않는다** — 운영자가 "제안 쓰기" 를 눌러야 들어간다.
 */
export function initialApplyState(draft: ApplyDraft): ApplyState {
  return {
    step: 'review',
    form: {
      ...emptyProductForm(),
      name: draft.facts.nameHint ?? '',
      categoryId: draft.facts.categoryId ?? '',
    },
    altTexts: draft.images.map(() => ''),
    confirmed: [],
  };
}

// ---------- 제안 쓰기 ----------

export type SuggestionWrite = 'write' | 'confirm' | 'same';

/**
 * "제안 쓰기" 를 눌렀을 때 — 빈 칸이면 바로 넣고(`write`), 이미 같은 값이면 할 일이 없고(`same`),
 * 다른 값이 있으면 운영자 확인을 받는다(`confirm`). 확인 없이 덮어쓰지 않는다.
 */
export function suggestionWrite(current: string, suggested: string): SuggestionWrite {
  const now = current.trim();
  if (now === '') return 'write';
  return now === suggested.trim() ? 'same' : 'confirm';
}

/**
 * "제안 쓰기" 클릭이 할 일 — 빈 칸은 바로 쓰고(`write`), 값이 있는 칸은 확인 상자를 연다(`ask`, **칸에 쓰지 않는다**),
 * 같은 값이면 아무것도 하지 않는다(`none`). 확인 없이 덮어쓰지 않는다는 규칙의 배선이다.
 */
export function suggestionClick(mode: SuggestionWrite): 'write' | 'ask' | 'none' {
  switch (mode) {
    case 'write':
      return 'write';
    case 'confirm':
      return 'ask';
    default:
      return 'none';
  }
}

const ESCAPES: Record<string, string> = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' };

/**
 * AI 제안 설명(평문 — BE 가 꺾쇠 · 링크를 거른다)을 상세 설명 HTML 로. 빈 줄(공백만 있는 줄 포함)은 문단(`<p>`), 한 줄 바꿈은 `<br>` 이고
 * 글자는 이스케이프한다. 저장할 때 서버가 허용 목록으로 다시 정제한다.
 */
export function descriptionHtmlOf(text: string): string {
  return text
    .replace(/\r\n?/g, '\n')
    .split(/\n\s*\n/)
    .map((paragraph) => paragraph.trim())
    .filter((paragraph) => paragraph !== '')
    .map((paragraph) => {
      const escaped = paragraph.replace(/[&<>"]/g, (char) => ESCAPES[char] ?? char);
      return `<p>${escaped.replace(/\n/g, '<br>')}</p>`;
    })
    .join('\n');
}

/** 사진 순번의 AI 대체 텍스트 제안. 없으면 null */
export const suggestedAltText = (draft: ApplyDraft, index: number): string | null =>
  draft.result?.suggestion.imageAlts.find((alt) => alt.index === index)?.altText || null;

// ---------- 검토 단계 ----------

export const CONFIRM_REQUIRED = '확인이 필요한 사실을 모두 확인해야 다음 단계로 갈 수 있습니다.';

export const unconfirmedFactsOf = (draft: ApplyDraft): CodeNameDescription[] =>
  draft.result?.unconfirmedFacts ?? [];

/** 확인이 필요한 사실을 모두 확인했는가 — 아니면 다음 단계로 가지 못한다 */
export const allConfirmed = (draft: ApplyDraft, confirmed: readonly string[]) =>
  unconfirmedFactsOf(draft).every((fact) => confirmed.includes(fact.code));

export function toggleConfirmed(confirmed: readonly string[], code: string, checked: boolean) {
  const rest = confirmed.filter((item) => item !== code);
  return checked ? [...rest, code] : rest;
}

/**
 * 확인 칸 오류를 붙일 체크박스 — 아직 확인하지 않은 첫 사실, 모두 확인했으면(서버가 다른 사실을 요구) 마지막 사실.
 * 오류 문구가 한 번만 보이고 그 체크박스와 연결된다(`aria-describedby`). 확인할 사실이 없으면 null.
 */
export function confirmErrorTarget(
  facts: readonly Pick<CodeNameDescription, 'code'>[],
  confirmed: readonly string[],
): string | null {
  const open = facts.find((fact) => !confirmed.includes(fact.code));
  return open?.code ?? facts[facts.length - 1]?.code ?? null;
}

/** 검토 단계 칸 오류 키인가 — `confirmed` · `altTexts.{n}` · 그 단계에 붙인 폼 전체 문구가 아닌 나머지는 상품 정보 칸이다 */
export const isReviewErrorKey = (key: string) =>
  key === 'confirmed' || key === 'altTexts' || key.startsWith('altTexts.');

/** 검토 단계 오류 — 키 `confirmed`(미확인 사실) · `altTexts.{index}`(대체 텍스트) */
export function reviewErrors(
  draft: ApplyDraft,
  state: Pick<ApplyState, 'altTexts' | 'confirmed'>,
): FormErrors {
  const errors: FormErrors = {};
  if (!allConfirmed(draft, state.confirmed)) addError(errors, 'confirmed', CONFIRM_REQUIRED);
  state.altTexts.forEach((text, index) => {
    const value = text.trim();
    if (value.length > ALT_TEXT_MAX || !isPlainText(value)) {
      addError(errors, `altTexts.${index}`, ALT_TEXT_INVALID);
    }
  });
  return errors;
}

// ---------- 본문 ----------

/** `POST .../{draftId}/apply` 본문 — 검토 회차 + 상품 등록 본문(이미지 없이) + 사진별 대체 텍스트 + 확인한 사실 */
export type ProductDraftApplyBody = {
  generationNo: number;
  product: Omit<ProductCreateRequest, 'images'>;
  imageAltTexts: (string | null)[];
  confirmedFacts: string[];
};

export type BuildApply =
  | { ok: true; body: ProductDraftApplyBody }
  | { ok: false; step: 'review' | 'product'; errors: FormErrors };

/**
 * 상태 → 적용 본문. 처음 틀린 단계(검토 → 상품 정보)와 그 단계의 칸 오류를 돌려준다.
 * 이미지는 보내지 않는다(초안 사진을 서버가 붙인다 — 보내면 400 `PRODUCT_017`).
 * 같은 회차의 같은 상태는 늘 같은 본문이다. 서버가 회차와 검토 값으로 재시도를 판정한다.
 * `confirmedFacts` 는 `unconfirmedFacts` 전부다(검토 단계가 모두 확인해야 넘어가므로).
 */
export function applyBody(
  draft: ApplyDraft,
  state: Pick<ApplyState, 'form' | 'altTexts' | 'confirmed'>,
  today?: string,
): BuildApply {
  const review = reviewErrors(draft, state);
  if (Object.keys(review).length > 0) return { ok: false, step: 'review', errors: review };
  const built = productRequest(state.form, today);
  if (!built.ok) return { ok: false, step: 'product', errors: built.errors };
  const product: ProductCreateRequest = { ...built.request };
  delete product.images;
  return {
    ok: true,
    body: {
      generationNo: draft.generationNo,
      product,
      imageAltTexts: draft.images.map((_, index) => state.altTexts[index]?.trim() || null),
      confirmedFacts: unconfirmedFactsOf(draft).map((fact) => fact.code),
    },
  };
}

// ---------- 등록 결과 ----------

/** 본문을 비교할 문자열 — 결과 모름 뒤 본문이 바뀌었는지 본다. 본문을 만들 수 없으면 null */
export const applyBodyKey = (built: BuildApply): string | null =>
  built.ok ? JSON.stringify(built.body) : null;

/**
 * 결과 모름 안내를 계속 보이는가 — 결과를 몰랐던 본문과 지금 본문이 같을 때만이다.
 * 본문이 바뀌면 "같은 내용으로 다시 등록" 이 더는 같은 상품을 보장하지 않으므로 안내를 거둔다(그 전에는 지우지 않는다).
 */
export const stillUncertain = (uncertainKey: string | null, built: BuildApply) =>
  uncertainKey !== null && uncertainKey === applyBodyKey(built);

/** 등록 실패 뒤 화면 상태 — 흐름 컴포넌트는 이 값을 그대로 상태에 옮긴다 */
export type ApplyOutcome = {
  /** 보여 줄 단계 */
  step: ApplyStep;
  /** 검토 단계 칸 오류(검토 칸 키만) */
  reviewErrors: FormErrors;
  /** 상품 정보 폼 칸 오류(상품 칸 키만, 그 단계에서 났으면 폼 전체 문구 포함) */
  productErrors: FormErrors;
  /** 확인 단계 문구 */
  messages: string[];
  /** 등록됐는지 모른다 — 같은 본문으로만 다시 등록한다 */
  uncertain: boolean;
  /** 이 초안으로는 더 등록할 수 없다 */
  gone: boolean;
  /** 보존한 입력을 지운다(더 쓸 수 없다) */
  clearStorage: boolean;
  /** 화면을 다시 읽는다 */
  refresh: boolean;
};

/**
 * 적용 실패(`applyFailure`) → 화면 상태. 칸 오류는 키로 단계를 나눠 검토 칸은 검토 단계에, 상품 칸은 상품 정보 폼에 넣는다.
 * 폼 전체 문구(`form`)는 확인 단계 문구이고, 오류가 난 단계가 상품 정보 · 검토면 그 단계에도 붙인다(확인 단계 문구 칸은 그 단계에서만 보인다).
 */
export function applyOutcome(failure: Extract<ApplyFailure, { kind: 'errors' }>): ApplyOutcome {
  const review: FormErrors = {};
  const product: FormErrors = {};
  for (const [key, messages] of Object.entries(failure.errors)) {
    if (key === 'form') continue;
    if (isReviewErrorKey(key)) review[key] = messages;
    else product[key] = messages;
  }
  const messages = failure.errors.form ?? [];
  if (messages.length > 0 && failure.step === 'product') product.form = messages;
  if (messages.length > 0 && failure.step === 'review') review.form = messages;
  return {
    step: failure.step,
    reviewErrors: review,
    productErrors: product,
    messages,
    uncertain: failure.uncertain,
    gone: failure.gone,
    clearStorage: failure.gone,
    refresh: failure.refresh,
  };
}

// ---------- 확인 단계 ----------

export type ConfirmSummary = { rows: [label: string, value: string][]; publicNote: string };

/** 확인 단계 요약 — 금액은 운영자가 입력한 값을 표시만 한다(계산 없음) */
export function confirmSummary(draft: ApplyDraft, body: ProductDraftApplyBody): ConfirmSummary {
  const { product } = body;
  const alts = body.imageAltTexts.filter((text) => text !== null).length;
  const facts = unconfirmedFactsOf(draft).map((fact) => fact.name);
  return {
    rows: [
      ['상품명', product.name],
      ['판매가', formatMoney(product.salePrice)],
      ['판매 상태', SALE_STATUS_LABELS[product.saleStatus]],
      ['스토어 노출', product.visible ? '노출' : '숨김'],
      ['사진', `초안 사진 ${draft.images.length}장이 그대로 붙습니다 (대체 텍스트 ${alts}장)`],
      ['확인한 사실', facts.length > 0 ? facts.join(', ') : '확인이 필요한 사실 없음'],
    ],
    publicNote: product.visible
      ? '등록하면 스토어 노출이 켜져 있어 고객에게 바로 보일 수 있습니다.'
      : '스토어 노출이 꺼져 있어 등록해도 고객에게 보이지 않습니다. 노출은 상품 상세에서 켤 수 있습니다.',
  };
}
