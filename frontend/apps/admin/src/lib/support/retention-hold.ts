import { ApiError } from '@cf/api-client';
import { isDateOnly } from '@/lib/analytics/period';
import { CONVERSATION_SESSION_CHANGED, conversationPath } from './conversations';

/**
 * 상담 본문 삭제 보류(#223 · BE #470). 계약 정본은 `backend/docs/support-conversation-guide.md` "대화별 보존 보류".
 * 사유는 고정 코드만 보낸다. 보이는 이름 · 설명은 서버 값을 쓰고, 아래 상수는 고르는 칸의 이름일 뿐이다.
 */

export const HOLD_REASONS = [
  ['CUSTOMER_DISPUTE', '고객 분쟁'],
  ['PAYMENT_DISPUTE', '결제 분쟁'],
  ['LEGAL_REQUEST', '법적 · 기관 요청'],
  ['INCIDENT_INVESTIGATION', '사고 조사'],
] as const;

export const RELEASE_REASONS = [
  ['REASON_ENDED', '보류 사유 종료'],
  ['PLACED_BY_MISTAKE', '잘못 등록'],
] as const;

export type HoldReason = (typeof HOLD_REASONS)[number][0];
export type ReleaseReason = (typeof RELEASE_REASONS)[number][0];

/** 보낼 쓰기. 풀 때는 화면이 보여 준 보류의 아이디로 푼다 */
export type HoldWrite =
  | { action: 'place'; reason: HoldReason }
  | { action: 'release'; holdId: string; reason: ReleaseReason };

export type HoldAction = HoldWrite['action'];

type CodeMetadata = { code: string; name: string; description: string };

export type RetentionHold = {
  holdId: string;
  reason: CodeMetadata;
  placedByMemberId: string;
  placedAt: string;
  release: { reason: CodeMetadata; releasedByMemberId: string; releasedAt: string } | null;
};

export type RetentionHolds = {
  /** 이미 지운 메시지가 하나라도 있다. 보류해도 되살아나지 않는다 */
  contentErased: boolean;
  activeHold: RetentionHold | null;
  /** 걸려 있는 것까지 포함한 전체 이력(최근순) */
  holds: RetentionHold[];
};

export function retentionHoldsPath(conversationId: string): string {
  return `${conversationPath(conversationId)}/retention-holds`;
}

export function holdWritePath(conversationId: string, write: HoldWrite): string {
  const path = retentionHoldsPath(conversationId);
  return write.action === 'place' ? path : `${path}/${encodeURIComponent(write.holdId)}/release`;
}

// ---- 응답 파서 ----

function record(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function id(value: unknown): value is string {
  return typeof value === 'string' && /^[1-9]\d{0,18}$/.test(value);
}

function utcInstant(value: unknown): value is string {
  return (
    typeof value === 'string' &&
    /^\d{4}-\d{2}-\d{2}T(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d{1,9})?Z$/.test(value) &&
    isDateOnly(value.slice(0, 10))
  );
}

/** 모르는 코드여도 서버 이름을 보이므로 코드 목록과 대조하지 않는다 */
function reasonOf(value: unknown): CodeMetadata | null {
  if (
    !record(value) ||
    typeof value.code !== 'string' ||
    typeof value.name !== 'string' ||
    value.name.trim() === '' ||
    typeof value.description !== 'string'
  ) {
    return null;
  }
  return { code: value.code, name: value.name, description: value.description };
}

function parseHold(value: unknown): RetentionHold | null {
  if (!record(value)) return null;
  const reason = reasonOf(value.reason);
  if (
    !id(value.holdId) ||
    !reason ||
    !id(value.placedByMemberId) ||
    !utcInstant(value.placedAt) ||
    value.release === undefined
  ) {
    return null;
  }
  const hold = {
    holdId: value.holdId,
    reason,
    placedByMemberId: value.placedByMemberId,
    placedAt: value.placedAt,
  };
  if (value.release === null) return { ...hold, release: null };
  if (!record(value.release)) return null;
  const releaseReason = reasonOf(value.release.reason);
  const { releasedByMemberId, releasedAt } = value.release;
  if (!releaseReason || !id(releasedByMemberId) || !utcInstant(releasedAt)) return null;
  return { ...hold, release: { reason: releaseReason, releasedByMemberId, releasedAt } };
}

/**
 * 조회 · 걸기 · 풀기가 함께 쓰는 응답. 다른 상담이거나 모양이 다르면 null 이다.
 * `activeHold` 와 이력이 서로 어긋나도 null 이다 — 걸린 보류를 "보류 없음"으로 보이지 않게.
 */
export function parseRetentionHolds(body: unknown, conversationId: string): RetentionHolds | null {
  if (
    !record(body) ||
    body.conversationId !== conversationId ||
    typeof body.contentErased !== 'boolean' ||
    !Array.isArray(body.holds)
  ) {
    return null;
  }
  const holds: RetentionHold[] = [];
  for (const value of body.holds as unknown[]) {
    const hold = parseHold(value);
    if (!hold) return null;
    holds.push(hold);
  }
  const activeHold = body.activeHold === null ? null : parseHold(body.activeHold);
  if (body.activeHold !== null && (!activeHold || activeHold.release)) return null;
  const unreleased = holds.filter((hold) => !hold.release);
  if (unreleased.length !== (activeHold ? 1 : 0) || unreleased[0]?.holdId !== activeHold?.holdId) {
    return null;
  }
  return { contentErased: body.contentErased, activeHold, holds };
}

/** 응답이 보낸 쓰기의 결과를 담고 있는지. 아니면 성공으로 안내하지 않는다 */
export function confirmsHoldWrite({ activeHold, holds }: RetentionHolds, write: HoldWrite) {
  return write.action === 'place'
    ? activeHold?.reason.code === write.reason
    : holds.some(
        (hold) => hold.holdId === write.holdId && hold.release?.reason.code === write.reason,
      );
}

// ---- 실패 ----

/** 대화가 없거나 이 운영자가 읽을 수 없는 대화. 그 밖의 404 와 가른다 */
const CONVERSATION_MISSING = 'SUPPORT_010';

export type HoldReadFailure =
  | { kind: 'unauthorized'; sessionChanged: boolean }
  | { kind: 'missing' }
  | { kind: 'forbidden' }
  | { kind: 'rateLimited'; retryAfterSec: number | null }
  | { kind: 'failed' };

/** 상세 전체가 처리할 것(로그인 · 상담 없음)과 이 영역 안에서만 보일 것을 가른다 */
export function holdReadFailure(cause: unknown): HoldReadFailure {
  if (!(cause instanceof ApiError)) return { kind: 'failed' };
  if (cause.kind === 'unauthorized') {
    return { kind: 'unauthorized', sessionChanged: cause.code === CONVERSATION_SESSION_CHANGED };
  }
  if (cause.status === 404 && cause.code === CONVERSATION_MISSING) return { kind: 'missing' };
  if (cause.kind === 'forbidden') return { kind: 'forbidden' };
  if (cause.kind === 'rateLimited') {
    return { kind: 'rateLimited', retryAfterSec: cause.retryAfterSec };
  }
  return { kind: 'failed' };
}

export type RetentionHoldFailure =
  | { kind: 'unauthorized'; sessionChanged: boolean }
  | { kind: 'missing' }
  | { kind: 'forbidden' }
  | { kind: 'rateLimited'; retryAfterSec: number | null; message: string }
  /** 화면이 아는 보류 상태가 옛것이다. 폼을 닫고 다시 읽는다 */
  | { kind: 'stale'; message: string }
  | { kind: 'field'; message: string }
  /** 저장되지 않았다. 폼과 고른 사유를 둔다 */
  | { kind: 'rejected'; message: string }
  /** 저장됐는지 모른다. 자동으로 다시 보내지 않고 다시 읽는다 */
  | { kind: 'unknown'; message: string };

const CONFLICT: Record<HoldAction, string> = {
  place:
    '이미 다른 사유로 보류되어 있습니다. 사유를 바꾸려면 지금 걸린 보류를 풀고 다시 걸어 주세요.',
  release: '이미 다른 사유로 풀린 보류입니다. 아래 최신 보류 상태를 확인해 주세요.',
};

export const HOLD_RESULT_UNKNOWN =
  '결과를 확인하지 못했습니다. 아래 보류 상태를 확인하고, 바뀌지 않았으면 잠시 뒤 새로고침해 주세요.';

/** 걸기 · 풀기 실패를 화면 처리로 가른다 */
export function retentionHoldFailure(action: HoldAction, cause: unknown): RetentionHoldFailure {
  const unknown = { kind: 'unknown', message: HOLD_RESULT_UNKNOWN } as const;
  if (!(cause instanceof ApiError) || cause.kind === 'invalidResponse') return unknown;
  const { status, code } = cause;
  if (cause.kind === 'unauthorized') {
    return { kind: 'unauthorized', sessionChanged: code === CONVERSATION_SESSION_CHANGED };
  }
  if (cause.kind === 'forbidden') return { kind: 'forbidden' };
  if (cause.kind === 'rateLimited') {
    return {
      kind: 'rateLimited',
      retryAfterSec: cause.retryAfterSec,
      message: '요청이 많습니다. 잠시 후 다시 시도해 주세요.',
    };
  }
  if (status === 409 && code === 'SUPPORT_032') return { kind: 'stale', message: CONFLICT[action] };
  // 낙관 충돌. 대화를 먼저 잠그므로 거의 없지만, 저장되지 않았고 아는 상태가 옛것이다
  if (status === 409 && code === 'SUPPORT_013') {
    return {
      kind: 'stale',
      message: '그사이 상담이 바뀌어 저장하지 못했습니다. 아래 최신 보류 상태를 확인해 주세요.',
    };
  }
  if (status === 409 && code === 'SUPPORT_012') {
    return {
      kind: 'rejected',
      message: '다른 처리와 겹쳐 저장하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    };
  }
  if (status === 404 && code === CONVERSATION_MISSING) return { kind: 'missing' };
  if (status === 404 && code === 'SUPPORT_033') {
    return {
      kind: 'stale',
      message: '이 상담의 보류가 아닙니다. 아래 최신 보류 상태를 확인해 주세요.',
    };
  }
  // fieldErrors 의 칸 이름은 `request` 라 코드로 가른다
  if (status === 400 && (code === 'SUPPORT_135' || code === 'SUPPORT_136')) {
    return { kind: 'field', message: '사유를 다시 선택해 주세요.' };
  }
  if (status !== null && status >= 400 && status < 500) {
    return { kind: 'rejected', message: cause.message };
  }
  return unknown;
}
