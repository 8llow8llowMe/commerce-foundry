import { emptyProductForm, type ProductCreateForm } from '@/lib/product/create';
import {
  APPLY_STEPS,
  applyBody,
  unconfirmedFactsOf,
  type ApplyDraft,
  type ApplyState,
} from './apply';
import {
  APPLY_TEXT_FIELDS,
  type ApplyTextField,
  type ApplyTextForm,
  type ApplyToProductSaved,
} from './apply-to-product';

// AI 상품 초안 적용 입력의 새로고침 · 다시 열기 보존(#360).
// 이 탭의 sessionStorage 에 초안마다 한 키로 둔다(일괄 사이즈표 키 장부와 같은 선례 — `docs/architecture.md`). 탭을 닫으면 사라진다.
// 담는 값은 운영자가 이 화면에 입력한 상품 값 · 단계 · 대체 텍스트 · 확인한 사실 코드뿐이다 — 토큰 · 사진 파일 · 계정 정보는 없다.
// 저장소를 못 쓰면(차단 · 용량) 조용히 메모리 상태로만 동작한다. 적용에 성공하면 지운다.

export type ApplyStorage = Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>;

/**
 * 저장 모양의 버전. **상품 등록 폼 모양(`ProductCreateForm` 칸 · 칸 타입)이나 `ApplyState` 를 바꾸면 올린다** — 옛 모양의 값을 새 폼에 넣지 않는다.
 * 폼 칸 목록은 시험(`apply.test.ts`)이 이 버전과 함께 고정한다. 버전을 안 올려도 `loadApplyState` 가 본문을 한 번 만들어 보고 던지면 버리지만,
 * 모양만 맞고 뜻이 바뀐 칸은 거르지 못한다.
 */
export const APPLY_STORAGE_VERSION = 1;
const VERSION = APPLY_STORAGE_VERSION;
export const applyStorageKey = (draftId: string) => `cf.productdraft.apply.${draftId}`;

type Stored = {
  v: typeof VERSION;
  /** 다시 만든 초안이면 옛 회차의 입력 · 확인을 쓰지 않는다 */
  generationNo: number;
  step: ApplyState['step'];
  form: ProductCreateForm;
  altTexts: string[];
  confirmed: string[];
};

export function saveApplyState(storage: ApplyStorage, draft: ApplyDraft, state: ApplyState): void {
  const stored: Stored = {
    v: VERSION,
    generationNo: draft.generationNo,
    step: state.step,
    form: state.form,
    altTexts: state.altTexts,
    confirmed: state.confirmed,
  };
  try {
    storage.setItem(applyStorageKey(draft.draftId), JSON.stringify(stored));
  } catch {
    // 저장소를 못 쓰면 메모리 상태로만 동작한다
  }
}

function removeKey(storage: Pick<ApplyStorage, 'removeItem'>, key: string): void {
  try {
    storage.removeItem(key);
  } catch {
    // 지우지 못해도 다음 적용 성공 · 탭 종료로 사라진다
  }
}

export function clearApplyState(storage: Pick<ApplyStorage, 'removeItem'>, draftId: string): void {
  removeKey(storage, applyStorageKey(draftId));
}

/** 운영자가 이 화면에서 바꾼 상태와 그 상태를 만든 회차 */
export type ApplyEdits = { generationNo: number; state: ApplyState };

/** 지금 회차에서 바꾼 상태. 다른 회차에서 바꾼 값이면 null — 옛 회차의 확인 · 제안 쓰기 값을 새 회차로 쓰지 않는다 */
export const editsFor = (edits: ApplyEdits | null, generationNo: number): ApplyState | null =>
  edits !== null && edits.generationNo === generationNo ? edits.state : null;

/**
 * 바꾼 입력을 저장한다(흐름 컴포넌트의 저장 effect). 지금 초안 회차에서 바꾼 값만 쓰고, 썼으면 true.
 * 다시 만들어 회차가 바뀐 뒤 옛 회차 값이 남아 있어도 새 회차 키로 다시 쓰지 않는다.
 */
export function saveEdits(
  storage: ApplyStorage | null,
  draft: ApplyDraft,
  edits: ApplyEdits | null,
): boolean {
  const state = editsFor(edits, draft.generationNo);
  if (state === null || storage === null) return false;
  saveApplyState(storage, draft, state);
  return true;
}

const isStrings = (value: unknown): value is string[] =>
  Array.isArray(value) && value.every((item) => typeof item === 'string');

const isObject = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value);

/**
 * 저장한 입력을 읽는다. 없거나 · 읽을 수 없거나 · 버전 · 회차 · 사진 수가 다르면 null(처음 상태로 시작).
 * 보존한 값은 운영자 입력이라 AI 제안으로 덮지 않고 그대로 돌려준다. 확인한 사실은 지금 초안에 있는 코드만 남긴다.
 * 이 화면은 이미지 칸이 없으므로 이미지 칸은 늘 비운다.
 * 돌려주기 전에 복원한 값으로 적용 본문을 한 번 만들어 본다 — 칸 타입이 틀려 던지면(옛 폼 모양) null 이고 `removeItem` 이 있으면 키를 지운다.
 * 아직 다 채우지 않아 검증에 걸리는 것은 정상 입력이라 그대로 돌려준다.
 */
export function loadApplyState(
  storage: Pick<ApplyStorage, 'getItem'> & Partial<Pick<ApplyStorage, 'removeItem'>>,
  draft: ApplyDraft,
): ApplyState | null {
  const restored = readStored(storage, draft);
  if (restored === null) return null;
  try {
    applyBody(draft, restored);
    return restored;
  } catch {
    try {
      storage.removeItem?.(applyStorageKey(draft.draftId));
    } catch {
      // 지우지 못해도 다음 적용 성공 · 탭 종료로 사라진다
    }
    return null;
  }
}

function readStored(storage: Pick<ApplyStorage, 'getItem'>, draft: ApplyDraft): ApplyState | null {
  try {
    const raw = storage.getItem(applyStorageKey(draft.draftId));
    if (raw === null) return null;
    const stored: unknown = JSON.parse(raw);
    if (!isObject(stored) || stored.v !== VERSION) return null;
    if (stored.generationNo !== draft.generationNo) return null;
    const { step, form, altTexts, confirmed } = stored;
    if (!APPLY_STEPS.some((item) => item.step === step)) return null;
    if (!isStrings(altTexts) || altTexts.length !== draft.images.length) return null;
    if (!isStrings(confirmed)) return null;
    if (
      !isObject(form) ||
      typeof form.name !== 'string' ||
      typeof form.descriptionHtml !== 'string' ||
      !Array.isArray(form.optionGroups) ||
      !isObject(form.skus) ||
      !isObject(form.customOrder)
    ) {
      return null;
    }
    const known = new Set(unconfirmedFactsOf(draft).map((fact) => fact.code));
    const base = emptyProductForm();
    return {
      step: step as ApplyState['step'],
      form: {
        ...base,
        ...(form as Partial<ProductCreateForm>),
        thumbnail: base.thumbnail,
        gallery: base.gallery,
      },
      altTexts,
      confirmed: confirmed.filter((code) => known.has(code)),
    };
  } catch {
    return null;
  }
}

// ---------- 기존 상품에 적용(#360 PR2) ----------
// 새 상품 적용과 키를 나눈다 — 두 화면을 오가도 서로의 입력을 덮지 않는다.
// 담는 값은 고른 상품 아이디 · 단계 · **운영자가 바꾼 칸과 그 값**(`edited`) · 확인한 사실 코드뿐이다.
// 손대지 않은 칸의 값 · 상품 버전 · 기준값(`baseline`) 같은 상품 값은 담지 않는다 — 다시 열면 손대지 않은 칸은 서버에서 새로 읽은 상품 값을 따른다.
// 그래서 손대지 않은 칸의 옛 값으로 그사이 다른 곳에서 고친 상품 값을 되돌리지 않는다.

/** 저장 모양의 버전 — `ApplyToProductSaved` 모양을 바꾸면 올린다(2: 세 칸 전부 `form` → 바꾼 칸만 `edited`) */
export const APPLY_TO_PRODUCT_STORAGE_VERSION = 2;
export const applyToProductStorageKey = (draftId: string) =>
  `cf.productdraft.applyToProduct.${draftId}`;

export function saveApplyToProductState(
  storage: ApplyStorage,
  draft: Pick<ApplyDraft, 'draftId' | 'generationNo'>,
  productId: string,
  state: ApplyToProductSaved,
): void {
  try {
    storage.setItem(
      applyToProductStorageKey(draft.draftId),
      JSON.stringify({
        v: APPLY_TO_PRODUCT_STORAGE_VERSION,
        generationNo: draft.generationNo,
        productId,
        step: state.step,
        edited: state.edited,
        confirmed: state.confirmed,
      }),
    );
  } catch {
    // 저장소를 못 쓰면 메모리 상태로만 동작한다
  }
}

export function clearApplyToProductState(
  storage: Pick<ApplyStorage, 'removeItem'>,
  draftId: string,
): void {
  removeKey(storage, applyToProductStorageKey(draftId));
}

/**
 * 저장한 입력을 읽는다. 없거나 · 읽을 수 없거나 · 버전 · 회차 · **고른 상품**이 다르면 null(지금 상품 값으로 시작).
 * 보존한 값은 운영자 입력이라 AI 제안으로 덮지 않는다. 확인한 사실은 지금 초안에 있는 코드만 남긴다.
 * `edited` 에 모르는 칸 · 글자가 아닌 값이 있으면 깨진 값으로 보고 null 이다.
 */
export function loadApplyToProductState(
  storage: Pick<ApplyStorage, 'getItem'>,
  draft: ApplyDraft,
  productId: string,
): ApplyToProductSaved | null {
  try {
    const raw = storage.getItem(applyToProductStorageKey(draft.draftId));
    if (raw === null) return null;
    const stored: unknown = JSON.parse(raw);
    if (!isObject(stored) || stored.v !== APPLY_TO_PRODUCT_STORAGE_VERSION) return null;
    if (stored.generationNo !== draft.generationNo || stored.productId !== productId) return null;
    const { step, edited, confirmed } = stored;
    if (step !== 'review' && step !== 'confirm') return null;
    if (!isStrings(confirmed) || !isObject(edited)) return null;
    const fields: readonly string[] = APPLY_TEXT_FIELDS;
    const restored: Partial<ApplyTextForm> = {};
    for (const [key, value] of Object.entries(edited)) {
      if (!fields.includes(key) || typeof value !== 'string') return null;
      restored[key as ApplyTextField] = value;
    }
    const known = new Set(unconfirmedFactsOf(draft).map((fact) => fact.code));
    return {
      step,
      edited: restored,
      confirmed: confirmed.filter((code) => known.has(code)),
    };
  } catch {
    return null;
  }
}
