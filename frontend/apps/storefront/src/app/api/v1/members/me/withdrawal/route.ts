import {
  createProxyHandler,
  createWithdrawalHandler,
  WITHDRAWAL_PATH,
} from '@cf/api-client/server';
import { bffOptions } from '@/lib/bff-options';
import { clearsSupportGuest } from '@/lib/support-guest';

const CACHE_CONTROL = 'private, no-store';
const ALLOW = 'GET, POST, OPTIONS';
// 명시적인 signal로 Next의 요청 중복 제거를 건너뛴다. 재시도 전에 첫 401 응답의 본문을 취소할 수 있어야 한다.
const proxy = createProxyHandler({ ...bffOptions, forwardRequestSignal: true });

export const dynamic = 'force-dynamic';

export function OPTIONS(): Response {
  return new Response(null, {
    status: 204,
    headers: { Allow: ALLOW, 'Cache-Control': CACHE_CONTROL },
  });
}

export async function GET(request: Request): Promise<Response> {
  // Next가 HEAD를 GET 핸들러에 자동 연결해도 미리보기나 토큰 재발급을 호출하지 않는다.
  if (request.method !== 'GET') {
    return new Response(null, {
      status: 405,
      headers: { Allow: ALLOW, 'Cache-Control': CACHE_CONTROL },
    });
  }

  // 조회 대상은 세션으로 정해지므로 요청 주소의 쿼리를 버린다.
  const response = await proxy(
    new Request(new URL(WITHDRAWAL_PATH, request.url), {
      headers: request.headers,
      signal: request.signal,
    }),
  );
  response.headers.set('Cache-Control', CACHE_CONTROL);
  return response;
}

// 탈퇴 실행(#1935). httpOnly refresh 쿠키를 본문에 싣고, 성공하면 로그아웃처럼 인증 쿠키와 비회원 상담 자격을 지운다
export const POST = clearsSupportGuest(createWithdrawalHandler(bffOptions));
