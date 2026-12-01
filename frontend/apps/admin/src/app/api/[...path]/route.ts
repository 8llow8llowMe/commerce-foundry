import { errorEnvelope } from '@cf/api-client';
import { createProxyHandler, readCookie } from '@cf/api-client/server';
import { authCookies } from '@/lib/auth-cookies';
import { memberIdOfToken } from '@/lib/auth/session-member';
import { bffOptions } from '@/lib/bff-options';
import {
  LEGAL_GENERATION_OPERATOR_HEADER,
  LEGAL_GENERATION_PATH,
  LEGAL_GENERATION_SESSION_CHANGED,
} from '@/lib/legal/generation';

import {
  CONVERSATION_OPERATOR_HEADER,
  CONVERSATION_SESSION_CHANGED,
  isConversationMutation,
} from '@/lib/support/conversations';

const proxy = createProxyHandler(bffOptions);

function handler(request: Request) {
  const pathname = new URL(request.url).pathname;
  const conversation = isConversationMutation(request.method, pathname);
  if (conversation || isLegalGenerationPost(request.method, pathname)) {
    const token = readCookie(request.headers.get('cookie'), authCookies.accessName);
    const operatorId = memberIdOfToken(token);
    // Reject stale tabs if another operator replaced the cookie. The proxy forwards this same
    // cookie token and the service authenticates the actor and authorizes the write.
    const header = conversation ? CONVERSATION_OPERATOR_HEADER : LEGAL_GENERATION_OPERATOR_HEADER;
    if (!operatorId || operatorId !== request.headers.get(header)) {
      return Response.json(
        errorEnvelope(
          conversation ? CONVERSATION_SESSION_CHANGED : LEGAL_GENERATION_SESSION_CHANGED,
          '현재 로그인 계정을 확인해 주세요.',
        ),
        { status: 401, headers: { 'Cache-Control': 'no-store' } },
      );
    }
  }
  return proxy(request);
}

function isLegalGenerationPost(method: string, pathname: string): boolean {
  if (method !== 'POST') return false;
  try {
    // 상위 라우터가 같은 컬렉션으로 해석할 수 있는 표기만 함께 확인한다.
    const normalized = decodeURIComponent(pathname)
      .replace(/;[^/]*/g, '')
      .replace(/\/{2,}/g, '/')
      .replace(/\/+$/, '');
    return normalized === LEGAL_GENERATION_PATH;
  } catch {
    return false;
  }
}

export const dynamic = 'force-dynamic';
export { proxy as DELETE, proxy as GET, handler as PATCH, handler as POST, proxy as PUT };
