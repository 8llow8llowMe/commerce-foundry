import { isSocialProvider } from '@cf/api-client';
import { NextResponse, type NextRequest } from 'next/server';
import { previewFramePolicy, parseOrigin } from '@/lib/display/preview';
import { adminOrigin, siteUrl } from '@/lib/env';
import { setFramePolicy } from '@/lib/frame-policy';
import { localeRouting } from '@/lib/i18n/config';
import { routeRequest } from '@/lib/i18n/routing';

function isOAuthCallback(pathname: string): boolean {
  const match = /^\/(?:([^/]+)\/)?login\/oauth\/([^/]+)\/?$/.exec(pathname);
  const locale = match?.[1];
  const provider = match?.[2];
  if (!provider || (locale && !localeRouting.locales.some((candidate) => candidate === locale))) {
    return false;
  }
  try {
    return isSocialProvider(decodeURIComponent(provider));
  } catch {
    return false;
  }
}

function setOAuthCallbackHeaders(response: NextResponse) {
  response.headers.set('Cache-Control', 'no-store');
  response.headers.set('Referrer-Policy', 'no-referrer');
}

/**
 * 바깥 URL(경로 접두어 · 언어 호스트)을 앱 안의 /[locale]/... 로 바꾼다. 규칙은 lib/i18n/routing.ts 다.
 * 브라우저 언어(Accept-Language)로 자동으로 보내지 않는다 — 같은 주소는 누구에게나 같은 언어다(검색 노출 · 공유 링크).
 */
export function proxy(request: NextRequest) {
  const { pathname, search } = request.nextUrl;
  const oauthCallback = isOAuthCallback(pathname);
  // 앞단 프록시 · 로드밸런서 뒤에서는 원래 호스트가 x-forwarded-host 에 있다. 언어 선택에만 쓴다
  const host = request.headers.get('x-forwarded-host') ?? request.headers.get('host');
  const decision = routeRequest(localeRouting, siteUrl, host, pathname, search);

  if (decision.type === 'redirect') {
    // 콜백 주소에는 일회용 쿼리가 있어 임시 이동(307)한다. 일반 경로는 영구 이동(308)한다.
    const response = NextResponse.redirect(
      new URL(decision.url, request.url),
      oauthCallback ? 307 : 308,
    );
    if (oauthCallback) setOAuthCallbackHeaders(response);
    return response;
  }
  const url = request.nextUrl.clone();
  url.pathname = decision.pathname;
  const response = NextResponse.rewrite(url);
  // 모든 페이지는 같은 출처만 감쌀 수 있고(클릭재킹, #345), 메인 전시 미리보기(#71)만 어드민 iframe 에 열린다
  const preview = previewFramePolicy(decision.pathname, parseOrigin(adminOrigin));
  setFramePolicy(response.headers, preview ?? undefined);
  if (oauthCallback) setOAuthCallbackHeaders(response);
  return response;
}

export const config = {
  // BFF(/api) · Next 내부(/_next) · 확장자가 있는 정적 파일은 언어와 무관하다.
  // 이 경로들은 화면이 아니라(JSON · JS · CSS · 이미지) 감싸도 누를 것이 없어 frame 정책도 붙이지 않는다(docs/architecture.md §2)
  matcher: ['/((?!api|_next|.*\\..*).*)'],
};
