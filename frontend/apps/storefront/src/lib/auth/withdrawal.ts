import { ApiError } from '@cf/api-client';
import type { MemberProfile } from '@/lib/account/types';
import { rateLimitTextOf } from '@/lib/auth/rate-limit';
import { readSocialAccounts, type SocialAccountList } from '@/lib/auth/social-link';
import type { Dictionary } from '@/lib/i18n/dictionaries';

/**
 * 회원 탈퇴(#884 · #1935). `GET` 은 가능 여부 미리보기, `POST` 는 실행(전용 BFF 핸들러 `createWithdrawalHandler`)이다.
 * 되돌릴 수 없고 서버가 "이미 탈퇴함" 을 성공으로 답하지 않으므로, 탈퇴했다고 말하는 것은 `withdrawnAt` 을 받았을 때뿐이다.
 */
export const WITHDRAWAL_API = '/api/v1/members/me/withdrawal';
/** 탈퇴할 계정을 읽는 곳 */
export const MEMBER_API = '/api/v1/members/me';
/** 완료 화면(언어 접두어 없는 앱 경로). 로그인이 필요 없다 */
export const WITHDRAWAL_COMPLETE_PAGE = '/withdrawal/complete';
export const PROFILE_PAGE = '/mypage/profile';
/** 다시 로그인한 뒤 회원 정보 화면에서 이어 간다 */
export const WITHDRAWAL_LOGIN_PATH = `/login?next=${encodeURIComponent(PROFILE_PAGE)}`;
/** 탈퇴 응답을 기다리는 한도 — 넘으면 결과를 모르는 것으로 본다 */
export const WITHDRAWAL_TIMEOUT_MS = 30_000;

const BLOCKER_CODES = [
  'ORDER_IN_PROGRESS',
  'ORDER_AWAITING_PURCHASE_CONFIRMATION',
  'CLAIM_IN_PROGRESS',
  'REFUND_UNRESOLVED',
] as const;

type BlockerCode = (typeof BLOCKER_CODES)[number];
export type WithdrawalBlocker = { code: BlockerCode; count: number };
export type WithdrawalPreviewResult =
  /** `enabled`: 서버가 탈퇴 실행을 켰다. 응답이 정확히 `true` 일 때만이다 — 칸이 없거나 다른 값이면 꺼짐이다 */
  { status: 'eligible'; enabled: boolean } | { status: 'blocked'; blockers: WithdrawalBlocker[] };

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isBlockerCode(value: unknown): value is BlockerCode {
  return BLOCKER_CODES.some((code) => code === value);
}

/** 미리보기 `{ enabled, withdrawable, blockers }`. 모양이 다르거나 앞뒤가 맞지 않으면 null */
export function readWithdrawalPreview(value: unknown): WithdrawalPreviewResult | null {
  if (
    !isRecord(value) ||
    typeof value.withdrawable !== 'boolean' ||
    !Array.isArray(value.blockers)
  ) {
    return null;
  }
  if (value.withdrawable !== (value.blockers.length === 0)) return null;

  const blockers: WithdrawalBlocker[] = [];
  for (const item of value.blockers as unknown[]) {
    if (!isRecord(item) || !isRecord(item.reason)) return null;
    const { code } = item.reason;
    const { count } = item;
    if (
      !isBlockerCode(code) ||
      typeof count !== 'number' ||
      !Number.isSafeInteger(count) ||
      count < 1
    ) {
      return null;
    }
    if (blockers.some((blocker) => blocker.code === code)) return null;
    blockers.push({ code, count });
  }

  return value.withdrawable
    ? { status: 'eligible', enabled: value.enabled === true }
    : { status: 'blocked', blockers };
}

/** 탈퇴할 계정. 화면에 이메일을 보이고, 요청에는 이 아이디를 실어 BFF 가 토큰의 회원과 대조한다 */
export type WithdrawalMember = Pick<MemberProfile, 'memberId' | 'email'>;

export function readWithdrawalMember(value: unknown): WithdrawalMember | null {
  if (!isRecord(value)) return null;
  const { memberId, email } = value;
  if (typeof memberId !== 'string' || typeof email !== 'string' || !memberId || !email) return null;
  return { memberId, email };
}

/** 계정 종류. 되돌릴 수 없는 일이라 `passwordEnabled` 가 없으면 추측하지 않는다(`readSocialAccounts` 는 비밀번호 계정으로 본다) */
export function readWithdrawalAccounts(value: unknown): SocialAccountList | null {
  return isRecord(value) && typeof value.passwordEnabled === 'boolean'
    ? readSocialAccounts(value)
    : null;
}

/** 200 응답 `{ withdrawnAt }`. 모양이 다르면 탈퇴했다고 하지 않는다 */
export function isWithdrawn(dataBody: unknown): boolean {
  return isRecord(dataBody) && typeof dataBody.withdrawnAt === 'string';
}

export type WithdrawalFailure =
  /** 탈퇴했는지 모른다 — 다시 보내지 않고 다시 로그인해 확인한다 */
  | { kind: 'unknown' }
  /** 간편 로그인 전용 계정이 최근 로그인을 증명하지 못했다(AUTH_073) */
  | { kind: 'relogin' }
  /** 막는 사유가 생겼다(AUTH_072) — 미리보기를 다시 읽는다 */
  | { kind: 'blocked' }
  /** 계정 종류가 화면이 아는 것과 다르다 — 계정 종류부터 다시 읽는다 */
  | { kind: 'accountChanged' }
  /** 화면이 보인 계정과 지금 로그인한 계정이 다르다(BFF_008) — 보내지 않았다. 단계를 닫는다 */
  | { kind: 'sessionChanged' }
  /** 기능이 꺼져 있다(AUTH_071) */
  | { kind: 'disabled' }
  /** 탈퇴하지 않았다 — 단계에 남는다. `field` 면 비밀번호 칸의 오류다 */
  | { kind: 'error'; field: boolean; message: string };

/** 5xx 지만 아무것도 바꾸지 않았다고 계약이 정한 코드 */
const UNCHANGED_5XX = ['AUTH_060', 'AUTH_065', 'AUTH_071'];
const PASSWORD_CODES = ['AUTH_058', 'AUTH_105'];

/**
 * 실패를 다음 화면으로. 401 · 404 · 표에 없는 5xx(`AUTH_013` · `AUTH_075` · `BFF_002` 포함) · 연결 끊김 · 시간 초과 ·
 * 봉투가 아닌 응답은 이미 탈퇴했을 수 있어 결과를 모른다. 사전에 없는 코드는 일반 문구다(서버 문구를 보이지 않는다).
 */
export function withdrawalFailure(
  cause: unknown,
  passwordEnabled: boolean,
  dict: Pick<Dictionary, 'auth' | 'account'>,
): WithdrawalFailure {
  if (!(cause instanceof ApiError)) return { kind: 'unknown' };
  const { errors, failed } = dict.account.withdrawal.run;
  const limited = rateLimitTextOf(cause, dict.auth);
  if (limited) return { kind: 'error', field: false, message: limited };

  const codes = [cause.code ?? '', ...cause.fieldErrors.map((item) => item.code)];
  const has = (...expected: string[]) => expected.some((code) => codes.includes(code));
  if (!has(...UNCHANGED_5XX) && isOutcomeUnknown(cause)) return { kind: 'unknown' };
  if (has('BFF_008')) return { kind: 'sessionChanged' };
  if (has('AUTH_071')) return { kind: 'disabled' };
  if (has('AUTH_072')) return { kind: 'blocked' };
  if (has('AUTH_004')) return { kind: 'accountChanged' };
  // 비밀번호 칸이 없는데 비밀번호가 틀렸다거나, 비밀번호 계정인데 최근 로그인을 묻는다면 계정 종류가 바뀐 것이다
  if (has('AUTH_073')) return { kind: passwordEnabled ? 'accountChanged' : 'relogin' };
  const field = has(...PASSWORD_CODES);
  if (field && !passwordEnabled) return { kind: 'accountChanged' };
  const known = codes.find((code) => errors[code]);
  return { kind: 'error', field, message: (known && errors[known]) || failed };
}

function isOutcomeUnknown(cause: ApiError): boolean {
  return (
    cause.status === null ||
    cause.status === 401 ||
    cause.status === 404 ||
    cause.status >= 500 ||
    cause.kind === 'invalidResponse'
  );
}

/**
 * 방금 이 탭에서 보낸 탈퇴의 결과. 완료 화면(`WITHDRAWAL_COMPLETE_PAGE`)은 주소만 열어도 보이므로 이 표시가 있을 때만 결과를 말한다.
 * `unknown` 은 보내는 동안 탈퇴 화면을 떠나 그 자리에서 알리지 못한 "결과를 모름" 이다.
 * 모듈 메모리에만 둔다 — 주소 · storage · 쿠키에 남기지 않는다. 새로 고치거나 완료 화면을 떠나면 사라진다.
 */
export type WithdrawalResult = 'withdrawn' | 'unknown';
let resultInThisTab: WithdrawalResult | null = null;

export function markWithdrawalResult(result: WithdrawalResult | null): void {
  resultInThisTab = result;
}

export function recentWithdrawalResult(): WithdrawalResult | null {
  return resultInThisTab;
}
