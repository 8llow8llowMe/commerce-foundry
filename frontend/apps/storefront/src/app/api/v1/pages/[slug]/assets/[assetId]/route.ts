import { createAnonymousGetProxyHandler } from '@cf/api-client/server';
import { bffOptions } from '@/lib/bff-options';
import { publicPageRendererEnabled } from '@/lib/env';
import { matchPageImagePath, PAGE_IMAGE_CONTENT_TYPES } from '@/lib/page-document/image-path';

/**
 * 게시 페이지 이미지(#75) 익명 중계. 일반 프록시(`app/api/[...path]`)보다 구체적인 경로라 먼저 잡힌다.
 * 쿠키를 읽지 않는다 — 로그인한 고객이어도 토큰 · 재발급 · Set-Cookie 없이 보내 `public, max-age=300` 이 유지된다
 * (`createAnonymousGetProxyHandler`, `docs/architecture.md` §2 "익명 이미지 중계").
 * 원문 경로가 `image-path.ts` 형식에 정확히 맞을 때만, 공개 렌더러 플래그(`STOREFRONT_PUBLIC_PAGE_RENDERER_ENABLED`)가 켜져 있을 때만
 * 게이트웨이를 부른다. 아니면 404 no-store 다.
 */
const handler = createAnonymousGetProxyHandler({
  gatewayUrl: bffOptions.gatewayUrl,
  clientIpHeader: bffOptions.clientIpHeader,
  allowedContentTypes: PAGE_IMAGE_CONTENT_TYPES,
  resolvePath: (request) =>
    publicPageRendererEnabled() ? matchPageImagePath(new URL(request.url).pathname) : null,
});

export const dynamic = 'force-dynamic';
export { handler as GET };
