import { ApiError } from '@cf/api-client';
import { gatewayRequest } from '@cf/api-client/server';
import { cookies } from 'next/headers';
import { locale } from 'next/root-params';
import { authCookies } from './auth-cookies';
import { gatewayUrl } from './env';

export type ServerFetchOptions = {
  /**
   * 공개 · 사용자 무관 조회(메인 전시 등) — 인증 쿠키를 싣지 않는다. Next 데이터 캐시는 헤더까지 키로 쓰므로
   * 토큰을 실으면 사용자마다 캐시가 갈린다. 회원 API 에는 쓰지 않는다
   */
  anonymous?: boolean;
  /**
   * 누가 부르든 답이 같은 공개 조회 — 토큰이 401 로 거절되면 토큰 없이 한 번만 다시 부른다. 게이트웨이는 공개 경로여도
   * 막히거나 만료된 토큰을 거절해서, 그 쿠키가 남은 기기에서만 상품 화면이 오류로 보인다(#1941).
   * 회원에 따라 답이 달라지는 조회에는 쓰지 않는다 — 로그아웃 상태의 답이 회원 정보처럼 보인다. GET 에만 듣는다
   */
  publicRead?: boolean;
};

/**
 * Server Component 용. 재발급하지 않는다 — 401 이면 ApiError(unauthorized) 를 던진다(공개 조회는 `publicRead`).
 * 여기서는 쿠키를 지울 수 없다 — BFF 가 끝난 세션의 401 을 받았을 때 지운다.
 * 스토어 언어(app/[locale])를 Accept-Language 로 보낸다 — 상품명 등 다국어 응답은 BE(#20)가 이것으로 고른다.
 */
export async function serverFetch<T>(
  path: string,
  init?: RequestInit,
  options: ServerFetchOptions = {},
): Promise<T> {
  const headers = new Headers(init?.headers);
  if (!headers.has('accept-language')) headers.set('accept-language', await locale());
  const accessToken = options.anonymous
    ? null
    : ((await cookies()).get(authCookies.accessName)?.value ?? null);
  const send = (token: string | null) =>
    gatewayRequest<T>(path, { gatewayUrl, accessToken: token, init: { ...init, headers } });

  const retryable =
    options.publicRead && accessToken && (init?.method ?? 'GET').toUpperCase() === 'GET';
  if (!retryable) return send(accessToken);
  try {
    return await send(accessToken);
  } catch (cause) {
    if (!(cause instanceof ApiError) || cause.status !== 401) throw cause;
    return send(null);
  }
}
