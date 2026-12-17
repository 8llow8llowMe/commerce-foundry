import { ApiError, unwrap } from '@cf/api-client';
import {
  accessDeniedOf,
  FORBIDDEN_INLINE,
  LOAD_FAILED,
  SAVE_FAILED,
  SESSION_EXPIRED_ON_SAVE,
  type AccessDenied,
} from '@/lib/api-errors';
import type { OrderDetail } from '@/lib/order/types';
import {
  COUNT_MAX,
  IN_ANOTHER_BATCH,
  pickingListPath,
  type BulkCheckResponse,
  type CheckRequest,
  type PickingBatch,
  type PickingCheck,
  type PickingHoldings,
} from './types';

/**
 * 출고 작업대(#364)의 화면 밖 규칙. 컴포넌트는 이 함수들의 결과로만 그린다.
 * 재고 · 출고 가능 여부는 브라우저에서 정하지 않는다 — 대상 판정은 묶음 생성 응답, 성공 여부는 검수 응답이 정본이다.
 */

export const COUNT_INVALID = `0~${COUNT_MAX.toLocaleString('ko-KR')} 사이의 정수로 입력해 주세요.`;
export const NOTHING_COUNTED = '센 수량을 하나 이상 입력해 주세요.';

/** 수량 칸 → 값. 비거나 0 이면 "넣지 않음"(null) — 서버는 빠진 옵션을 부족으로 기록한다 */
export function parseCount(text: string): { ok: true; value: number | null } | { ok: false } {
  const trimmed = text.trim();
  if (trimmed === '') return { ok: true, value: null };
  if (!/^\d{1,5}$/.test(trimmed)) return { ok: false };
  const value = Number(trimmed);
  if (value > COUNT_MAX) return { ok: false };
  return { ok: true, value: value === 0 ? null : value };
}

/**
 * 주문 하나의 수량 입력(옵션 ID → 칸 글자) → 검수 본문. 칸 오류는 옵션 ID 로 돌려준다.
 * 아무것도 세지 않은 주문은 보내지 않는다 — 서버는 빈 맵도 받지만(부족) 실수로 누른 경우가 대부분이다.
 */
export function buildCheck(
  counts: Readonly<Record<string, string>>,
): { ok: true; request: CheckRequest } | { ok: false; errors: Record<string, string> } {
  const quantities: Record<string, number> = {};
  const errors: Record<string, string> = {};
  for (const [skuId, text] of Object.entries(counts)) {
    const parsed = parseCount(text);
    if (!parsed.ok) errors[skuId] = COUNT_INVALID;
    else if (parsed.value !== null) quantities[skuId] = parsed.value;
  }
  if (Object.keys(errors).length > 0) return { ok: false, errors };
  if (Object.keys(quantities).length === 0) return { ok: false, errors: { form: NOTHING_COUNTED } };
  return { ok: true, request: { quantities } };
}

/** 이 주문의 가장 최근 검수 기록. 없으면 null */
export function latestCheckOf(batch: PickingBatch, orderId: string): PickingCheck | null {
  for (let index = batch.checks.length - 1; index >= 0; index -= 1) {
    const check = batch.checks[index];
    if (check?.orderId === orderId) return check;
  }
  return null;
}

/** 닫힌 묶음(#742) — 조회 · 피킹 리스트만 되고 검수 · 닫기는 없다 */
export const isClosed = (batch: PickingBatch) => batch.closedAt !== null;

/**
 * 이 묶음에서 검수할 수 없는 주문인가 — 열린 묶음인데 점유하지 않는 주문(이행 때 밀린 행, 검수하면 409 `DELIVERY_044`).
 * 닫힌 묶음은 모두 `holding=false` 지만 묶음 전체가 닫힘으로 막히므로 여기서는 false 다.
 */
export const isDisplaced = (batch: PickingBatch, orderId: string) =>
  !isClosed(batch) && batch.orders.some((order) => order.orderId === orderId && !order.holding);

/**
 * 담긴 묶음을 찾아 줄 주문 — 다른 묶음에 있어 빠진 주문(`IN_ANOTHER_BATCH`)과 열린 묶음에서 점유하지 않는 주문.
 * 한 묶음의 주문 · 제외를 합쳐도 20건 이하라 담긴 묶음 조회 한 번으로 끝난다. 없으면 빈 목록(조회하지 않는다)
 */
export function holdingTargetsOf(batch: PickingBatch): string[] {
  const targets = [
    ...batch.orders.filter((order) => isDisplaced(batch, order.orderId)).map((o) => o.orderId),
    ...batch.exclusions
      .filter((exclusion) => exclusion.reason.code === IN_ANOTHER_BATCH)
      .map((exclusion) => exclusion.orderId),
  ];
  return [...new Set(targets)];
}

/**
 * 열린 묶음에 밀린 주문(`holding=false`)이 있으면 피킹 목록 위에 보일 한 줄. 합계는 서버 값 그대로다(다시 계산하지 않는다).
 * 밀린 주문의 수량은 합계 · 피킹 리스트 · `inspectionComplete` 계산에 남아 이 묶음은 검수 완료가 되지 않는다. 없으면 null
 */
export function displacedNotice(batch: PickingBatch): string | null {
  const count = batch.orders.filter((order) => isDisplaced(batch, order.orderId)).length;
  if (count === 0) return null;
  return `이 묶음에서 검수할 수 없는 주문 ${count}건의 수량이 포함돼 있습니다(아래 목록) — 그 주문은 이 목록으로 꺼내지 말고, 주문 카드의 안내대로 새 출고 묶음에서 꺼내고 검수하세요. 이 주문 때문에 이 묶음은 검수 완료가 되지 않습니다 — 나머지를 마치면 출고 관리 권한으로 이 묶음을 닫을 수 있습니다.`;
}

/** 담긴 묶음 조회 결과 → 주문 ID → 담긴 열린 묶음 ID(없으면 null). 같은 주문이 또 오면 처음 항목이 이긴다(null 포함) */
export function holdingsByOrder(response: PickingHoldings): Record<string, string | null> {
  const byOrder: Record<string, string | null> = {};
  for (const holding of response.holdings)
    if (!(holding.orderId in byOrder)) byOrder[holding.orderId] = holding.batchId;
  return byOrder;
}

/** 주문 검수 카드 제목의 id — 단건 검수 성공 뒤 포커스를 옮긴다 */
export const orderHeadingId = (orderId: string) => `picking-order-${orderId}`;

export type OrderCheckState = 'checked' | 'failed' | 'pending';

/**
 * 주문 줄의 상태. 성공은 서버의 `checked` 가 정본이다 — 다른 수량으로 다시 확인해 실패해도 이전 성공은 남는다(§2-20).
 * 성공 기록이 없고 마지막 기록이 실패면 실패, 기록이 없으면 미검수다.
 */
export function orderCheckState(batch: PickingBatch, orderId: string): OrderCheckState {
  const order = batch.orders.find((item) => item.orderId === orderId);
  if (order?.checked) return 'checked';
  return latestCheckOf(batch, orderId) ? 'failed' : 'pending';
}

export function checkSummary(batch: PickingBatch): Record<OrderCheckState, number> {
  const summary: Record<OrderCheckState, number> = { checked: 0, failed: 0, pending: 0 };
  for (const order of batch.orders) summary[orderCheckState(batch, order.orderId)] += 1;
  return summary;
}

/**
 * 닫기 확인 대화상자의 경고 한 줄 — 미검수 · 실패 주문이 남아 있으면 그 수를 알린다(`checkSummary` 그대로, 밀린 주문도 미검수로 센다).
 * 둘 다 0 이면 null
 */
export function unfinishedChecksWarning(batch: PickingBatch): string | null {
  const { pending, failed } = checkSummary(batch);
  const parts = [
    ...(pending > 0 ? [`검수하지 않은 주문 ${pending}건`] : []),
    ...(failed > 0 ? [`검수 실패 ${failed}건`] : []),
  ];
  if (parts.length === 0) return null;
  return `${parts.join(' · ')}이 남아 있습니다. 닫으면 이 묶음에서는 더 검수할 수 없습니다.`;
}

/**
 * 묶음 상세에는 옵션 ID 만 있다. 대상 주문 상세(ORDER_READ)의 항목에서 "상품 · 옵션" 이름을 모은다.
 * 상세를 못 읽은 주문의 옵션은 이름 없이 ID 로 보인다(피킹은 ID 로도 할 수 있다).
 */
export function skuLabelsFrom(details: readonly OrderDetail[]): Record<string, string> {
  const labels: Record<string, string> = {};
  for (const detail of details) {
    for (const item of detail.items) {
      labels[item.skuId] ??= item.optionName
        ? `${item.productName} · ${item.optionName}`
        : item.productName;
    }
  }
  return labels;
}

/** 일괄 검수에서 저장 충돌(`DELIVERY_037`)로 끝나 상세를 다시 읽고 같은 수량으로 다시 보낼 주문 */
export function retryableOrderIds(response: BulkCheckResponse): string[] {
  return response.results
    .filter((result) => !result.successful && result.retryable)
    .map((result) => result.orderId);
}

const BATCH_NOT_FOUND = 'DELIVERY_034';
const ALL_EXCLUDED = 'DELIVERY_033';
const SNAPSHOT_UNAVAILABLE = 'DELIVERY_036';
const CHECK_CONFLICT = 'DELIVERY_037';
const ALL_HELD_ELSEWHERE = 'DELIVERY_041';
const CREATE_RACE = 'DELIVERY_042';
const BATCH_CLOSED = 'DELIVERY_043';
const NOT_HOLDING = 'DELIVERY_044';

export const BATCH_NOT_FOUND_NOTICE =
  '출고 묶음을 찾을 수 없습니다. 주문 목록에서 다시 만들어 주세요.';
export const ALL_EXCLUDED_NOTICE =
  '고른 주문 중 출고 묶음에 담을 수 있는 주문이 없습니다. 상품 준비중인 국내 일반 주문만 담을 수 있습니다.';
export const SNAPSHOT_UNAVAILABLE_NOTICE =
  '주문 정보를 확인하지 못해 처리하지 않았습니다. 잠시 후 다시 시도해 주세요.';
export const CREATE_UNKNOWN_NOTICE =
  '출고 묶음이 만들어졌는지 확인하지 못했습니다. 같은 주문으로 다시 만들면 이미 담긴 주문은 "다른 출고 묶음에 있음"으로 빠지고, 담을 수 있는 주문이 모두 담겼으면 담긴 묶음을 안내합니다. 그 묶음에서 이어서 작업해 주세요.';
export const ALL_HELD_ELSEWHERE_NOTICE =
  '담을 수 있는 주문이 모두 다른 출고 묶음에 담겨 있어 새 묶음을 만들지 않았습니다. 담긴 묶음에서 이어서 작업해 주세요.';
export const CREATE_RACE_NOTICE =
  '다른 곳에서 같은 주문으로 출고 묶음을 만들고 있습니다. 잠시 후 다시 시도해 주세요.';
export const HOLDINGS_FAILED = '담긴 묶음을 불러오지 못했습니다.';
/** 담긴 묶음 조회 401 — 로그인 화면으로 보내지 않는다(작업대 입력 보존). 다른 탭에서 다시 로그인하면 같은 쿠키라 "다시 확인" 이 통한다 */
export const HOLDINGS_SESSION_EXPIRED =
  '로그인이 만료되어 담긴 묶음을 불러오지 못했습니다. 새 탭에서 어드민에 다시 로그인한 뒤 "다시 확인"을 눌러 주세요.';
/** 담긴 묶음 조회만 다시 하는 버튼 — 누를 때만 보낸다(자동 재시도 없음) */
export const HOLDINGS_RETRY = '다시 확인';

/** 담긴 묶음 조회 실패가 세션 만료(401)인가 — 문구만 가른다(재시도 버튼은 같다) */
export const holdingsSessionExpired = (cause: unknown) => accessDeniedOf(cause) === 'unauthorized';
/** 점유가 없다 — 그사이 닫혔거나 담긴 적 없거나(상태로 빠짐) 없는 주문이라 다시 만들 수 있다고 단정하지 않는다 */
export const NO_OPEN_HOLDING = '지금 담긴 열린 묶음 없음 — 주문 상태를 확인해 주세요';
export const CHECK_CONFLICT_NOTICE =
  '다른 화면에서 같은 묶음이 먼저 바뀌어(검수·닫기) 최신 결과를 다시 불러왔습니다. 확인한 뒤 다시 검수해 주세요.';
export const CHECK_UNKNOWN_NOTICE =
  '검수 결과를 확인하지 못해 최신 결과를 다시 불러왔습니다. 같은 수량으로 다시 보내도 검수가 두 번 기록되지 않습니다.';
export const BATCH_CLOSED_NOTICE =
  '이 출고 묶음은 닫혀 검수를 기록하지 않았습니다. 최신 상태를 다시 불러왔습니다.';
/** 일괄 검수 중 닫혔으면 앞서 커밋된 주문의 기록은 남는다 — 단건과 달리 "기록하지 않았다" 고 단정하지 않는다 */
export const BULK_CLOSED_NOTICE =
  '묶음이 닫혀 그 뒤의 검수는 기록되지 않았습니다. 최신 상태를 다시 불러왔으니 주문별 결과를 확인해 주세요.';
/** 저장이 겹친 주문을 다시 보내려고 상세를 읽었더니 그사이 닫혔다 — 보내지 않았다 */
export const BULK_RETRY_CLOSED_NOTICE =
  '그사이 출고 묶음이 닫혀 다시 보내지 않았습니다. 닫힌 묶음은 검수를 기록하지 않습니다.';
export const NOT_HOLDING_NOTICE =
  '이 묶음에서 검수할 수 없는 주문이 있어 그 주문은 기록하지 않았습니다. 최신 상태를 다시 불러왔습니다 — 그 주문은 새 출고 묶음에서 작업해 주세요.';
export const CLOSE_CONFLICT_NOTICE =
  '다른 화면에서 같은 출고 묶음이 먼저 바뀌어 닫지 못했습니다. 최신 상태를 다시 불러왔습니다 — 아직 열려 있으면 다시 닫아 주세요.';
export const CLOSE_UNKNOWN_NOTICE =
  '출고 묶음이 닫혔는지 확인하지 못해 최신 상태를 다시 불러왔습니다. "닫힌 출고 묶음" 안내가 없으면 다시 닫아 주세요.';

export type PickingFailure =
  | { kind: 'access'; denied: AccessDenied }
  /** 묶음이 없다 — 작업대 전체를 안내로 바꾼다 */
  | { kind: 'notFound' }
  /** 결과를 모르거나 그사이 바뀌었다 — 상세를 다시 읽고 안내한다(자동 재시도 금지) */
  | { kind: 'reload'; message: string }
  | { kind: 'message'; message: string }
  /** 생성 409 `DELIVERY_041` — 고른 주문이 모두 다른 묶음에 있다. 담긴 묶음 조회로 링크를 보인다 */
  | { kind: 'heldElsewhere'; message: string };

/**
 * 묶음 생성 실패. 멱등 키가 없는 쓰기라 결과를 모르는 실패를 자동으로 다시 보내지 않는다.
 * 같은 주문으로 다시 보내도 서버가 이미 담긴 주문을 빼서(`IN_ANOTHER_BATCH` · 409 `041`) 같은 주문의 묶음이 둘 생기지 않는다(#742)
 */
export function createFailure(cause: unknown): PickingFailure {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized') return { kind: 'message', message: SESSION_EXPIRED_ON_SAVE };
  if (denied) return { kind: 'access', denied };
  if (!(cause instanceof ApiError)) return { kind: 'message', message: SAVE_FAILED };
  if (cause.code === ALL_EXCLUDED) return { kind: 'message', message: ALL_EXCLUDED_NOTICE };
  if (cause.code === ALL_HELD_ELSEWHERE)
    return { kind: 'heldElsewhere', message: ALL_HELD_ELSEWHERE_NOTICE };
  if (cause.code === CREATE_RACE) return { kind: 'message', message: CREATE_RACE_NOTICE };
  if (cause.code === SNAPSHOT_UNAVAILABLE)
    return { kind: 'message', message: SNAPSHOT_UNAVAILABLE_NOTICE };
  const rejected = rejectedMessage(cause);
  if (rejected) return { kind: 'message', message: rejected };
  if (cause.kind === 'network' || cause.kind === 'unknownOutcome' || cause.kind === 'server')
    return { kind: 'message', message: CREATE_UNKNOWN_NOTICE };
  return { kind: 'message', message: SAVE_FAILED };
}

export const RATE_LIMITED_NOTICE = '요청이 많아 처리하지 않았습니다. 잠시 후 다시 시도해 주세요.';

/**
 * 서버가 처리하지 않았다고 확실히 말한 거절의 문구. 400 은 fieldErrors 가 없으면 kind 가 `server` 라(`classifyFailure`)
 * kind 대신 상태 코드로 본다(`DELIVERY_032` · `035` · `038` 등). 429 도 처리 전 거절이다. 아니면 null
 */
function rejectedMessage(cause: ApiError): string | null {
  if (cause.status === 400 || cause.kind === 'validation') return cause.message;
  if (cause.kind === 'rateLimited') return RATE_LIMITED_NOTICE;
  return null;
}

/**
 * 단건 · 일괄 검수 실패. 같은 주문 · 수량 재전송은 기존 기록을 재사용해서, 결과를 모르면 다시 읽고 다시 보내게 한다.
 * 닫힘(`043`) · 점유 아님(`044`)은 기록 없는 확정 거절이다 — 다시 보내도 같으니 안내하고 상세를 다시 읽어 닫힘 · 막힌 주문을 보인다.
 * 일괄(`bulk`)의 `043` 은 도중에 닫혔을 수 있어 앞서 커밋된 주문의 기록이 남는다 — 그 경로만 문구가 다르다
 */
export function checkFailure(cause: unknown, path: 'single' | 'bulk' = 'single'): PickingFailure {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized') return { kind: 'message', message: SESSION_EXPIRED_ON_SAVE };
  if (denied === 'forbidden') return { kind: 'message', message: FORBIDDEN_INLINE };
  if (!(cause instanceof ApiError)) return { kind: 'reload', message: CHECK_UNKNOWN_NOTICE };
  if (cause.code === BATCH_NOT_FOUND) return { kind: 'notFound' };
  if (cause.code === CHECK_CONFLICT) return { kind: 'reload', message: CHECK_CONFLICT_NOTICE };
  if (cause.code === BATCH_CLOSED)
    return { kind: 'reload', message: path === 'bulk' ? BULK_CLOSED_NOTICE : BATCH_CLOSED_NOTICE };
  if (cause.code === NOT_HOLDING) return { kind: 'reload', message: NOT_HOLDING_NOTICE };
  const rejected = rejectedMessage(cause);
  if (rejected) return { kind: 'message', message: rejected };
  return { kind: 'reload', message: CHECK_UNKNOWN_NOTICE };
}

/**
 * 묶음 닫기 실패(#742). 닫기는 멱등 키가 없지만 이미 닫힌 묶음을 다시 닫아도 200 이다 — 그래도 결과를 모르면 자동으로 다시 보내지 않고
 * 상세를 다시 읽어 닫혔는지 보인다. 저장 충돌(`037`)은 서버가 아무것도 바꾸지 않았다 — 다시 읽고 운영자가 다시 닫는다.
 * 403 은 작업대(조회)를 그대로 두고 줄 문구로 알린다.
 */
export function closeFailure(cause: unknown): PickingFailure {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized') return { kind: 'message', message: SESSION_EXPIRED_ON_SAVE };
  if (denied === 'forbidden') return { kind: 'message', message: FORBIDDEN_INLINE };
  if (!(cause instanceof ApiError)) return { kind: 'reload', message: CLOSE_UNKNOWN_NOTICE };
  if (cause.code === BATCH_NOT_FOUND) return { kind: 'notFound' };
  if (cause.code === CHECK_CONFLICT) return { kind: 'reload', message: CLOSE_CONFLICT_NOTICE };
  const rejected = rejectedMessage(cause);
  if (rejected) return { kind: 'message', message: rejected };
  return { kind: 'reload', message: CLOSE_UNKNOWN_NOTICE };
}

export const DOWNLOAD_FAILED = '피킹 목록 파일을 받지 못했습니다. 잠시 후 다시 시도해 주세요.';
export const DOWNLOAD_SESSION_EXPIRED =
  '로그인이 만료되어 파일을 받지 못했습니다. 입력한 수량은 그대로 두었습니다. 새 탭에서 다시 로그인한 뒤 다시 받아 주세요.';

/**
 * 피킹 리스트 다운로드 실패. 검수 수량을 입력 중일 수 있어 401 도 화면을 바꾸지 않고 문구로 안내한다(`SESSION_EXPIRED_ON_SAVE` 와 같은 원칙).
 * 없는 묶음 · 403 은 작업대 전체 안내로 바꾼다.
 */
export function downloadFailure(cause: unknown): PickingFailure {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized') return { kind: 'message', message: DOWNLOAD_SESSION_EXPIRED };
  if (denied) return { kind: 'access', denied };
  if (cause instanceof ApiError && cause.code === BATCH_NOT_FOUND) return { kind: 'notFound' };
  return { kind: 'message', message: DOWNLOAD_FAILED };
}

/** 묶음 상세를 읽지 못함. 없는 묶음과 권한은 안내 화면으로 */
export function loadFailure(cause: unknown): PickingFailure {
  const denied = accessDeniedOf(cause);
  if (denied) return { kind: 'access', denied };
  if (cause instanceof ApiError && (cause.code === BATCH_NOT_FOUND || cause.kind === 'notFound'))
    return { kind: 'notFound' };
  return { kind: 'message', message: LOAD_FAILED };
}

/** `Content-Disposition` 의 filename. 없거나 이상하면 묶음 ID 로 만든다 */
export function pickingListFilename(disposition: string | null, batchId: string): string {
  const match = disposition?.match(/filename="?([\w.-]+)"?/);
  return match?.[1] ?? `picking-list-${batchId}.csv`;
}

/**
 * 피킹 리스트 CSV(#739). 누를 때마다 서버가 권한을 다시 보고 파일을 만든다(링크 발급 · 보관 없음).
 * 200 CSV 는 파일로, 그 밖은 JSON 봉투로 풀어 `ApiError` 를 던진다. 파일에는 받는 분 · 연락처 · 주소가 없다.
 */
export async function fetchPickingList(
  batchId: string,
  fetchImpl: typeof fetch = fetch,
): Promise<{ blob: Blob; filename: string }> {
  const response = await fetchImpl(pickingListPath(batchId), {
    headers: { accept: 'text/csv, application/json' },
    credentials: 'same-origin',
    cache: 'no-store',
  }).catch(() => {
    throw new ApiError('network', null, null, null);
  });
  const type = response.headers.get('content-type') ?? '';
  if (response.ok && type.startsWith('text/csv')) {
    return {
      blob: await response.blob(),
      filename: pickingListFilename(response.headers.get('content-disposition'), batchId),
    };
  }
  await unwrap<unknown>(response);
  // 200 인데 CSV 도 실패 봉투도 아니면 계약 밖 응답이다
  throw new ApiError('invalidResponse', response.status, null, null);
}
