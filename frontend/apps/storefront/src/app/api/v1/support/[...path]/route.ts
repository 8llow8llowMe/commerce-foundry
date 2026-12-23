import { createProxyHandler } from '@cf/api-client/server';
import { bffOptions } from '@/lib/bff-options';
import { settleSupportGuestCookie, supportGuestHeaders } from '@/lib/support-guest';

// 상담 경로만 받는 프록시 — 일반 BFF 프록시(app/api/[...path])와 옵션 · 메서드가 같고, 비회원 자격 쿠키(cf_gs)를 헤더로 바꾸는 것만 다르다
const proxy = createProxyHandler({ ...bffOptions, anonymousHeaders: supportGuestHeaders });

const handler = async (request: Request): Promise<Response> =>
  settleSupportGuestCookie(request, await proxy(request));

export const dynamic = 'force-dynamic';
export { handler as DELETE, handler as GET, handler as PATCH, handler as POST, handler as PUT };
