import { createAnalyticsEventHandler } from '@cf/api-client/server';
import { bffOptions } from '@/lib/bff-options';
import { visitAnalyticsEnabled } from '@/lib/env';

/**
 * 방문 분석 이벤트(BE #226) 전용 중계(#227). 일반 프록시(`app/api/[...path]`)보다 구체적인 경로라 먼저 잡힌다.
 * 일반 프록시와 달리 User-Agent 를 넘기고(BE 봇 거르기), 본문 1KiB · json/text 만 받고, 재발급하지 않는다 — refresh 쿠키만 있거나
 * 토큰이 401 이면 비회원으로 바꿔 보내지 않고 204 로 끝낸다(운영자 거르기, `createAnalyticsEventHandler`, `docs/architecture.md` §12).
 * POST 만 내보내므로 다른 메서드는 Next 가 405 로 답한다.
 * 런타임 플래그 `VISIT_ANALYTICS_ENABLED`(기본 꺼짐)가 꺼져 있으면 게이트웨이를 부르지 않고 204 로 끝낸다.
 */
const handler = createAnalyticsEventHandler({ ...bffOptions, enabled: visitAnalyticsEnabled });

export const dynamic = 'force-dynamic';
export { handler as POST };
