import { ApiError } from '@cf/api-client';
import {
  accessDeniedOf,
  SAVE_FAILED,
  SESSION_EXPIRED_ON_SAVE,
  type AccessDenied,
  type FormErrors,
} from '@/lib/api-errors';
import { STOCKS_PATH } from './types';

/**
 * SKU 하나의 품절 임박 기준(#229). BE `StockAlertAdminController` — product-service.
 * `GET/PUT/DELETE /api/v1/admin/stocks/{skuId}/low-stock-policy`(조회 `INVENTORY_READ`, 저장 · 해제 `INVENTORY_MANAGE`).
 * 계약 정본은 `backend/docs/stock-alert-guide.md` 의 어드민 API · 판매 속도 기반 기준(B안) 절이다.
 * - 폼은 **이 정책 응답**으로 채운다. 품절 임박 목록의 `thresholdQuantity` 는 판매 속도가 반영된 적용 기준이라
 *   그 값으로 채워 저장하면 판매 속도 값이 고정 기준으로 굳는다.
 * - PUT 은 `velocityThresholdEnabled` 가 빠지면 서버가 기존 값을 유지하지만, 화면은 늘 두 칸을 다 보낸다.
 */

export const lowStockPolicyPath = (skuId: string) =>
  `${STOCKS_PATH}/${encodeURIComponent(skuId)}/low-stock-policy`;

export type LowStockPolicy = {
  skuId: string;
  /** 기준을 정했는지. false 면 thresholdQuantity 는 null */
  enabled: boolean;
  /** 저장된 고정 기준(0 이상). 미설정이면 null */
  thresholdQuantity: number | null;
  /** 판매 속도에 맞춰 기준을 자동으로 올리는지(opt-in) */
  velocityThresholdEnabled: boolean;
  updatedAt: string | null;
};

const isObject = (value: unknown): value is Record<string, unknown> =>
  value !== null && typeof value === 'object';
const isCount = (value: unknown): value is number =>
  typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;

/**
 * 응답 → 정책. 모양이 다르거나 앞뒤가 맞지 않으면 null(화면은 불러오기 실패로 본다).
 * - 응답 `skuId` 가 요청한 옵션(`skuId`)과 같아야 한다 — 다른 옵션의 기준으로 폼을 채워 덮어쓰지 않게.
 * - `enabled` 는 기준 수량이 있을 때만 true 다(미설정은 `enabled:false` · `thresholdQuantity:null`).
 * - `velocityThresholdEnabled` 가 없거나 null 인 이전 서버 응답은 꺼짐으로 본다(그 서버는 이 칸을 모른다).
 */
export function parseLowStockPolicy(value: unknown, skuId: string): LowStockPolicy | null {
  if (
    !isObject(value) ||
    value.skuId !== skuId ||
    typeof value.enabled !== 'boolean' ||
    !(value.thresholdQuantity === null || isCount(value.thresholdQuantity)) ||
    value.enabled !== (value.thresholdQuantity !== null) ||
    !(value.updatedAt === null || typeof value.updatedAt === 'string')
  ) {
    return null;
  }
  const velocity = value.velocityThresholdEnabled;
  if (velocity !== undefined && velocity !== null && typeof velocity !== 'boolean') return null;
  return {
    skuId,
    enabled: value.enabled,
    thresholdQuantity: value.thresholdQuantity,
    velocityThresholdEnabled: velocity ?? false,
    updatedAt: value.updatedAt,
  };
}

/** 해제한 뒤의 정책 — DELETE 는 본문이 없어 화면이 미설정 모양으로 바꿔 그린다 */
export function emptyLowStockPolicy(skuId: string): LowStockPolicy {
  return {
    skuId,
    enabled: false,
    thresholdQuantity: null,
    velocityThresholdEnabled: false,
    updatedAt: null,
  };
}

// ── 폼 ──────────────────────────────────────────────────────────

export type LowStockPolicyForm = { thresholdQuantity: string; velocityThresholdEnabled: boolean };

export function lowStockPolicyForm(policy: LowStockPolicy | null): LowStockPolicyForm {
  return {
    thresholdQuantity: policy?.thresholdQuantity == null ? '' : String(policy.thresholdQuantity),
    velocityThresholdEnabled: policy?.velocityThresholdEnabled ?? false,
  };
}

export type LowStockPolicyRequest = {
  thresholdQuantity: number;
  velocityThresholdEnabled: boolean;
};

export const THRESHOLD_REQUIRED = '기준 수량을 입력해 주세요.';
export const THRESHOLD_INVALID = '기준 수량은 0 이상의 정수로 입력해 주세요.';
/** 서버 long 범위 안 — JS 안전 정수까지만 받는다 */
const SAFE_DIGITS = /^\d{1,15}$/;

/** 폼 → 저장 요청. 판매 속도 칸도 늘 명시해 보낸다(빠지면 서버가 기존 값을 유지한다) */
export function lowStockPolicyRequest(
  form: LowStockPolicyForm,
): { ok: true; request: LowStockPolicyRequest } | { ok: false; errors: FormErrors } {
  const threshold = form.thresholdQuantity.trim();
  if (threshold === '') return { ok: false, errors: { thresholdQuantity: [THRESHOLD_REQUIRED] } };
  if (!SAFE_DIGITS.test(threshold))
    return { ok: false, errors: { thresholdQuantity: [THRESHOLD_INVALID] } };
  return {
    ok: true,
    request: {
      thresholdQuantity: Number(threshold),
      velocityThresholdEnabled: form.velocityThresholdEnabled,
    },
  };
}

// ── 문구 ────────────────────────────────────────────────────────

export const POLICY_SAVED = '저장했습니다. 품절 임박 목록에 바로 반영됩니다.';
export const POLICY_SAVED_WITH_VELOCITY =
  '저장했습니다. 판매 속도에 맞춘 기준은 재주문 추천 계산이 돌아야 반영되므로 시간이 걸릴 수 있습니다.';
export const POLICY_DELETED =
  '품절 임박 기준을 해제했습니다. 이 옵션은 품절 임박 목록에서 빠집니다.';
export const POLICY_CONFLICT_NOTICE =
  '다른 곳에서 같은 기준을 바꾸는 중이어서 저장하지 못했습니다. 최신 기준을 다시 불러왔으니 확인한 뒤 다시 저장해 주세요.';
export const POLICY_DELETE_CONFLICT_NOTICE =
  '다른 곳에서 같은 기준을 바꾸는 중이어서 해제하지 못했습니다. 최신 기준을 다시 불러왔으니 확인한 뒤 다시 해제해 주세요.';
/** 502 · 504 · 연결 끊김 — 서버가 처리했는지 모른다. PUT · DELETE 는 다시 보내도 결과가 같지만 먼저 다시 읽어 보여 준다 */
export const POLICY_UNKNOWN_NOTICE =
  '결과를 확인하지 못해 최신 기준을 다시 불러왔습니다. 반영됐는지 확인해 주세요.';
export const POLICY_NOT_FOUND = '이 상품 옵션을 찾을 수 없습니다. 삭제된 상품인지 확인해 주세요.';

/** 반영 지연 안내는 판매 속도를 이번에 새로 켤 때만 보인다(이미 켜져 있던 옵션은 지금도 반영 중이다) */
export const policySavedNotice = (
  request: LowStockPolicyRequest,
  previous: Pick<LowStockPolicy, 'velocityThresholdEnabled'>,
) =>
  request.velocityThresholdEnabled && !previous.velocityThresholdEnabled
    ? POLICY_SAVED_WITH_VELOCITY
    : POLICY_SAVED;

/** 읽기 전용(매니저) 표시 */
export const thresholdText = (policy: LowStockPolicy) =>
  policy.thresholdQuantity === null
    ? '정하지 않음'
    : `${policy.thresholdQuantity.toLocaleString('ko-KR')}개`;

export const velocityText = (policy: LowStockPolicy) =>
  policy.velocityThresholdEnabled ? '켜짐' : '꺼짐';

// ── 실패 ────────────────────────────────────────────────────────

export type PolicyFailure =
  | { kind: 'access'; denied: AccessDenied }
  | { kind: 'conflict' }
  | { kind: 'notFound' }
  | { kind: 'unknownOutcome' }
  | { kind: 'errors'; errors: FormErrors };

/**
 * 저장 · 해제 실패를 화면 처리로 나눈다. 409 `STOCK_ALERT_002`(동시 저장 잠금 시간 초과)는 최신 기준을 다시 읽고,
 * 404 `001`(옵션 · 상품 없음)은 폼을 닫고 안내한다. 결과를 모르는 실패 — 502 · 504(`unknownOutcome`)와 연결 실패(`network`,
 * 요청이 서버에 닿았을 수 있다 — `docs/api-client.md` §4)는 실패로 단정하지 않고 다시 읽는다. 필드 검증(`101` 필수 · `102` 0 이상 · fieldErrors)은 칸 오류로 보인다.
 * 서버 문구 · 코드는 보이지 않고 고정 문구를 쓴다.
 */
export function lowStockPolicyFailure(cause: unknown): PolicyFailure {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized')
    return { kind: 'errors', errors: { form: [SESSION_EXPIRED_ON_SAVE] } };
  if (denied) return { kind: 'access', denied };
  if (!(cause instanceof ApiError)) return { kind: 'errors', errors: { form: [SAVE_FAILED] } };
  if (cause.kind === 'unknownOutcome' || cause.kind === 'network')
    return { kind: 'unknownOutcome' };
  if (cause.code === 'STOCK_ALERT_002') return { kind: 'conflict' };
  if (cause.code === 'STOCK_ALERT_001') return { kind: 'notFound' };
  if (cause.code === 'STOCK_ALERT_101')
    return { kind: 'errors', errors: { thresholdQuantity: [THRESHOLD_REQUIRED] } };
  if (cause.code === 'STOCK_ALERT_102')
    return { kind: 'errors', errors: { thresholdQuantity: [THRESHOLD_INVALID] } };
  if (cause.fieldErrors.length > 0) {
    const errors: FormErrors = {};
    for (const item of cause.fieldErrors) {
      const key = item.field === 'thresholdQuantity' ? 'thresholdQuantity' : 'form';
      const message = key === 'thresholdQuantity' ? THRESHOLD_INVALID : SAVE_FAILED;
      errors[key] = [...new Set([...(errors[key] ?? []), message])];
    }
    return { kind: 'errors', errors };
  }
  return { kind: 'errors', errors: { form: [SAVE_FAILED] } };
}
