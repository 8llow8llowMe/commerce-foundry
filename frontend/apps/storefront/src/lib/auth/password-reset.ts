import { ApiError } from '@cf/api-client';
import type { Locale } from '@cf/ui';
import { rateLimitTextOf } from '@/lib/auth/rate-limit';
import type { Dictionary } from '@/lib/i18n/dictionaries';
import { withLocalePrefix, type LocaleTarget } from '@/lib/i18n/routing';

/**
 * 고객 비밀번호 재설정(#1880 · BE #1879 — `service/auth-service/docs/customer-password-reset.md`).
 * 메일 링크는 `PASSWORD_RESET_PAGE` 에 `#token=…` 을 붙여 온다. 토큰은 fragment 로만 오가고(서버 로그 · Referer 에 실리지 않는다)
 * 화면은 읽은 즉시 주소에서 지운 뒤 메모리에만 둔다. query 로 온 토큰은 읽지 않는다. 읽고 지우는 함수는 어드민과 함께 쓴다(`@cf/api-client`).
 */
export const PASSWORD_RESET_PAGE = '/password-reset';
export const PASSWORD_RESET_REQUEST_PAGE = '/password-reset/request';
/** 메일 요청 — 토큰이 없어 일반 BFF 프록시가 중계한다 */
export const PASSWORD_RESET_REQUEST_API = '/api/v1/auth/password-reset-requests';
/** 새 비밀번호 저장 — 전용 BFF 핸들러(`createPasswordResetHandler`) */
export const PASSWORD_RESET_API = '/api/v1/auth/password-reset';

export {
  readResetHash,
  RESET_HASH_SCRIPT,
  syncRouterAddress,
  takeResetToken,
} from '@cf/api-client';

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
