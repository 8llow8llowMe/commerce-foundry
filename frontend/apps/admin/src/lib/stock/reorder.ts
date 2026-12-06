import { ApiError, type PageResponse } from '@cf/api-client';
import {
  accessDeniedOf,
  SAVE_FAILED,
  SESSION_EXPIRED_ON_SAVE,
  type AccessDenied,
  type FormErrors,
} from '@/lib/api-errors';
import { DEFAULT_SKU_LABEL } from '@/lib/product/detail';
import { STOCKS_PATH } from './types';

/**
 * 재주문 추천 · 재주문 설정(#841). BE #229 ② — product-service.
 * - 추천 목록 `GET /api/v1/admin/stocks/reorder-suggestions?status=&page=&size=`(`INVENTORY_READ`). 백엔드가 1시간마다 계산해 둔 결과를 읽기만 한다.
 * - 재주문 설정 `GET/PUT/DELETE /api/v1/admin/stocks/{skuId}/reorder-setting`(조회 `INVENTORY_READ`, 저장 · 삭제 `INVENTORY_MANAGE`).
 * 계약 정본은 `backend/docs/api-design-guide.md` · `stock-alert-guide.md` 재주문 절이다. 금액 · 원가 · 공급처는 없다.
 */

export const REORDER_SUGGESTIONS_PATH = `${STOCKS_PATH}/reorder-suggestions`;
export const REORDER_SUGGESTIONS_HREF = '/stocks/reorder-suggestions';
export const reorderSettingPath = (skuId: string) =>
  `${STOCKS_PATH}/${encodeURIComponent(skuId)}/reorder-setting`;

/** 서버 기본값과 같다(1~100) */
export const PAGE_SIZE = 20;

/** 서버 정렬 순서와 같다 — 지금 주문 필요 → 납기 입력 필요 → 재고 충분 → 최근 판매 없음 */
export const REORDER_STATUSES = [
  'REORDER_NOW',
  'LEAD_TIME_MISSING',
  'SUFFICIENT',
  'NO_RECENT_SALES',
] as const;
export type ReorderStatusCode = (typeof REORDER_STATUSES)[number];

/** 상태 고르기 칸 이름. 목록 행은 서버 `status.name` 을 그대로 쓴다 — 이 표는 응답이 오기 전 필터용이다 */
export const STATUS_FILTER_LABELS: Record<ReorderStatusCode, string> = {
  REORDER_NOW: '지금 주문 필요',
  LEAD_TIME_MISSING: '납기 입력 필요',
  SUFFICIENT: '재고 충분',
  NO_RECENT_SALES: '최근 판매 없음',
};

export type CodeName = { code: string; name: string; description: string };

export type ReorderSuggestion = {
  skuId: string;
  productId: string;
  productName: string;
  /** 옵션 값 아이디 조합(옵션 없으면 빈 문자열). 화면에는 표시하지 않는다. */
  optionValueKey: string;
  /** null은 기본 SKU, 필드 누락은 옵션명을 내려주기 전 서버의 응답이다. */
  optionName?: string | null;
  availableQuantity: number;
  /** 판매 기간 안의 순판매 수량 */
  netSoldQuantity: number;
  effectiveDays: number;
  /** 판매가 없으면 null */
  daysOfCover: number | null;
  /** 납기가 없으면 null */
  leadTimeDays: number | null;
  leadTimeSource: CodeName;
  /** 모르면 null */
  incomingQuantity: number | null;
  /** 납기가 없으면 null */
  reorderPointQuantity: number | null;
  /** 납기가 없으면 null */
  recommendedQuantity: number | null;
  recentSoldQuantity: number;
  previousSoldQuantity: number;
  status: CodeName & { code: ReorderStatusCode };
  uncertainties: CodeName[];
  /** 현재 추천 세대에서 본인이 요청한 성공 작업의 설명과 생성 시각(UTC ISO instant). */
  explanation?: string | null;
  explanationGeneratedAt?: string | null;
};

export type ReorderSuggestionList = {
  /** 계산 전이면 null(계산 기준 4개도 null) */
  calculatedAt: string | null;
  stale: boolean;
  salesWindowDays: number | null;
  defaultLeadTimeDays: number | null;
  safetyDays: number | null;
  coverDays: number | null;
  suggestions: PageResponse<ReorderSuggestion>;
};

export type ReorderSetting = {
  skuId: string;
  configured: boolean;
  leadTimeDays: number | null;
  incomingQuantity: number | null;
  incomingUpdatedAt: string | null;
  updatedAt: string | null;
};

// ── 화면 조건(주소가 정본) ─────────────────────────────────────────

/** null 은 "전체"(서버에 보내지 않는다) */
export type ReorderQuery = { status: ReorderStatusCode | null; page: number };
export const DEFAULT_REORDER_QUERY: ReorderQuery = { status: null, page: 0 };

type SearchParams = Record<string, string | string[] | undefined>;
const first = (value: string | string[] | undefined) => (Array.isArray(value) ? value[0] : value);

/** 주소 → 조건. 허용 값만 받고 나머지는 "전체" — 손으로 고친 주소가 400(공용 형식 오류 · `STOCK_REORDER_104`)이 되지 않게 */
export function parseReorderQuery(params: SearchParams): ReorderQuery {
  const status = first(params.status);
  const page = first(params.page);
  return {
    status: REORDER_STATUSES.find((item) => item === status) ?? null,
    page: page && /^\d{1,6}$/.test(page) ? Number(page) : 0,
  };
}

function queryParams(query: ReorderQuery): URLSearchParams {
  const params = new URLSearchParams();
  if (query.status) params.set('status', query.status);
  if (query.page > 0) params.set('page', String(query.page));
  return params;
}

export function reorderHref(query: ReorderQuery): string {
  const search = queryParams(query).toString();
  return search ? `${REORDER_SUGGESTIONS_HREF}?${search}` : REORDER_SUGGESTIONS_HREF;
}

export function reorderApiPath(query: ReorderQuery): string {
  const params = queryParams(query);
  params.set('page', String(query.page));
  params.set('size', String(PAGE_SIZE));
  return `${REORDER_SUGGESTIONS_PATH}?${params.toString()}`;
}

// ── 계산 상태 · 표시 ─────────────────────────────────────────────

/** 계산 전 · 오래됨 · 최신 — 화면 위 안내를 가른다 */
export type CalculationState = 'notCalculated' | 'stale' | 'fresh';

export function calculationState(list: ReorderSuggestionList): CalculationState {
  if (list.calculatedAt === null) return 'notCalculated';
  return list.stale ? 'stale' : 'fresh';
}

const dateTime = new Intl.DateTimeFormat('ko-KR', {
  dateStyle: 'medium',
  timeStyle: 'short',
  timeZone: 'Asia/Seoul',
});

/** 계산 시각(UTC ISO) → 한국 시각. 읽을 수 없으면 null */
export function formatCalculatedAt(value: string): string | null {
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? null : dateTime.format(date);
}

const UTC_INSTANT = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/;

function utcInstantDate(value: unknown): Date | null {
  if (typeof value !== 'string' || !UTC_INSTANT.test(value)) return null;
  const date = new Date(value);
  return !Number.isNaN(date.getTime()) && date.toISOString().startsWith(value.slice(0, 19))
    ? date
    : null;
}

/** 검증에만 Date를 쓰고 등록 요청에는 서버 원문을 유지한다. */
export function isReorderCalculatedAt(value: unknown): value is string {
  return utcInstantDate(value) !== null;
}

/** 설명과 생성 시각이 모두 표시 가능한 경우만 그린다. */
export function reorderExplanationOf({ explanation, explanationGeneratedAt }: ReorderSuggestion) {
  if (typeof explanation !== 'string' || explanation.trim() === '') return null;
  const date = utcInstantDate(explanationGeneratedAt);
  if (!date) return null;

  return {
    text: explanation,
    generatedAt: date.toISOString(),
    timeLabel: dateTime.format(date),
  };
}

/** 목록 응답의 옵션명을 표시하고 구버전 응답의 누락은 기본 SKU와 구분한다. */
export function reorderOptionLabel(optionName: unknown): string {
  if (optionName === null) return DEFAULT_SKU_LABEL;
  return typeof optionName === 'string' && optionName.trim() !== ''
    ? optionName
    : '옵션 이름을 확인할 수 없습니다';
}

/** 일수 표시. null 은 칸마다 뜻이 달라 부르는 쪽이 문구를 준다 */
export const daysText = (days: number | null, empty: string) =>
  days === null ? empty : `${days}일`;

export const quantityText = (quantity: number | null, empty: string) =>
  quantity === null ? empty : `${quantity.toLocaleString('ko-KR')}개`;

/** 추천 수량 · 재주문 시점 수량이 비면(납기 없음) 납기 입력으로 이어 준다 */
export const NEEDS_LEAD_TIME = '납기를 입력하면 계산됩니다';

// ── 재주문 설정 폼 ──────────────────────────────────────────────

export const LEAD_TIME_MIN = 1;
export const LEAD_TIME_MAX = 365;

export type ReorderSettingForm = { leadTimeDays: string; incomingQuantity: string };

/** 지운 뒤의 설정 — DELETE 는 본문이 없어 화면이 미설정 모양으로 바꿔 그린다 */
export function emptyReorderSetting(skuId: string): ReorderSetting {
  return {
    skuId,
    configured: false,
    leadTimeDays: null,
    incomingQuantity: null,
    incomingUpdatedAt: null,
    updatedAt: null,
  };
}

export function reorderSettingForm(setting: ReorderSetting | null): ReorderSettingForm {
  return {
    leadTimeDays: setting?.leadTimeDays == null ? '' : String(setting.leadTimeDays),
    incomingQuantity: setting?.incomingQuantity == null ? '' : String(setting.incomingQuantity),
  };
}

export type ReorderSettingRequest = {
  leadTimeDays: number | null;
  incomingQuantity: number | null;
};

const LEAD_TIME_ERROR = `납기는 ${LEAD_TIME_MIN}~${LEAD_TIME_MAX}일 사이의 정수로 입력해 주세요.`;
const INCOMING_ERROR = '입고 예정 수량은 0 이상의 정수로 입력해 주세요. 모르면 비워 두세요.';
/** 서버 long 범위 안 — JS 안전 정수까지만 받는다 */
const SAFE_DIGITS = /^\d{1,15}$/;

/**
 * 폼 → 저장 요청. 둘 다 비우면 저장이 아니라 삭제다(PUT 은 400 `STOCK_REORDER_003`).
 * 납기를 비우면 "기본 납기", 입고 예정을 비우면 "모름" 이다.
 */
export function reorderSettingRequest(
  form: ReorderSettingForm,
):
  | { ok: true; kind: 'save'; request: ReorderSettingRequest }
  | { ok: true; kind: 'delete' }
  | { ok: false; errors: FormErrors } {
  const lead = form.leadTimeDays.trim();
  const incoming = form.incomingQuantity.trim();
  if (lead === '' && incoming === '') return { ok: true, kind: 'delete' };
  const errors: FormErrors = {};
  let leadTimeDays: number | null = null;
  if (lead !== '') {
    const value = SAFE_DIGITS.test(lead) ? Number(lead) : NaN;
    if (!Number.isInteger(value) || value < LEAD_TIME_MIN || value > LEAD_TIME_MAX)
      errors.leadTimeDays = [LEAD_TIME_ERROR];
    else leadTimeDays = value;
  }
  let incomingQuantity: number | null = null;
  if (incoming !== '') {
    if (!SAFE_DIGITS.test(incoming)) errors.incomingQuantity = [INCOMING_ERROR];
    else incomingQuantity = Number(incoming);
  }
  if (Object.keys(errors).length > 0) return { ok: false, errors };
  return { ok: true, kind: 'save', request: { leadTimeDays, incomingQuantity } };
}

export const SAVED_NOTICE = '저장했습니다. 추천은 다음 정기 계산(최대 1시간) 뒤 반영됩니다.';
export const DELETED_NOTICE =
  '재주문 설정을 지웠습니다. 추천은 다음 정기 계산(최대 1시간) 뒤 반영됩니다.';
export const SETTING_CONFLICT_NOTICE =
  '다른 운영자가 같은 설정을 고치는 중이었습니다. 최신 설정을 다시 불러왔으니 확인한 뒤 다시 저장해 주세요.';
export const SETTING_NOT_FOUND = '이 상품 옵션을 찾을 수 없습니다. 삭제된 상품인지 확인해 주세요.';
const BOTH_EMPTY =
  '납기와 입고 예정 수량이 모두 비어 있습니다. 설정을 지우려면 "설정 지우기" 를 눌러 주세요.';

const FORM_FIELDS = new Set(['leadTimeDays', 'incomingQuantity']);

export type SettingFailure =
  | { kind: 'access'; denied: AccessDenied }
  | { kind: 'conflict' }
  | { kind: 'notFound' }
  | { kind: 'errors'; errors: FormErrors };

/**
 * 저장 · 삭제 실패를 화면 처리로 나눈다. 409 `STOCK_REORDER_002` 는 최신 설정을 다시 읽고, 404 `001` 은 폼을 닫고 안내한다.
 * 검증(`101~103`)은 칸 오류로, `003`(둘 다 비움)은 폼 오류로 보인다. 서버 문구 대신 운영자 문구를 쓴다.
 */
export function reorderSettingFailure(cause: unknown): SettingFailure {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized')
    return { kind: 'errors', errors: { form: [SESSION_EXPIRED_ON_SAVE] } };
  if (denied) return { kind: 'access', denied };
  if (!(cause instanceof ApiError)) return { kind: 'errors', errors: { form: [SAVE_FAILED] } };
  if (cause.code === 'STOCK_REORDER_002') return { kind: 'conflict' };
  if (cause.code === 'STOCK_REORDER_001') return { kind: 'notFound' };
  if (cause.code === 'STOCK_REORDER_003') return { kind: 'errors', errors: { form: [BOTH_EMPTY] } };
  // 서버 검증 문구는 칸 이름(leadTimeDays) 그대로라 운영자 문구로 바꾼다
  if (cause.code === 'STOCK_REORDER_102')
    return { kind: 'errors', errors: { leadTimeDays: [LEAD_TIME_ERROR] } };
  if (cause.code === 'STOCK_REORDER_103')
    return { kind: 'errors', errors: { incomingQuantity: [INCOMING_ERROR] } };
  if (cause.fieldErrors.length > 0) {
    const errors: FormErrors = {};
    for (const item of cause.fieldErrors) {
      const key = FORM_FIELDS.has(item.field) ? item.field : 'form';
      const message =
        key === 'leadTimeDays'
          ? LEAD_TIME_ERROR
          : key === 'incomingQuantity'
            ? INCOMING_ERROR
            : SAVE_FAILED;
      errors[key] = [...new Set([...(errors[key] ?? []), message])];
    }
    return { kind: 'errors', errors };
  }
  return { kind: 'errors', errors: { form: [SAVE_FAILED] } };
}
