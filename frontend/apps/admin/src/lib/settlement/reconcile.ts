import { ApiError, apiFetch } from '@cf/api-client';
import { FORBIDDEN_INLINE } from '@/lib/api-errors';
import { addDays, isDateOnly, periodLength, seoulToday, type Period } from '@/lib/analytics/period';
import { isJobId } from '@/lib/job/detail';

/**
 * 정산 재대사 요청(#221 · BE #219 PR3c) — `POST /api/v1/admin/settlement-reconcile-jobs` `{from, to}`.
 * 지난 매출일(KST, 양 끝 포함)의 PG 정산 대사를 다시 돌리는 작업을 등록한다. 권한은 `SETTLEMENT_MANAGE`(대표만)이고 정본은 서버다.
 * 멱등 키가 없다 — 서버가 7일 묶음마다 진행 중 작업을 다시 돌려줘 같은 요청을 다시 보내도 작업이 늘지 않는다.
 * 진행 · 결과는 응답의 작업 아이디로 기존 작업 상세(`/jobs/{jobId}`)에서 본다.
 */
export const SETTLEMENT_RECONCILE_PATH = '/api/v1/admin/settlement-reconcile-jobs';

/** 시작일 하한 — 오늘(KST) − 90일. BE `SettlementCalendar#reconcilable` 과 같은 경계다 */
export const RECONCILE_LOOKBACK_DAYS = 90;
/** 서버가 기간을 끊는 묶음 크기(종료일부터 과거로). 화면은 예상 작업 수 안내에만 쓴다 */
export const RECONCILE_CHUNK_DAYS = 7;
/**
 * 상단 바 진행 표시에 더할 작업 수(최신 묶음부터). 추적 상한(`MAX_TRACKED_JOBS` 5)을 다 쓰면
 * 이 탭에서 지켜보던 다른 작업(매출 리포트 등)이 밀려나므로 일부만 더한다. 모든 작업은 결과 목록의 링크로 본다.
 */
export const RECONCILE_TRACK_LIMIT = 3;

export type ReconcileJob = { jobId: string; from: string; to: string };
export type ReconcileReceipt = { jobs: ReconcileJob[]; dayCount: number };

/** 고를 수 있는 매출일 범위. `latestDate` 는 화면이 받은 한국 시간 어제다(`parseSettlementQuery`) */
export function reconcileBounds(latestDate: string): { earliest: string; latest: string } {
  return { earliest: addDays(latestDate, 1 - RECONCILE_LOOKBACK_DAYS), latest: latestDate };
}

/**
 * 지금 시각의 한국 시간 어제. 화면이 받은 `latestDate` 는 그린 시각 기준이라 화면을 자정 넘게 열어 두면 하루 낡는다 —
 * 보내기 직전 검사와 실패 안내는 이 값으로 한다(입력 칸의 min · max 는 그린 값 그대로)
 */
export function currentLatestDate(now: Date = new Date()): string {
  return addDays(seoulToday(now), -1);
}

/** 예상 작업 수 — 확인 단계 안내용. 실제 수는 응답의 `jobs` 다 */
export function expectedJobCount(period: Period): number {
  return Math.ceil(periodLength(period) / RECONCILE_CHUNK_DAYS);
}

const validDate = (value: unknown): value is string =>
  isDateOnly(value) && !value.startsWith('0000-');

export const RECONCILE_PERIOD_MISSING = '시작일과 종료일을 모두 골라 주세요.';
export const RECONCILE_PERIOD_INVERTED = '시작일은 종료일 이전이거나 같은 날이어야 합니다.';
export const RECONCILE_PERIOD_FUTURE =
  '종료일은 한국 시간 기준 어제까지 고를 수 있습니다. 오늘 매출일은 아직 PG 정산 자료가 다 모이지 않았습니다.';
export const reconcileTooOldText = (earliest: string) =>
  `최근 ${RECONCILE_LOOKBACK_DAYS}일 안의 매출일만 다시 대사할 수 있습니다. 시작일을 ${earliest} 이후로 골라 주세요.`;

/** 화면을 그린 뒤 날짜가 바뀌었을 때 덧붙이는 안내 — 입력 칸의 고를 수 있는 범위가 낡았다 */
export const RECONCILE_REFRESH = '화면을 새로 고친 뒤 다시 요청해 주세요.';

export type ReconcilePeriodError = { message: string; fields: ('from' | 'to')[] };

/**
 * 보내기 전 기간 확인. 통과하면 null — 서버가 다시 검사한다(정본은 400 `SETTLEMENT_RECONCILE_100` ~ `105`).
 * `latestDate` 는 검사 시점의 한국 시간 어제(`currentLatestDate`)를 넘긴다. `fields` 는 오류를 붙일 입력 칸이다
 */
export function reconcilePeriodError(
  period: Period,
  latestDate: string,
): ReconcilePeriodError | null {
  const missing = (['from', 'to'] as const).filter((field) => !validDate(period[field]));
  if (missing.length > 0) return { message: RECONCILE_PERIOD_MISSING, fields: missing };
  if (period.from > period.to)
    return { message: RECONCILE_PERIOD_INVERTED, fields: ['from', 'to'] };
  const { earliest, latest } = reconcileBounds(latestDate);
  if (period.to > latest) return { message: RECONCILE_PERIOD_FUTURE, fields: ['to'] };
  if (period.from < earliest) return { message: reconcileTooOldText(earliest), fields: ['from'] };
  return null;
}

function isJob(value: unknown, period: Period): value is ReconcileJob {
  if (typeof value !== 'object' || value === null) return false;
  const { jobId, from, to } = value as Record<string, unknown>;
  return (
    typeof jobId === 'string' &&
    isJobId(jobId) &&
    validDate(from) &&
    validDate(to) &&
    from <= to &&
    period.from <= from &&
    to <= period.to
  );
}

/** 202 본문 확인 — 작업이 하나 이상이고 모두 요청 기간 안이며, 일수가 요청 기간과 같다. 순서는 보지 않는다(`requestSettlementReconcile` 가 정렬) */
export function isReconcileReceipt(value: unknown, period: Period): value is ReconcileReceipt {
  if (typeof value !== 'object' || value === null) return false;
  const { jobs, dayCount } = value as Record<string, unknown>;
  return (
    Array.isArray(jobs) &&
    jobs.length > 0 &&
    jobs.every((job) => isJob(job, period)) &&
    Number.isSafeInteger(dayCount) &&
    (dayCount as number) > 0 &&
    dayCount === periodLength(period)
  );
}

/**
 * 재대사 요청. 202 가 아니거나 본문 모양이 다르면 접수 여부를 모르는 것으로 본다(`invalidResponse`).
 * 작업은 종료일 내림차순(최신 묶음 먼저)으로 정렬해 돌려준다 — 계약도 그 순서지만 화면 번호 · 추적 대상이 순서에 기대지 않게 한다
 */
export async function requestSettlementReconcile(period: Period): Promise<ReconcileReceipt> {
  let status = 0;
  const data = await apiFetch<unknown>(
    SETTLEMENT_RECONCILE_PATH,
    { method: 'POST', json: { from: period.from, to: period.to } },
    async (input, init) => {
      const response = await fetch(input, init);
      status = response.status;
      return response;
    },
  );
  if (status !== 202 || !isReconcileReceipt(data, period))
    throw new ApiError('invalidResponse', status, null, null);
  const jobs = [...data.jobs].sort((a, b) => (a.to === b.to ? 0 : a.to < b.to ? 1 : -1));
  return { jobs, dayCount: data.dayCount };
}

export const RECONCILE_SESSION_EXPIRED =
  '로그인이 만료되어 요청하지 못했습니다. 고른 기간은 그대로 두었습니다. 새 탭에서 어드민에 다시 로그인한 뒤 다시 눌러 주세요.';
export const RECONCILE_DISABLED =
  '정산 대사가 꺼져 있어 요청하지 못했습니다. 정산 대사를 켠 뒤 다시 요청해 주세요.';
export const RECONCILE_OVERLAPPED =
  '같은 기간 요청이 동시에 겹쳤습니다. 다시 누르면 먼저 접수된 작업을 보여 드립니다.';
export const RECONCILE_RATE_LIMITED = '요청이 많습니다. 잠시 뒤 다시 눌러 주세요.';
export const RECONCILE_ENGINE_FAILED = '작업을 등록하지 못했습니다. 잠시 후 다시 요청해 주세요.';
export const RECONCILE_INVALID_PERIOD = '요청 기간을 확인해 주세요.';
export const RECONCILE_UNKNOWN =
  '요청 접수 여부를 확인하지 못했습니다. 작업 목록에서 정산 대사 작업이 접수됐는지 먼저 확인해 주세요. 같은 기간을 다시 요청해도 진행 중인 작업은 새로 만들지 않습니다.';

export type ReconcileFailure = {
  /**
   * - `retry`: 서버가 등록하지 않았다 — 기간을 그대로 두고 고치거나 다시 누른다(400 · 401 · 409 `002` · 503 `501` · 429)
   * - `blocked`: 다시 눌러도 같다(403 · 409 `001` 기능 꺼짐)
   * - `unknown`: 접수 여부를 모른다(연결 끊김 · 502 · 504 · 그 밖의 5xx · 응답 모양 이상) — 작업 목록 확인을 먼저 안내한다
   */
  kind: 'retry' | 'blocked' | 'unknown';
  message: string;
};

/**
 * 400 기간 규칙 — 코드별 운영자 문구. 시작일 하한(`105`)은 실패 시점의 오늘로 다시 계산한 날짜를 넣고
 * 새로 고침을 덧붙인다 — 화면을 그린 뒤 날짜가 바뀌어 입력 칸의 범위가 낡았을 수 있다
 */
function periodMessage(code: string | null, now: Date): string {
  switch (code) {
    case 'SETTLEMENT_RECONCILE_101':
    case 'SETTLEMENT_RECONCILE_102':
      return RECONCILE_PERIOD_MISSING;
    case 'SETTLEMENT_RECONCILE_103':
      return RECONCILE_PERIOD_INVERTED;
    case 'SETTLEMENT_RECONCILE_104':
      return RECONCILE_PERIOD_FUTURE;
    case 'SETTLEMENT_RECONCILE_105':
      return `${reconcileTooOldText(reconcileBounds(currentLatestDate(now)).earliest)} ${RECONCILE_REFRESH}`;
    default:
      return RECONCILE_INVALID_PERIOD;
  }
}

/** 재대사 요청 실패 → 화면 처리. 자동으로 다시 보내지 않는다. `now` 는 실패 시점이다 */
export function reconcileFailure(cause: unknown, now: Date = new Date()): ReconcileFailure {
  if (!(cause instanceof ApiError) || cause.kind === 'invalidResponse')
    return { kind: 'unknown', message: RECONCILE_UNKNOWN };
  // 401 은 입력을 지키려고 로그인 화면으로 보내지 않는다(`SESSION_EXPIRED_ON_SAVE` 와 같은 규칙) — 서버가 처리하지 않아 다시 눌러도 안전하다
  if (cause.status === 401) return { kind: 'retry', message: RECONCILE_SESSION_EXPIRED };
  if (cause.status === 403) return { kind: 'blocked', message: FORBIDDEN_INLINE };
  if (cause.status === 400) return { kind: 'retry', message: periodMessage(cause.code, now) };
  if (cause.status === 409 && cause.code === 'SETTLEMENT_RECONCILE_001')
    return { kind: 'blocked', message: RECONCILE_DISABLED };
  if (cause.status === 409 && cause.code === 'SETTLEMENT_RECONCILE_002')
    return { kind: 'retry', message: RECONCILE_OVERLAPPED };
  // 요청 하나가 한 트랜잭션이라 작업 엔진 오류(501)면 아무것도 등록되지 않았다
  if (cause.status === 503 && cause.code === 'SETTLEMENT_RECONCILE_501')
    return { kind: 'retry', message: RECONCILE_ENGINE_FAILED };
  // 요청 제한은 서비스에 닿지 않았다 — 잠시 뒤 다시 누르게 한다. 서버 문구 대신 고정 문구를 쓴다.
  // 정산 쓰기는 게이트웨이 회원 단위 제한 대상이 아니라 `Retry-After` 쿨다운은 두지 않는다(정산 해소 패널과 같다)
  if (cause.kind === 'rateLimited') return { kind: 'retry', message: RECONCILE_RATE_LIMITED };
  return { kind: 'unknown', message: RECONCILE_UNKNOWN };
}

/** 상단 바에 더할 작업 — 응답은 최신 묶음이 먼저다 */
export function jobsToTrack(receipt: ReconcileReceipt): string[] {
  return receipt.jobs.slice(0, RECONCILE_TRACK_LIMIT).map((job) => job.jobId);
}
