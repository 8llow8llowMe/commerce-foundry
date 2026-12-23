import { createGuestSessionHandler } from '@cf/api-client/server';
import { bffOptions } from '@/lib/bff-options';
import { supportGuestEnabled } from '@/lib/env';

// 일반 BFF 프록시([...path])는 이 경로를 막는다 — 비회원 상담 자격 토큰을 httpOnly 쿠키로 바꿔 심고, DELETE 는 그 쿠키만 지운다
const handler = createGuestSessionHandler({ ...bffOptions, enabled: supportGuestEnabled });

export const dynamic = 'force-dynamic';
export { handler as DELETE, handler as POST };
