import { createPasswordResetHandler } from '@cf/api-client/server';
import { bffOptions } from '@/lib/bff-options';

// 일반 BFF 프록시([...path])보다 구체적인 경로 — 기존 세션을 붙이지 않고 보내고, 성공하면 이 브라우저의 인증 쿠키를 지운다
export const POST = createPasswordResetHandler(bffOptions);
export const dynamic = 'force-dynamic';
