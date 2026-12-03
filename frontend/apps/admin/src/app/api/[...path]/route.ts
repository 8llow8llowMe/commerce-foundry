import { errorEnvelope } from '@cf/api-client';
import { createProxyHandler, readCookie } from '@cf/api-client/server';
import { authCookies } from '@/lib/auth-cookies';
import { memberIdOfToken } from '@/lib/auth/session-member';
import { bffOptions } from '@/lib/bff-options';
import {
  PREFLIGHT_OPERATOR_HEADER,
  PREFLIGHT_SESSION_CHANGED,
  preflightPostKind,
} from '@/lib/cafe24-preflight/contract';
import {
  LEGAL_GENERATION_OPERATOR_HEADER,
  LEGAL_GENERATION_PATH,
  LEGAL_GENERATION_SESSION_CHANGED,
} from '@/lib/legal/generation';

import {
  isSalesReportRegistration,
  SALES_REPORT_OPERATOR_HEADER,
  SALES_REPORT_SESSION_CHANGED,
} from '@/lib/sales-report/query';
import {
  CONVERSATION_OPERATOR_HEADER,
  CONVERSATION_SESSION_CHANGED,
  isConversationAssignment,
  isConversationDetailRead,
  isConversationMutation,
} from '@/lib/support/conversations';

const proxy = createProxyHandler(bffOptions);

async function handler(request: Request) {
  const { pathname } = new URL(request.url);
  const supportRead = isConversationDetailRead(request.method, pathname);
  const preflight = preflightPostKind(request.method, pathname);
  const preflightDownload =
    preflight === 'download' && request.headers.has(PREFLIGHT_OPERATOR_HEADER);
  const guard =
    preflight === 'registration' || preflightDownload
      ? { header: PREFLIGHT_OPERATOR_HEADER, code: PREFLIGHT_SESSION_CHANGED }
      : sessionGuard(request, pathname);
  if (guard) {
    const token = readCookie(request.headers.get('cookie'), authCookies.accessName);
    const operatorId = memberIdOfToken(token);
    // Use the same cookie the proxy will forward. The service authenticates and authorizes it.
    if (!operatorId || operatorId !== request.headers.get(guard.header)) {
      return Response.json(errorEnvelope(guard.code, '현재 로그인 계정을 확인해 주세요.'), {
        status: 401,
        headers: {
          'Cache-Control': supportRead || preflightDownload ? 'private, no-store' : 'no-store',
        },
      });
    }
  }
  const response = await proxy(request);
  if (supportRead || preflightDownload) {
    response.headers.set('Cache-Control', 'private, no-store');
  }
  return response;
}

function sessionGuard({ method, headers }: Request, pathname: string) {
  if (
    isConversationMutation(method, pathname) ||
    (headers.has(CONVERSATION_OPERATOR_HEADER) &&
      (isConversationDetailRead(method, pathname) || isConversationAssignment(method, pathname)))
  ) {
    return { header: CONVERSATION_OPERATOR_HEADER, code: CONVERSATION_SESSION_CHANGED };
  }
  if (isLegalGenerationRequest(method, pathname)) {
    return { header: LEGAL_GENERATION_OPERATOR_HEADER, code: LEGAL_GENERATION_SESSION_CHANGED };
  }
  if (isSalesReportRegistration(method, pathname)) {
    return { header: SALES_REPORT_OPERATOR_HEADER, code: SALES_REPORT_SESSION_CHANGED };
  }
  return null;
}

function isLegalGenerationRequest(method: string, pathname: string): boolean {
  if (method !== 'GET' && method !== 'POST') return false;
  try {
    // 상위 라우터가 같은 컬렉션으로 해석할 수 있는 표기만 함께 확인한다.
    const normalized = decodeURIComponent(pathname)
      .replace(/;[^/]*/g, '')
      .replace(/\/{2,}/g, '/')
      .replace(/\/+$/, '');
    return (
      (method === 'POST' && normalized === LEGAL_GENERATION_PATH) ||
      normalized.startsWith(LEGAL_GENERATION_PATH + '/')
    );
  } catch {
    return false;
  }
}

export const dynamic = 'force-dynamic';
export { proxy as DELETE, handler as GET, handler as PATCH, handler as POST, proxy as PUT };
