import { errorEnvelope } from '@cf/api-client';
import { createProxyHandler, readCookie } from '@cf/api-client/server';
import { authCookies } from '@/lib/auth-cookies';
import { memberIdOfToken } from '@/lib/auth/session-member';
import { bffOptions } from '@/lib/bff-options';

import {
  CONVERSATION_OPERATOR_HEADER,
  CONVERSATION_SESSION_CHANGED,
  isConversationMutation,
} from '@/lib/support/conversations';

const proxy = createProxyHandler(bffOptions);

function handler(request: Request) {
  if (isConversationMutation(request.method, new URL(request.url).pathname)) {
    const token = readCookie(request.headers.get('cookie'), authCookies.accessName);
    const operatorId = memberIdOfToken(token);
    // Reject stale tabs if another operator replaced the cookie. The proxy forwards this same
    // cookie token and the support service authenticates the actor and authorizes the write.
    if (!operatorId || operatorId !== request.headers.get(CONVERSATION_OPERATOR_HEADER)) {
      return Response.json(
        errorEnvelope(CONVERSATION_SESSION_CHANGED, '현재 로그인 계정을 확인해 주세요.'),
        { status: 401, headers: { 'Cache-Control': 'no-store' } },
      );
    }
  }
  return proxy(request);
}

export const dynamic = 'force-dynamic';
export { proxy as DELETE, proxy as GET, handler as PATCH, handler as POST, proxy as PUT };
