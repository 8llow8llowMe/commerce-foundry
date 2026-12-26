import { ApiError } from '@cf/api-client';
import type { Locale } from '@cf/ui';
import { rateLimitTextOf } from '@/lib/auth/rate-limit';
import type { Dictionary } from '@/lib/i18n/dictionaries';
import { withLocalePrefix, type LocaleTarget } from '@/lib/i18n/routing';

/**
 * 고객 비밀번호 재설정(#1880 · BE #1879 — `service/auth-service/docs/customer-password-reset.md`).
 * 메일 링크는 `PASSWORD_RESET_PAGE` 에 `#token=…` 을 붙여 온다. 토큰은 fragment 로만 오가고(서버 로그 · Referer 에 실리지 않는다)
 * 화면은 읽은 즉시 주소에서 지운 뒤 메모리에만 둔다. query 로 온 토큰은 읽지 않는다.
 */
export const PASSWORD_RESET_PAGE = '/password-reset';
export const PASSWORD_RESET_REQUEST_PAGE = '/password-reset/request';
/** 메일 요청 — 토큰이 없어 일반 BFF 프록시가 중계한다 */
export const PASSWORD_RESET_REQUEST_API = '/api/v1/auth/password-reset-requests';
/** 새 비밀번호 저장 — 전용 BFF 핸들러(`createPasswordResetHandler`) */
export const PASSWORD_RESET_API = '/api/v1/auth/password-reset';

// 서버가 만드는 토큰은 256비트 난수의 base64url 43자다. 모양이 다르면 보내지 않는다
const TOKEN_PATTERN = /^[A-Za-z0-9_-]{43}$/;

/** `#token=…` 을 읽는다. token 이 아예 없으면 null, 있는데 모양이 다르면(잘린 주소) `{ token: null }` */
export function readResetHash(hash: string): { token: string | null } | null {
  const token = new URLSearchParams(hash.replace(/^#/, '')).get('token');
  if (token === null) return null;
  return { token: TOKEN_PATTERN.test(token) ? token : null };
}

type ResetWindow = {
  location: Pick<Location, 'hash' | 'pathname' | 'search'>;
  history: Pick<History, 'state' | 'replaceState'>;
  /** `RESET_HASH_SCRIPT` 가 주소에서 떼어 둔 fragment. 화면이 읽는 즉시 지운다 */
  __cfResetHash?: string;
};

/**
 * 문서를 읽는 중에(하이드레이션 전) 토큰을 주소에서 떼는 인라인 스크립트. Next App Router 는 시작할 때의 주소를 fragment 까지
 * 내부 상태(canonicalUrl)와 경로 캐시에 둔다 — 화면이 나중에 주소만 지우면 `router.refresh()` 가 토큰을 주소에 다시 쓰고, 경로 캐시는
 * 이 화면으로 다시 이동할 때 되살린다. 라우터가 시작하기 전에 떼면 둘 다 토큰을 보지 못한다.
 * 값은 화면이 마운트될 때까지만 window 에 두고 `takeResetToken` 이 읽으며 지운다.
 */
export const RESET_HASH_SCRIPT =
  "if(/[#&]token=/.test(location.hash)){window.__cfResetHash=location.hash;history.replaceState(null,'',location.pathname+location.search)}";

/** 토큰을 읽고 그 자리에서 지운다 — 주소의 fragment(기록을 늘리지 않는다)가 먼저고, 없으면 스크립트가 떼어 둔 값. 둘 다 없으면 null */
export function takeResetToken(target: ResetWindow): { token: string | null } | null {
  const { location, history } = target;
  const early = readResetHash(target.__cfResetHash ?? '');
  delete target.__cfResetHash;
  const found = readResetHash(location.hash);
  if (!found) return early;
  history.replaceState(history.state, '', location.pathname + location.search);
  return found;
}

/**
 * Next 라우터가 아는 주소를 지운 주소로 맞춘다 — 열린 탭에서 hash 만 바뀌어 토큰이 왔거나 `RESET_HASH_SCRIPT` 가 돌지 못했을 때를 위해서다.
 * 라우터가 감싼 `replaceState` 에 라우터 상태가 아닌 값(null)을 넘겨야 내부 주소까지 바뀐다(history 상태는 라우터가 이어 붙인다).
 * 감싸기는 라우터의 effect 가 하고 화면의 첫 effect 보다 늦으므로, 화면은 effect 가 끝난 뒤에 부른다.
 */
export function syncRouterAddress({
  location,
  history,
}: Pick<ResetWindow, 'location' | 'history'>): void {
  if (readResetHash(location.hash)) return;
  history.replaceState(null, '', location.pathname + location.search + location.hash);
}

/**
 * 같은 화면을 다른 언어로 연다. 언어마다 루트 레이아웃이 달라 문서를 새로 받으므로 토큰을 fragment 로 넘기고, 도착한 화면이 다시 읽고 지운다.
 * 기록을 늘리지 않게 replace 만 쓴다. 링크의 href 로는 만들지 않는다(주소 복사 · 새 탭으로 토큰이 나가지 않게).
 */
export function openResetInLocale(
  location: Pick<Location, 'search' | 'replace'>,
  target: LocaleTarget,
  token: string,
): void {
  const path = withLocalePrefix(target.prefix, PASSWORD_RESET_PAGE);
  location.replace(`${target.origin}${path}${location.search}#token=${token}`);
}

/** 완료 응답 `{ socialAccountsUnlinked: true | false }`(BE #1894)의 소셜 연결 해제 여부. 정확히 true 일 때만 해제됐다고 본다 */
export function socialAccountsUnlinked(dataBody: unknown): boolean {
  return (
    typeof dataBody === 'object' &&
    dataBody !== null &&
    (dataBody as Record<string, unknown>).socialAccountsUnlinked === true
  );
}

/** 폼에 남는 오류. field 는 요청 화면의 이메일, 재설정 화면의 새 비밀번호 칸이다 */
export type ResetFormErrors = { form: string[]; field: string[] };

export type ResetFailure =
  /** 링크를 더 쓸 수 없다 — 만료 · 위조 · 재사용 · 다른 변경과 겹침 · 토큰 없음을 구분하지 않는다 */
  | { kind: 'spent' }
  /** 바뀌었는지 모른다 — 같은 링크로 다시 보내지 않는다 */
  | { kind: 'unknown' }
  /** 기능이 꺼져 있다 */
  | { kind: 'disabled' }
  | { kind: 'errors'; errors: ResetFormErrors };

const SPENT_CODES = new Set(['AUTH_066', 'AUTH_069', 'AUTH_166']);

const formError = (message: string): { kind: 'errors'; errors: ResetFormErrors } => ({
  kind: 'errors',
  errors: { form: [message], field: [] },
});

/** 칸 오류. 문구는 가입 폼과 같은 코드별 사전이고, 없는 코드는 국문만 서버 문구를 쓴다(영문 화면에 서버 국문을 보이지 않는다) */
function fieldErrors(
  cause: ApiError,
  field: string,
  t: Dictionary['auth'],
  locale: Locale,
  fallback: string,
): { kind: 'errors'; errors: ResetFormErrors } {
  const own = cause.fieldErrors.filter((item) => item.field === field);
  return {
    kind: 'errors',
    errors: {
      field: own.map(
        (item) =>
          (item.code && t.errors[item.code]) || (locale === 'ko' ? item.message : t.fieldInvalid),
      ),
      form: own.length < cause.fieldErrors.length ? [fallback] : [],
    },
  };
}

/**
 * 새 비밀번호 저장 실패를 다음 화면으로. 토큰 확인 전 거절(429 AUTH_067)과 칸 오류, 저장소 장애(503 AUTH_013 — 바뀌지 않았다)는 폼에 남긴다.
 * 연결이 끊겼거나(BFF_002 포함) 5xx · 봉투가 아닌 응답은 바뀌었는지 알 수 없다.
 */
export function resetFailure(cause: unknown, t: Dictionary['auth'], locale: Locale): ResetFailure {
  if (!(cause instanceof ApiError)) return { kind: 'unknown' };
  const limited = rateLimitTextOf(cause, t);
  if (limited) return formError(limited);
  const codes = [cause.code, ...cause.fieldErrors.map((item) => item.code)];
  if (codes.some((code) => code !== null && SPENT_CODES.has(code))) return { kind: 'spent' };
  if (cause.code === 'AUTH_068') return { kind: 'disabled' };
  if (cause.code === 'AUTH_013') return formError(t.passwordReset.storeUnavailable);
  if (cause.fieldErrors.length > 0) {
    return fieldErrors(cause, 'newPassword', t, locale, t.passwordReset.failed);
  }
  if (cause.kind === 'network' || cause.kind === 'invalidResponse' || (cause.status ?? 0) >= 500) {
    return { kind: 'unknown' };
  }
  return formError(t.passwordReset.failed);
}

/** 재설정 메일 요청 실패. 가입 여부는 응답에도 없다 — 형식 오류 · 요청 제한 · 기능 꺼짐 · 다시 시도만 나눈다 */
export function resetRequestFailure(
  cause: unknown,
  t: Dictionary['auth'],
  locale: Locale,
): { kind: 'disabled' } | { kind: 'errors'; errors: ResetFormErrors } {
  if (!(cause instanceof ApiError)) return formError(t.passwordReset.requestFailed);
  const limited = rateLimitTextOf(cause, t);
  if (limited) return formError(limited);
  if (cause.code === 'AUTH_068') return { kind: 'disabled' };
  if (cause.fieldErrors.length > 0) {
    return fieldErrors(cause, 'email', t, locale, t.passwordReset.requestFailed);
  }
  return formError(t.passwordReset.requestFailed);
}
