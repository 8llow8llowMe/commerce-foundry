import { ApiError } from '@cf/api-client';
import { accessDeniedOf } from '@/lib/api-errors';
import type { SettlementMismatch } from './model';

/**
 * 대사 불일치 직접 해소(#221 · BE #219 PR3b) — `POST /api/v1/admin/settlements/mismatches/{mismatchId}/resolve` `{reason}`.
 * 운영자가 PG 정산서 등으로 직접 확인한 불일치를 "직접 확인 후 해소"로 닫는다. 권한은 `SETTLEMENT_MANAGE`(대표만)이고 정본은 서버다.
 * 멱등 키가 없다 — 서버가 버전 확인으로 겹친 요청을 막는다(이미 해결됨 409 `SETTLEMENT_006` · 먼저 바뀜 409 `SETTLEMENT_007`).
 * 그래서 화면도 자동으로 다시 보내지 않고, 결과를 모르면 목록을 다시 읽어 확인하게 한다.
 */
export const mismatchResolvePath = (mismatchId: string) =>
  `/api/v1/admin/settlements/mismatches/${encodeURIComponent(mismatchId)}/resolve`;

/** 직접 해소할 수 있는 상태 — BE `SettlementMismatchStatus.OPEN`(미해결) */
export const isOpenMismatch = (row: SettlementMismatch) => row.status.code === 'OPEN';

/** 서버 `SettlementMismatchResolveRequest.reason` `@Size(max = 500)` — Java `String#length` 와 같은 UTF-16 길이다 */
export const RESOLVE_REASON_MAX = 500;

export const RESOLVE_REASON_REQUIRED = '해소 사유를 적어 주세요.';
export const RESOLVE_REASON_TOO_LONG = `해소 사유는 ${RESOLVE_REASON_MAX}자 이하로 적어 주세요.`;
export const RESOLVE_REASON_INVALID_CHARACTER =
  '해소 사유에는 줄바꿈 · 탭 같은 제어 문자나 보이지 않는 서식 문자를 쓸 수 없습니다.';

/** 서버 `@Pattern("[^\\p{Cc}\\p{Cs}\\p{Cf}\\p{Zl}\\p{Zp}]*")` 의 금지 문자 — 400 `SETTLEMENT_117` */
const FORBIDDEN_CHARACTER = /[\p{Cc}\p{Cs}\p{Cf}\p{Zl}\p{Zp}]/u;

/**
 * 보낼 사유. 서버는 검증 전에 앞뒤 공백(전각 포함, `String#strip`)을 뺀다. JS `trim` 은 그 공백을 모두 빼므로 공백만인 사유는 빈 값이 된다
 * (NBSP 처럼 서버가 남기는 문자도 빼지만 앞뒤에 붙은 것뿐이라 뜻이 바뀌지 않는다).
 */
export const normalizeResolveReason = (reason: string) => reason.trim();

/** 보내기 전 확인. 문제가 없으면 null — 서버가 다시 검사한다(정본은 서버 `SETTLEMENT_115` · `116` · `117`) */
export function resolveReasonError(reason: string): string | null {
  const value = normalizeResolveReason(reason);
  if (value === '') return RESOLVE_REASON_REQUIRED;
  if (value.length > RESOLVE_REASON_MAX) return RESOLVE_REASON_TOO_LONG;
  if (FORBIDDEN_CHARACTER.test(value)) return RESOLVE_REASON_INVALID_CHARACTER;
  return null;
}

export const RESOLVE_DONE = '불일치를 해소했습니다.';
/** 해소 요청을 보내는 중에 화면을 떠나려 할 때 묻는 문구 — 서버는 처리하지만 결과 안내를 볼 수 없다 */
export const RESOLVE_LEAVE =
  '직접 해소 요청을 보내는 중입니다. 지금 이동하면 해소 결과 안내를 볼 수 없습니다. 이동한 뒤에는 대사 불일치 목록에서 상태를 확인해 주세요. 그래도 이동할까요?';
export const RESOLVE_UNKNOWN =
  '해소 결과를 확인하지 못했습니다. 목록을 다시 불러와 상태를 확인해 주세요.';
/**
 * 쓰기 401 — 입력한 사유를 지키려고 로그인 화면으로 보내지 않는다(`SESSION_EXPIRED_ON_SAVE` 와 같은 규칙).
 * 401 은 서버가 처리하지 않은 요청이라 다시 로그인한 뒤 다시 눌러도 안전하다.
 */
export const RESOLVE_SESSION_EXPIRED =
  '로그인이 만료되어 해소하지 못했습니다. 입력한 사유는 그대로 두었습니다. 새 탭에서 어드민에 다시 로그인한 뒤 다시 눌러 주세요.';

export type ResolveFailure =
  /** 사유 규칙 400(`SETTLEMENT_115` ~ `117`) — 사유 칸 아래에 서버 문구. 입력을 그대로 두고 고쳐 다시 보낸다 */
  | { kind: 'reason'; message: string }
  /** 서버가 처리하지 않은 실패(쓰기 401 · 429 · 사유가 아닌 400) — 입력을 그대로 두고 패널 전체 오류로 보인다 */
  | { kind: 'form'; message: string }
  /** 403 — 공통 403 안내(`AccessNotice`) */
  | { kind: 'access' }
  /** 404 · 409 — 화면이 서버와 어긋났다. 서버 문구 + 목록 다시 불러오기 */
  | { kind: 'stale'; message: string }
  /** 결과 모름(연결 끊김 · 5xx · 봉투 아님 · 응답 모양 이상) — 다시 보내기보다 목록 확인을 먼저 안내한다 */
  | { kind: 'unknown'; message: string };

/** 사유 칸에 붙이는 400 — 사유 없음 · 500자 초과 · 금지 문자 */
const REASON_CODES = new Set(['SETTLEMENT_115', 'SETTLEMENT_116', 'SETTLEMENT_117']);

/** 직접 해소 실패 → 화면 처리 */
export function resolveFailure(cause: unknown): ResolveFailure {
  const denied = accessDeniedOf(cause);
  if (denied === 'unauthorized') return { kind: 'form', message: RESOLVE_SESSION_EXPIRED };
  if (denied === 'forbidden') return { kind: 'access' };
  if (!(cause instanceof ApiError)) return { kind: 'unknown', message: RESOLVE_UNKNOWN };
  if (cause.status === 400)
    // 그 밖의 400(아이디 형식 `SETTLEMENT_114` · 본문 형식 · 코드 없음 · 봉투 아님)은 사유가 틀린 것이 아니다 — 서버가 처리하지 않았으니 입력은 둔다
    return cause.code !== null && REASON_CODES.has(cause.code)
      ? { kind: 'reason', message: cause.message }
      : { kind: 'form', message: cause.message };
  if (cause.status === 404 || cause.status === 409)
    return { kind: 'stale', message: cause.message };
  // 요청 제한은 서비스에 닿지 않았다 — 입력을 두고 잠시 뒤 다시 누르게 한다(자동 재시도 금지).
  // 정산 쓰기는 게이트웨이 회원 단위 제한 대상이 아니라 Retry-After 쿨다운은 두지 않는다. 503 은 아래 결과 모름이다
  if (cause.kind === 'rateLimited') return { kind: 'form', message: cause.message };
  return { kind: 'unknown', message: RESOLVE_UNKNOWN };
}
