import { ApiError } from '@cf/api-client';
import {
  accessDeniedOf,
  fieldKey,
  FORBIDDEN_INLINE,
  SAVE_FAILED,
  SESSION_EXPIRED_ON_SAVE,
  type AccessDenied,
  type FormErrors,
} from '@/lib/api-errors';
import { createFailure } from '@/lib/product/create-errors';
import { addError } from '@/lib/product/form-text';
import {
  isHeaderValidationCode,
  PRODUCT_MODIFICATION_CONFLICT,
  updateFailure,
} from '@/lib/product/update';
import { isReviewErrorKey, type ApplyStep } from './apply';
import type { ApplyToProductStep } from './apply-to-product';
import {
  IMAGE_DUPLICATED,
  IMAGES_TOO_MANY,
  INVALID_CHARACTER,
  LIST_FULL,
  LIST_ITEM_INVALID,
  MEASUREMENTS_INVALID_CHARACTER,
  MEASUREMENTS_NOTE_MAX,
  NAME_HINT_MAX,
  ORIGIN_MAX,
  TONE_MAX,
  tooLong,
} from './form';

// AI 상품 초안 요청 · 거절 실패 → 화면 처리(#360). 서버 문구는 칸 이름이 영문이라(`nameHint 는 …`) 검증은 코드별 운영자 문구를 쓴다.
// 코드 정본은 BE `ProductDraftErrorCode` · `ProductDraftValidationMessage` 다.

export const CHECK_FIELDS = '입력값을 확인해 주세요.';
export const BODY_UNREADABLE =
  '요청 내용을 읽지 못했습니다. 화면을 새로고침한 뒤 다시 입력해 주세요.';
export const IMAGE_NOT_ALLOWED =
  '이 화면에서 올린 사진만 넣을 수 있습니다. 사진을 빼고 다시 올려 주세요.';
export const IMAGE_NOT_FOUND = '올린 사진을 찾지 못했습니다. 사진을 빼고 다시 올려 주세요.';
export const IMAGE_FORMAT = 'JPG · PNG · WebP 형식의 5MB 이하 사진만 넣을 수 있습니다.';
export const THUMBNAIL_DUPLICATED = '대표 사진은 한 장만 넣을 수 있습니다.';
export const MEDIA_NOT_CONFIGURED =
  '사진 저장소가 아직 연결되지 않아 사진을 받을 수 없습니다. 사진을 빼면 요청할 수 있습니다.';
export const IMAGE_STORAGE_UNAVAILABLE =
  '사진 저장소를 확인하지 못해 요청하지 않았습니다. 잠시 후 다시 요청해 주세요.';
/**
 * 결과를 모르는 실패. 초안 요청에는 멱등 키가 없어 다시 보내면 초안이 하나 더 생긴다 — 상품은 생기지 않고 쓰지 않은 초안은 7일 뒤 만료된다.
 * 초안 목록이 아직 없어 확인할 곳이 없다 — 운영자가 알고 다시 보내게 한다.
 */
export const UNKNOWN_OUTCOME =
  '요청 결과를 확인하지 못했습니다. 초안이 이미 만들어졌을 수 있습니다. 다시 요청하면 초안이 하나 더 생기지만 상품에는 영향이 없고, 쓰지 않은 초안은 7일 뒤 만료됩니다.';

/** 검증 코드 → 문구. 칸은 서버 경로(`fieldErrors.field`)로 찾는다 */
const VALIDATION: Record<string, string> = {
  PRODUCT_DRAFT_101: tooLong(NAME_HINT_MAX),
  PRODUCT_DRAFT_102: INVALID_CHARACTER,
  PRODUCT_DRAFT_103: '카테고리를 다시 골라 주세요.',
  PRODUCT_DRAFT_104: LIST_FULL,
  PRODUCT_DRAFT_105: LIST_ITEM_INVALID,
  PRODUCT_DRAFT_106: LIST_FULL,
  PRODUCT_DRAFT_107: LIST_ITEM_INVALID,
  PRODUCT_DRAFT_108: tooLong(MEASUREMENTS_NOTE_MAX),
  PRODUCT_DRAFT_109: MEASUREMENTS_INVALID_CHARACTER,
  PRODUCT_DRAFT_110: tooLong(ORIGIN_MAX),
  PRODUCT_DRAFT_111: INVALID_CHARACTER,
  PRODUCT_DRAFT_112: LIST_FULL,
  PRODUCT_DRAFT_113: LIST_ITEM_INVALID,
  PRODUCT_DRAFT_114: tooLong(TONE_MAX),
  PRODUCT_DRAFT_115: INVALID_CHARACTER,
  PRODUCT_DRAFT_116: LIST_FULL,
  PRODUCT_DRAFT_117: LIST_ITEM_INVALID,
  PRODUCT_DRAFT_118: LIST_FULL,
  PRODUCT_DRAFT_119: LIST_ITEM_INVALID,
  PRODUCT_DRAFT_120: IMAGES_TOO_MANY,
  PRODUCT_DRAFT_121: IMAGE_NOT_ALLOWED,
  PRODUCT_DRAFT_122: IMAGE_NOT_ALLOWED,
  PRODUCT_DRAFT_123: IMAGE_NOT_ALLOWED,
  PRODUCT_DRAFT_124: IMAGE_NOT_ALLOWED,
  PRODUCT_DRAFT_125: IMAGE_NOT_ALLOWED,
  PRODUCT_DRAFT_126: IMAGE_NOT_ALLOWED,
  PRODUCT_100: BODY_UNREADABLE,
};

/** 이미지 업무 오류(저장 전에 난다 — 503 이어도 초안은 생기지 않았다) */
const IMAGE_ERRORS: Record<string, { key: 'images' | 'form'; message: string }> = {
  PRODUCT_DRAFT_030: { key: 'images', message: IMAGE_NOT_ALLOWED },
  PRODUCT_DRAFT_031: { key: 'images', message: IMAGE_NOT_ALLOWED },
  PRODUCT_DRAFT_033: { key: 'images', message: IMAGE_NOT_FOUND },
  PRODUCT_DRAFT_034: { key: 'images', message: THUMBNAIL_DUPLICATED },
  PRODUCT_DRAFT_035: { key: 'images', message: IMAGE_DUPLICATED },
  PRODUCT_DRAFT_036: { key: 'images', message: IMAGE_FORMAT },
  PRODUCT_DRAFT_032: { key: 'form', message: MEDIA_NOT_CONFIGURED },
  PRODUCT_DRAFT_501: { key: 'form', message: IMAGE_STORAGE_UNAVAILABLE },
};

const FORM_FIELDS = new Set([
  'nameHint',
  'categoryId',
  'measurementsNote',
  'origin',
  'tone',
  'materials',
  'careNotes',
  'certifications',
  'mustInclude',
  'mustAvoid',
  'images',
]);

/** 서버 경로 → 폼 칸 키. 목록 원소(`materials[2]`) · 사진 칸(`images[0].url`)은 그 목록 칸, 모르는 경로는 폼 전체 */
export function draftFieldKey(path: string): string {
  const head = fieldKey(path).split('.')[0] ?? '';
  // 목록 원소 제약의 경로는 `materials[2].<list element>` 처럼 끝에 붙는다 — 첫 마디만 본다
  const name = head.replace(/<.*$/, '');
  return FORM_FIELDS.has(name) ? name : 'form';
}

export type DraftCreateFailure =
  | { kind: 'access'; denied: AccessDenied }
  | { kind: 'errors'; errors: FormErrors; uncertain: boolean };

const errorsOnly = (errors: FormErrors): DraftCreateFailure => ({
  kind: 'errors',
  errors,
  uncertain: false,
});

/** 서버가 처리했는지 모르는 실패 — 연결 실패 · 봉투 아님 · 502 · 503 · 504 · 5xx (이미지 503 `032` · `501` 은 앞에서 거른다) */
function isUncertain(cause: unknown): boolean {
  if (!(cause instanceof ApiError)) return true;
  if (
    cause.kind === 'network' ||
    cause.kind === 'invalidResponse' ||
    cause.kind === 'unknownOutcome' ||
    cause.kind === 'unavailable'
  ) {
    return true;
  }
  return cause.status !== null && cause.status >= 500;
}

/**
 * 초안 요청 실패를 화면 처리로 가른다. 폼 입력은 언제나 지킨다.
 * 401 은 폼을 지키고 다시 로그인을 안내한다, 403 은 접근 상태다. 결과를 모르는 실패는 `uncertain`(다시 보내면 초안이 둘이다).
 */
export function draftCreateFailure(cause: unknown): DraftCreateFailure {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized') return errorsOnly({ form: [SESSION_EXPIRED_ON_SAVE] });
  if (denied) return { kind: 'access', denied };

  const image = cause instanceof ApiError && cause.code ? IMAGE_ERRORS[cause.code] : undefined;
  if (image) return errorsOnly({ [image.key]: [image.message] });
  if (!(cause instanceof ApiError) || isUncertain(cause)) {
    return { kind: 'errors', errors: { form: [UNKNOWN_OUTCOME] }, uncertain: true };
  }

  if (cause.fieldErrors.length > 0) {
    const errors: FormErrors = {};
    for (const item of cause.fieldErrors) {
      const key = draftFieldKey(item.field);
      addError(errors, key, VALIDATION[item.code] ?? CHECK_FIELDS);
    }
    return errorsOnly(errors);
  }
  const known = cause.code ? VALIDATION[cause.code] : undefined;
  if (known) return errorsOnly({ form: [known] });
  if (cause.kind === 'rateLimited') return errorsOnly({ form: [cause.message] });
  return errorsOnly({ form: [SAVE_FAILED] });
}

// ---------- 거절 ----------

export const REJECT_NOT_FOUND = '초안을 찾지 못했습니다. 새로고침해 주소를 확인해 주세요.';
export const REJECT_APPLIED = '이미 상품에 적용한 초안이라 거절할 수 없습니다.';
export const REJECT_EXPIRED = '보관 기간이 지난 초안이라 거절할 필요가 없습니다.';
export const REJECT_BUSY = '다른 변경과 겹쳤습니다. 새로고침해 지금 상태를 확인해 주세요.';
export const REJECT_SESSION_EXPIRED =
  '로그인이 만료되어 거절하지 못했습니다. 새 탭에서 어드민에 다시 로그인한 뒤 다시 눌러 주세요.';
/** 거절은 이미 거절한 초안에 다시 보내도 200 이다 — 결과를 모르면 다시 눌러도 된다 */
export const REJECT_UNKNOWN =
  '거절 결과를 확인하지 못했습니다. 새로고침해 상태를 확인하거나 다시 눌러 주세요.';

/** 거절 실패 → 안내 문구와 화면을 다시 읽을지(상태가 바뀌었을 때) */
export function rejectFailure(cause: unknown): { message: string; refresh: boolean } {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized') return { message: REJECT_SESSION_EXPIRED, refresh: false };
  if (denied) return { message: FORBIDDEN_INLINE, refresh: false };
  if (cause instanceof ApiError) {
    switch (cause.code) {
      case 'PRODUCT_DRAFT_001':
      case 'PRODUCT_DRAFT_127':
        return { message: REJECT_NOT_FOUND, refresh: false };
      case 'PRODUCT_DRAFT_020':
        return { message: REJECT_APPLIED, refresh: true };
      case 'PRODUCT_DRAFT_022':
        return { message: REJECT_EXPIRED, refresh: true };
      case 'PRODUCT_DRAFT_025':
        return { message: REJECT_BUSY, refresh: true };
      default:
        break;
    }
    if (cause.kind === 'notFound') return { message: REJECT_NOT_FOUND, refresh: false };
    if (cause.kind === 'rateLimited') return { message: cause.message, refresh: false };
  }
  return { message: REJECT_UNKNOWN, refresh: false };
}

// ---------- 생성 시작 · 결과 확인 ----------

export const GENERATION_SESSION_EXPIRED =
  '로그인이 만료되어 요청하지 못했습니다. 새 탭에서 어드민에 다시 로그인한 뒤 다시 눌러 주세요.';
/**
 * 결과를 모르는 실패. 생성 시작은 같은 회차를 재시도하고(이미 생성 중이면 200), 결과 확인은 저장된 결과를 다시 읽을 뿐이라
 * 다시 눌러도 생성이 두 번 걸리지 않는다.
 */
export const GENERATION_UNKNOWN =
  '처리 결과를 확인하지 못했습니다. 새로고침해 상태를 확인하거나 잠시 후 다시 눌러 주세요. 다시 눌러도 생성이 두 번 걸리지 않습니다.';

/** 서버 문구가 운영자 문구인 코드(BE `ProductDraftErrorCode`) — 상태가 바뀌었으면 화면을 다시 읽는다 */
const GENERATION_CODES: Record<string, { refresh: boolean }> = {
  PRODUCT_DRAFT_022: { refresh: true }, // 보관 만료
  PRODUCT_DRAFT_025: { refresh: true }, // 동시 변경
  PRODUCT_DRAFT_037: { refresh: false }, // 이미지 합계 20MB 초과 — 새 초안으로만 해결
  PRODUCT_DRAFT_050: { refresh: false }, // 생성 꺼짐
  PRODUCT_DRAFT_051: { refresh: true }, // 시작할 수 없는 상태
  PRODUCT_DRAFT_052: { refresh: true }, // 생성할 수 없는 초안
  PRODUCT_DRAFT_502: { refresh: false }, // 생성 서비스 장애
  PRODUCT_DRAFT_504: { refresh: false }, // 결과 확인 불가
};

/**
 * 결과 확인의 503 `502` — operations 결과 조회 장애다. 서버 문구("생성을 시작하지 못했습니다")는 생성 등록 실패용이라
 * 이미 생성 중인 초안에서는 틀린 말이 된다(운영자가 새 초안을 또 요청하게 된다).
 */
export const REFRESH_UNAVAILABLE =
  '결과를 가져오지 못했습니다. 생성은 계속 진행 중이니 잠시 뒤 다시 확인해 주세요.';
/** 결과 확인을 눌렀는데 작업이 아직 끝나지 않았다(서버는 `PENDING` 을 저장하지 않고 그대로 `GENERATING` 을 돌려준다) */
export const STILL_GENERATING = '아직 만들고 있습니다. 잠시 뒤 다시 확인해 주세요.';

/** 생성 시작(`/generate`) · 결과 확인(`/refresh`) 실패 → 안내 문구와 화면을 다시 읽을지 */
export function generationFailure(
  cause: unknown,
  action: 'generate' | 'refresh' = 'generate',
): { message: string; refresh: boolean } {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized') return { message: GENERATION_SESSION_EXPIRED, refresh: false };
  if (denied) return { message: FORBIDDEN_INLINE, refresh: false };
  if (cause instanceof ApiError) {
    if (action === 'refresh' && cause.code === 'PRODUCT_DRAFT_502')
      return { message: REFRESH_UNAVAILABLE, refresh: false };
    const known = cause.code ? GENERATION_CODES[cause.code] : undefined;
    if (known) return { message: cause.message, refresh: known.refresh };
    if (cause.code === 'PRODUCT_DRAFT_001' || cause.code === 'PRODUCT_DRAFT_127')
      return { message: REJECT_NOT_FOUND, refresh: false };
    if (cause.kind === 'notFound') return { message: REJECT_NOT_FOUND, refresh: false };
    if (cause.kind === 'rateLimited') return { message: cause.message, refresh: false };
  }
  return { message: GENERATION_UNKNOWN, refresh: false };
}

// ---------- 다시 만들기 ----------

export const REGENERATE_EXHAUSTED =
  '다시 만들 수 있는 횟수(첫 생성 포함 3회)를 모두 썼습니다. 새 초안을 요청해 주세요.';
export const REGENERATE_NEW_DRAFT =
  '같은 입력으로 다시 만들어도 결과가 같아 다시 만들 수 없습니다. 새 초안을 요청해 주세요.';
export const REGENERATE_BUSY =
  '지금 만들고 있는 초안이 많습니다(매장 전체 동시에 3건까지). 잠시 뒤 다시 눌러 주세요.';
export const REGENERATE_STATE =
  '지금 상태에서는 다시 만들 수 없습니다. 화면을 다시 불러와 상태를 확인해 주세요.';
/** 본문 검증(400 `128` 회차 없음 · `129` 회차 범위) — 서버가 받지 않았으므로 결과 모름이 아니라 확정 실패다 */
export const REGENERATE_INVALID =
  '다시 만들기를 시작하지 않았습니다. 화면을 다시 불러와 지금 회차를 확인한 뒤 다시 눌러 주세요.';

const REGENERATE_BODY_CODES = new Set(['PRODUCT_DRAFT_128', 'PRODUCT_DRAFT_129']);

/** `POST .../{draftId}/regenerate` 본문 — 화면에 보이는 지금 회차. 서버가 같은 회차면 다음 회차를, 이미 올랐으면 같은 요청의 재시도로 보고 그대로 200 이다 */
export const regenerateBody = (generationNo: number) => ({ generationNo });

/**
 * 다시 만들기 실패 → 안내 문구와 화면을 다시 읽을지. 결과를 모르는 실패(502 · 504 · 연결 끊김)는 같은 회차로 다시 눌러도
 * 서버가 그대로 200 이라 두 번 만들어지지 않는다. 본문 검증(400 `128` · `129`)은 서버가 받지 않은 확정 실패라 화면을 다시 읽게 한다.
 * 그 밖(022 · 025 · 037 · 050 · 502 · 504)은 생성 시작과 같은 처리다.
 */
export function regenerateFailure(cause: unknown): { message: string; refresh: boolean } {
  if (cause instanceof ApiError) {
    if (
      (cause.code !== null && REGENERATE_BODY_CODES.has(cause.code)) ||
      cause.fieldErrors.some((item) => REGENERATE_BODY_CODES.has(item.code))
    ) {
      return { message: REGENERATE_INVALID, refresh: true };
    }
    switch (cause.code) {
      case 'PRODUCT_DRAFT_054':
        return { message: REGENERATE_EXHAUSTED, refresh: true };
      case 'PRODUCT_DRAFT_055':
        return { message: REGENERATE_NEW_DRAFT, refresh: true };
      case 'PRODUCT_DRAFT_053':
        return { message: REGENERATE_BUSY, refresh: false };
      case 'PRODUCT_DRAFT_051':
        return { message: REGENERATE_STATE, refresh: true };
      default:
        break;
    }
  }
  return generationFailure(cause, 'generate');
}

// ---------- 상품으로 적용 ----------

export const APPLY_NOT_READY =
  '검토 대기 상태가 아니라 등록할 수 없습니다. 초안 화면에서 지금 상태를 확인해 주세요.';
/** 061 — 새 상품 등록 · 기존 상품 적용 어느 쪽으로든 이미 적용한 초안이다(응답만으로 어느 쪽인지 모른다) */
export const APPLY_ALREADY_APPLIED =
  '이미 상품에 적용한 초안입니다. 초안 화면에서 적용한 상품을 확인해 주세요.';
export const APPLY_EXPIRED = '보관 기간이 지난 초안입니다. 새 초안을 요청해 주세요.';
export const APPLY_IMAGES_CHANGED =
  '초안에 넣은 사진이 바뀌었거나 없어졌습니다. 새 초안을 만들어 주세요.';
export const APPLY_BUSY =
  '다른 변경과 겹쳤습니다. 화면을 다시 불러온 뒤 내용을 확인하고 다시 등록해 주세요.';
export const APPLY_GENERATION_CHANGED =
  '검토한 뒤 초안이 다시 만들어졌습니다. 최신 초안을 다시 검토해 주세요.';
export const APPLY_FACTS_UNCONFIRMED =
  '확인하지 않은 사실이 있습니다. 검토 단계에서 확인이 필요한 사실을 모두 확인해 주세요.';
export const APPLY_ALTS_MISMATCH =
  '사진과 대체 텍스트의 수가 맞지 않습니다. 화면을 다시 불러와 주세요.';
export const APPLY_NOT_FOUND = '초안을 찾지 못했습니다. 초안 화면의 주소를 확인해 주세요.';
export const APPLY_FEATURE_OFF = '지금은 AI 초안으로 상품을 등록할 수 없습니다.';
export const APPLY_IMAGE_STORAGE =
  '사진 저장소에 문제가 있어 등록하지 못했습니다. 잠시 뒤 다시 등록해 주세요. 상품은 만들어지지 않았습니다.';
/** 같은 본문의 재시도는 서버가 같은 상품으로 돌려준다(요청 hash) — 그래서 결과를 몰라도 다시 등록하게 안내한다 */
export const APPLY_UNKNOWN =
  '등록 결과를 확인하지 못했습니다. 같은 내용으로 다시 등록하면 이미 만들어졌을 때도 같은 상품이 돌아와 상품이 두 개 생기지 않습니다. 내용을 바꾸지 말고 다시 등록해 주세요.';

export type ApplyFailure =
  | { kind: 'access'; denied: AccessDenied }
  | {
      kind: 'errors';
      /** 칸 키 — 검토 `confirmed` · `altTexts.{n}`, 상품 정보 폼 칸(`createFieldKey`), 그 밖은 `form` */
      errors: FormErrors;
      /** 오류를 보여 줄 단계 */
      step: ApplyStep;
      /** 등록됐는지 모른다 — 같은 본문으로 다시 등록한다 */
      uncertain: boolean;
      /** 상태가 바뀌었을 수 있다 — 화면을 다시 읽는다 */
      refresh: boolean;
      /** 이 초안으로는 더 등록할 수 없다 — 초안 화면으로 돌아가게 한다 */
      gone: boolean;
    };

const failed = (
  message: string,
  patch: { step?: ApplyStep; refresh?: boolean; gone?: boolean } = {},
  errors: FormErrors = { form: [message] },
): Extract<ApplyFailure, { kind: 'errors' }> => ({
  kind: 'errors',
  errors,
  step: patch.step ?? 'confirm',
  uncertain: false,
  refresh: patch.refresh ?? false,
  gone: patch.gone ?? false,
});

/** 확인하지 않은 사실(062 · `confirmedFacts` 검증) — 검토 단계의 확인 칸에 붙이고 화면을 다시 읽는다 */
const unconfirmedFailure = () =>
  failed(
    APPLY_FACTS_UNCONFIRMED,
    { step: 'review', refresh: true },
    { confirmed: [APPLY_FACTS_UNCONFIRMED] },
  );

/**
 * 서버 칸 경로 → 상품 등록 폼 기준. 적용 본문은 상품 등록 본문을 `product` 안에 품어 서버 경로가 `product.name` 처럼 접두어를 갖는다
 * (Spring 중첩 `@Valid` 의 경로 — BE `ValidationErrorSupport` 가 `FieldError.getField()` 를 그대로 싣는다). 접두어를 벗겨 폼 칸에 붙이고,
 * 대체 텍스트 `imageAltTexts[1]` 는 상품 이미지 칸 규칙(`images.1.altText`)으로 옮긴다.
 */
export const applyFieldPath = (path: string) =>
  path.replace(/^product\./, '').replace(/^imageAltTexts\[(\d+)\].*$/, 'images[$1].altText');

/** 오류 키에서 단계를 고른다 — 검토 칸 → 상품 정보 칸 → 그 밖(확인 단계). 칸은 단계별로 나눠 붙인다(`applyOutcome`) */
function stepOf(errors: FormErrors): ApplyStep {
  const keys = Object.keys(errors).filter((key) => key !== 'form');
  if (keys.some(isReviewErrorKey)) return 'review';
  return keys.length > 0 ? 'product' : 'confirm';
}

/** 서버 문구가 운영자 문구인 코드는 그 문구(없으면 대체 문구) */
const serverText = (cause: ApiError, fallback: string) =>
  cause.message && cause.message.trim() !== '' ? cause.message : fallback;

/**
 * 적용 실패를 화면 처리로 가른다. 입력은 언제나 지킨다.
 * 결과를 모르는 실패(연결 끊김 · 502 · 504 · 503 · 5xx)는 `uncertain` — 같은 본문 재시도가 안전하다.
 * 사진 저장소 503(`PRODUCT_035` · `036`)은 저장 전에 나므로 결과 모름이 아니다.
 */
export function applyFailure(cause: unknown): ApplyFailure {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized') return failed(SESSION_EXPIRED_ON_SAVE);
  if (denied) return { kind: 'access', denied };

  if (cause instanceof ApiError) {
    switch (cause.code) {
      case 'PRODUCT_DRAFT_060':
        return failed(APPLY_NOT_READY, { gone: true, refresh: true });
      case 'PRODUCT_DRAFT_061':
        return failed(APPLY_ALREADY_APPLIED, { gone: true, refresh: true });
      case 'PRODUCT_DRAFT_022':
        return failed(APPLY_EXPIRED, { gone: true, refresh: true });
      case 'PRODUCT_015':
        return failed(APPLY_IMAGES_CHANGED, { gone: true });
      case 'PRODUCT_DRAFT_001':
      case 'PRODUCT_DRAFT_127':
        return failed(APPLY_NOT_FOUND, { gone: true });
      case 'PRODUCT_DRAFT_025':
        return failed(APPLY_BUSY, { refresh: true });
      case 'PRODUCT_DRAFT_050':
        return failed(serverText(cause, APPLY_FEATURE_OFF));
      case 'PRODUCT_DRAFT_062':
        return unconfirmedFailure();
      case 'PRODUCT_DRAFT_063':
        return failed(APPLY_ALTS_MISMATCH, { refresh: true });
      case 'PRODUCT_DRAFT_064':
        return failed(APPLY_GENERATION_CHANGED, { step: 'review', refresh: true });
      case 'PRODUCT_035':
      case 'PRODUCT_036':
        return failed(APPLY_IMAGE_STORAGE);
      default:
        break;
    }
    if (cause.fieldErrors.some((item) => item.field.startsWith('confirmedFacts'))) {
      return unconfirmedFailure();
    }
  }
  if (!(cause instanceof ApiError) || isUncertain(cause)) {
    return { ...failed(APPLY_UNKNOWN), uncertain: true };
  }

  const base = createFailure(cause, applyFieldPath);
  if (base.kind === 'access') return base;
  // 이미지 칸 오류(첨부 업무 오류 018 · 032~034, 이미지 경로 검증)는 이 화면에 이미지 칸이 없다 — 초안 사진 문제라 `PRODUCT_015` 와 같다
  if (base.errors.images) return failed(APPLY_IMAGES_CHANGED, { gone: true });
  const errors: FormErrors = {};
  for (const [key, messages] of Object.entries(base.errors)) {
    errors[key.replace(/^images\.(\d+)\.altText$/, 'altTexts.$1')] = messages;
  }
  return failed('', { step: stepOf(errors) }, errors);
}

// ---------- 기존 상품에 적용(#360 PR2 · BE #797) ----------

export const APPLY_TO_PRODUCT_CONFLICT =
  '적용하는 사이 다른 곳에서 상품이 바뀌었습니다. 지금 값을 다시 불러옵니다.';
/** 다시 읽기 성공 — 실패가 아니라 안내다(`role="status"` · 중립 색). 운영자가 고친 칸만 지키고 나머지는 새 상품 값을 따른다 */
export const APPLY_TO_PRODUCT_RELOADED =
  '지금 상품 값을 다시 불러와 비교를 새로 고쳤습니다. 운영자가 고친 칸은 그대로 두고, 나머지는 지금 상품 값으로 바꿨습니다. 확인한 뒤 다시 적용해 주세요.';
export const APPLY_TO_PRODUCT_RELOAD_FAILED =
  '지금 상품 값을 불러오지 못했습니다. 다시 불러온 뒤 적용해 주세요.';
export const APPLY_TO_PRODUCT_GONE =
  '적용할 상품을 찾지 못했습니다. 삭제됐을 수 있습니다. 다른 상품을 골라 주세요.';
export const APPLY_TO_PRODUCT_NOT_READY =
  '검토 대기 상태가 아니라 적용할 수 없습니다. 초안 화면에서 지금 상태를 확인해 주세요.';
export const APPLY_TO_PRODUCT_ALREADY =
  '이 초안은 이미 다른 상품이나 다른 내용으로 적용했습니다. 초안 화면에서 적용한 상품을 확인해 주세요.';
export const APPLY_TO_PRODUCT_BUSY =
  '다른 변경과 겹쳤습니다. 화면을 다시 불러온 뒤 내용을 확인하고 다시 적용해 주세요.';
export const APPLY_TO_PRODUCT_FEATURE_OFF = '지금은 AI 초안을 상품에 적용할 수 없습니다.';
/** 본문 형식 검증(400 `PRODUCT_017` — 대상 · 버전 · 확인 속성 모양) — 화면을 다시 읽으면 바로잡힌다 */
export const APPLY_TO_PRODUCT_INVALID =
  '적용 요청을 확인하지 못했습니다. 지금 상품 값을 다시 불러온 뒤 다시 적용해 주세요.';
/** 같은 본문의 재시도는 상품을 다시 바꾸지 않고 지금 상품을 돌려준다(요청 hash) — 결과를 몰라도 같은 내용으로 다시 적용하게 한다 */
export const APPLY_TO_PRODUCT_UNKNOWN =
  '적용 결과를 확인하지 못했습니다. 같은 내용으로 다시 적용하면 이미 적용됐을 때도 상품을 다시 바꾸지 않습니다. 내용을 바꾸지 말고 다시 적용해 주세요.';
/** 이 흐름이 모르는 4xx(429 · 그 밖의 409 등) — 서버 문구 대신 쓴다 */
export const APPLY_TO_PRODUCT_FAILED = '적용하지 못했습니다. 잠시 뒤 다시 적용해 주세요.';

export type ApplyToProductFailure =
  | { kind: 'access'; denied: AccessDenied }
  | {
      kind: 'errors';
      /** 칸 키 — 검토 `confirmed` · `name` · `summary` · `descriptionHtml`, 그 밖은 `form` */
      errors: FormErrors;
      step: ApplyToProductStep;
      /** 적용됐는지 모른다 — 같은 본문으로 다시 적용한다 */
      uncertain: boolean;
      /** 초안 상태가 바뀌었을 수 있다 — 화면을 다시 읽는다 */
      refresh: boolean;
      /** 상품이 바뀌었을 수 있다 — 상품 상세를 다시 읽어 버전 · 비교를 새로 고친다 */
      reload: boolean;
      /** 더 적용할 수 없다 — 초안이 끝났거나(`draft`) 상품이 없다(`product`) */
      gone: 'draft' | 'product' | null;
    };

const toProductFailed = (
  message: string,
  patch: Partial<
    Pick<Extract<ApplyToProductFailure, { kind: 'errors' }>, 'step' | 'refresh' | 'reload' | 'gone'>
  > = {},
  errors: FormErrors = { form: [message] },
): Extract<ApplyToProductFailure, { kind: 'errors' }> => ({
  kind: 'errors',
  errors,
  step: patch.step ?? 'confirm',
  uncertain: false,
  refresh: patch.refresh ?? false,
  reload: patch.reload ?? false,
  gone: patch.gone ?? null,
});

const isApplyToProductField = (key: string) =>
  key === 'name' || key === 'summary' || key === 'descriptionHtml';

/** 오류가 섞인 400 에서 상품 문구 칸 오류(`name` · `summary` · `descriptionHtml`)만 기본 정보 수정과 같은 칸 문구로 꺼낸다 */
function textFieldErrorsOf(cause: ApiError): FormErrors {
  if (cause.fieldErrors.length === 0) return {};
  const base = updateFailure(cause);
  if (base.kind !== 'errors') return {};
  const errors: FormErrors = {};
  for (const [key, messages] of Object.entries(base.errors)) {
    if (isApplyToProductField(key)) errors[key] = messages;
  }
  return errors;
}

/**
 * 기존 상품 적용 실패를 화면 처리로 가른다. 입력은 언제나 지킨다. 문구는 운영자 업무 언어이고 코드 원문은 보이지 않는다.
 * 409 `PRODUCT_010`(버전 충돌)은 상품 상세를 다시 읽게 하고(`reload`), 결과를 모르는 실패(연결 끊김 · 502 · 503 · 504 · 5xx)는 `uncertain` —
 * 같은 본문 재시도가 안전하다. 상품 문구 검증 오류는 상품 기본 정보 수정과 같은 칸 문구(`updateFailure`)로 검토 단계 칸에 붙인다 —
 * `confirmedFacts` · `PRODUCT_017` 오류와 섞여 와도 칸 오류를 함께 붙인다. 경로의 초안 아이디 형식 위반은 이 엔드포인트에서
 * `PRODUCT_017`(필드 `draftId`)이라 초안 없음과 같다(`PRODUCT_DRAFT_127` 은 이 엔드포인트가 쓰지 않지만 같은 뜻이라 같게 둔다).
 * 이 흐름이 모르는 4xx(429 · 그 밖의 409 등)는 서버 문구 대신 일반 실패 문구다.
 */
export function applyToProductFailure(cause: unknown): ApplyToProductFailure {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized') return toProductFailed(SESSION_EXPIRED_ON_SAVE);
  if (denied) return { kind: 'access', denied };

  if (cause instanceof ApiError) {
    switch (cause.code) {
      case PRODUCT_MODIFICATION_CONFLICT:
        return toProductFailed(APPLY_TO_PRODUCT_CONFLICT, { reload: true });
      case 'PRODUCT_001':
        return toProductFailed(APPLY_TO_PRODUCT_GONE, { gone: 'product' });
      case 'PRODUCT_DRAFT_060':
        return toProductFailed(APPLY_TO_PRODUCT_NOT_READY, { gone: 'draft', refresh: true });
      case 'PRODUCT_DRAFT_061':
        return toProductFailed(APPLY_TO_PRODUCT_ALREADY, { gone: 'draft', refresh: true });
      case 'PRODUCT_DRAFT_022':
        return toProductFailed(APPLY_EXPIRED, { gone: 'draft', refresh: true });
      case 'PRODUCT_DRAFT_001':
      case 'PRODUCT_DRAFT_127':
        return toProductFailed(APPLY_NOT_FOUND, { gone: 'draft' });
      case 'PRODUCT_DRAFT_025':
        return toProductFailed(APPLY_TO_PRODUCT_BUSY, { refresh: true });
      case 'PRODUCT_DRAFT_050':
        return toProductFailed(serverText(cause, APPLY_TO_PRODUCT_FEATURE_OFF));
      case 'PRODUCT_DRAFT_062':
        return toProductFailed(
          APPLY_FACTS_UNCONFIRMED,
          { step: 'review', refresh: true },
          { confirmed: [APPLY_FACTS_UNCONFIRMED] },
        );
      default:
        break;
    }
    if (cause.fieldErrors.some((item) => item.field === 'draftId')) {
      return toProductFailed(APPLY_NOT_FOUND, { gone: 'draft' });
    }
    if (cause.fieldErrors.some((item) => item.field.startsWith('confirmedFacts'))) {
      return toProductFailed(
        APPLY_FACTS_UNCONFIRMED,
        { step: 'review', refresh: true },
        { ...textFieldErrorsOf(cause), confirmed: [APPLY_FACTS_UNCONFIRMED] },
      );
    }
    if (
      cause.code === 'PRODUCT_017' ||
      cause.fieldErrors.some((item) => item.code === 'PRODUCT_017')
    ) {
      const fields = textFieldErrorsOf(cause);
      const hasFields = Object.keys(fields).length > 0;
      return toProductFailed(
        APPLY_TO_PRODUCT_INVALID,
        { reload: true, step: hasFields ? 'review' : 'confirm' },
        { ...fields, form: [APPLY_TO_PRODUCT_INVALID] },
      );
    }
  }
  if (!(cause instanceof ApiError) || isUncertain(cause)) {
    return { ...toProductFailed(APPLY_TO_PRODUCT_UNKNOWN), uncertain: true };
  }

  const base = updateFailure(cause);
  if (base.kind === 'forbidden') return { kind: 'access', denied: 'forbidden' };
  if (base.kind === 'gone') return toProductFailed(APPLY_TO_PRODUCT_GONE, { gone: 'product' });
  // 칸 오류도 아는 검증 코드도 아니면 updateFailure 는 서버 문구를 그대로 쓴다 — 이 흐름에서는 일반 실패 문구로 덮는다
  if (cause.fieldErrors.length === 0 && !isHeaderValidationCode(cause.code)) {
    return toProductFailed(APPLY_TO_PRODUCT_FAILED);
  }
  const fields = Object.keys(base.errors).some(isApplyToProductField);
  return toProductFailed('', { step: fields ? 'review' : 'confirm' }, base.errors);
}

/** 버전 충돌 뒤 상품 상세 다시 읽기 실패 → 화면 처리 */
export function productReloadFailure(cause: unknown): 'forbidden' | 'gone' | 'failed' {
  if (accessDeniedOf(cause) === 'forbidden') return 'forbidden';
  if (cause instanceof ApiError && (cause.kind === 'notFound' || cause.code === 'PRODUCT_001')) {
    return 'gone';
  }
  return 'failed';
}
