import { ApiError, isSocialProvider, type SocialProvider } from '@cf/api-client';
import { rateLimitTextOf } from '@/lib/auth/rate-limit';
import {
  RELINK_LOGIN_PATH,
  SOCIAL_LINK_PAGE,
  isSocialOnlyAccount,
  readSocialAccounts,
  type SocialAccountList,
} from '@/lib/auth/social-link';
import type { Dictionary } from '@/lib/i18n/dictionaries';

/**
 * 일반 계정의 카카오 · 네이버 연결 해제(#1896 · BE #1895).
 * `POST {SOCIAL_ACCOUNTS_PATH}/{provider}/disconnection` 의 결과를 다음 화면으로 바꾼다. 해제되면 BE 가 모든 로그인을 끊으므로
 * 응답을 못 받은 뒤의 401 은 "이미 해제됨" 일 수도 "그대로" 일 수도 있다 — 해제됐다고 말하는 것은 `sessionsRevoked: true` 를 받았을 때뿐이다.
 */
export type UnlinkResult =
  /** 해제됐고 이 기기를 포함한 모든 로그인이 끊겼다 */
  | { kind: 'revoked' }
  /** 연결돼 있지 않던 제공자 — 로그인은 그대로다 */
  | { kind: 'notLinked'; accounts: SocialAccountList }
  /** 해제됐는지 모른다 — 다시 보내지 않고 다시 로그인해 목록으로 확인한다 */
  | { kind: 'unknown' };

/** 200 응답 `{ passwordEnabled, providers, sessionsRevoked }`. 모양이 다르거나 앞뒤가 맞지 않으면 결과를 모른다 */
export function unlinkResult(provider: SocialProvider, dataBody: unknown): UnlinkResult {
  if (typeof dataBody !== 'object' || dataBody === null) return { kind: 'unknown' };
  const { sessionsRevoked } = dataBody as Record<string, unknown>;
  if (sessionsRevoked === true) return { kind: 'revoked' };
  const accounts = readSocialAccounts(dataBody);
  if (sessionsRevoked === false && accounts && !accounts.providers.includes(provider)) {
    return { kind: 'notLinked', accounts };
  }
  return { kind: 'unknown' };
}

export type UnlinkFailure =
  | { kind: 'unknown' }
  /** 간편 로그인 전용 계정이다(409 AUTH_070) — 목록을 다시 읽는다 */
  | { kind: 'socialOnly'; message: string }
  /** 해제되지 않았다 — 폼에 남긴다 */
  | { kind: 'error'; message: string };

/**
 * 실패를 다음 화면으로. 401 · 5xx(`AUTH_013` · `BFF_002` 포함) · 연결 끊김 · 봉투가 아닌 응답은 결과를 모른다.
 * `AUTH_060` 은 503 이지만 해제 전에 거절한 것이라 연결도 로그인도 그대로다. 사전에 없는 코드는 일반 문구다(서버 문구를 보이지 않는다).
 */
export function unlinkFailure(cause: unknown, t: Dictionary['auth']): UnlinkFailure {
  if (!(cause instanceof ApiError)) return { kind: 'unknown' };
  const { errors, failed } = t.socialLink.unlink;
  const limited = rateLimitTextOf(cause, t);
  if (limited) return { kind: 'error', message: limited };
  if (cause.code !== 'AUTH_060' && isOutcomeUnknown(cause)) return { kind: 'unknown' };
  const code = cause.code ?? '';
  const fieldCode = cause.fieldErrors[0]?.code ?? '';
  const message = errors[code] || errors[fieldCode] || failed;
  return { kind: isSocialOnlyAccount(cause) ? 'socialOnly' : 'error', message };
}

function isOutcomeUnknown(cause: ApiError): boolean {
  return (
    cause.status === null ||
    cause.status === 401 ||
    cause.status >= 500 ||
    cause.kind === 'invalidResponse'
  );
}

/** 해제한 뒤 갈 로그인 화면 — 로그인하면 연결 화면으로 돌아온다 */
export function unlinkedLoginPath(provider: SocialProvider): string {
  return `${RELINK_LOGIN_PATH}&unlinked=${provider}`;
}

/** 로그인 화면이 해제 안내를 보일 제공자. 아는 제공자이고 연결 화면으로 돌아갈 때만이다 */
export function readUnlinkedProvider(unlinked: unknown, returnPath: string): SocialProvider | null {
  return returnPath === SOCIAL_LINK_PAGE && isSocialProvider(unlinked) ? unlinked : null;
}
