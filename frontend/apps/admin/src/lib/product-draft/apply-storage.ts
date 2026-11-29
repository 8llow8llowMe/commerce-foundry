import { emptyProductForm, type ProductCreateForm } from '@/lib/product/create';
import {
  APPLY_STEPS,
  applyBody,
  unconfirmedFactsOf,
  type ApplyDraft,
  type ApplyState,
} from './apply';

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

export function clearApplyState(storage: Pick<ApplyStorage, 'removeItem'>, draftId: string): void {
  try {
    storage.removeItem(applyStorageKey(draftId));
  } catch {
    // 지우지 못해도 다음 적용 성공 · 탭 종료로 사라진다
  }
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
