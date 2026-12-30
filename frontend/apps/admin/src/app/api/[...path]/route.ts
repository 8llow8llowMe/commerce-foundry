import { errorEnvelope } from '@cf/api-client';
import { createProxyHandler, readCookie } from '@cf/api-client/server';
import { authCookies } from '@/lib/auth-cookies';
import { memberIdOfToken } from '@/lib/auth/session-member';
import { FINDING_EXPLANATION_PATH } from '@/lib/assistant/findings/explanation';
import {
  ASSISTANT_QUESTION_OPERATOR_HEADER,
  ASSISTANT_QUESTION_PATH,
  ASSISTANT_QUESTION_SESSION_CHANGED,
} from '@/lib/assistant/question-intake';
import { SALES_INQUIRY_PATH } from '@/lib/assistant/sales-inquiry';
import { bffOptions } from '@/lib/bff-options';
import {
  DETAIL_IMAGE_OPERATOR_HEADER,
  DETAIL_IMAGE_SESSION_CHANGED,
  isDetailImagePost,
} from '@/lib/cafe24-detail-image/contract';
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
  REORDER_EXPLANATION_OPERATOR_HEADER,
  REORDER_EXPLANATION_PATH,
  REORDER_EXPLANATION_SESSION_CHANGED,
} from '@/lib/stock/reorder-explanation';
import { isSupportQualityRead } from '@/lib/support/ai-feedback';
import {
  CONVERSATION_OPERATOR_HEADER,
  CONVERSATION_SESSION_CHANGED,
  isConversationAssignment,
  isConversationDetailRead,
  isConversationMutation,
} from '@/lib/support/conversations';

const PAGE_IMAGE_PREVIEW_PATH = /^\/api\/v1\/admin\/pages\/[^/]+\/assets\/[^/]+$/;
/** AI 비용이 들고 결과가 요청자 것인 운영 비서 접수. 보낸 화면의 계정과 지금 쿠키의 계정이 같아야 한다. */
const ASSISTANT_SUBMIT_PATHS: ReadonlySet<string | null> = new Set([
  ASSISTANT_QUESTION_PATH,
  SALES_INQUIRY_PATH,
  FINDING_EXPLANATION_PATH,
]);
const proxy = createProxyHandler(bffOptions);
const previewProxy = createProxyHandler({ ...bffOptions, forwardRequestSignal: true });

async function handler(request: Request) {
  const { pathname } = new URL(request.url);
  const supportRead =
    isConversationDetailRead(request.method, pathname) ||
    isSupportQualityRead(request.method, pathname);
  const preflight = preflightPostKind(request.method, pathname);
  const preflightDownload =
    preflight === 'download' && request.headers.has(PREFLIGHT_OPERATOR_HEADER);
  // 확인 주소는 비공개 이미지를 여는 권한이라 성공도 실패도 저장하지 않는다
  const detailImage = isDetailImagePost(request.method, normalizedRequestPath(pathname));
  const privateResponse = supportRead || preflightDownload || detailImage;
  const guard =
    preflight === 'registration' || preflightDownload
      ? { header: PREFLIGHT_OPERATOR_HEADER, code: PREFLIGHT_SESSION_CHANGED }
      : detailImage
        ? { header: DETAIL_IMAGE_OPERATOR_HEADER, code: DETAIL_IMAGE_SESSION_CHANGED }
        : sessionGuard(request, pathname);
  if (guard) {
    const token = readCookie(request.headers.get('cookie'), authCookies.accessName);
    const operatorId = memberIdOfToken(token);
    // Use the same cookie the proxy will forward. The service authenticates and authorizes it.
    if (!operatorId || operatorId !== request.headers.get(guard.header)) {
      return Response.json(errorEnvelope(guard.code, '현재 로그인 계정을 확인해 주세요.'), {
        status: 401,
        headers: {
          'Cache-Control': privateResponse ? 'private, no-store' : 'no-store',
        },
      });
    }
  }
  const forward =
    request.method === 'GET' && PAGE_IMAGE_PREVIEW_PATH.test(pathname) ? previewProxy : proxy;
  const response = await forward(request);
  if (privateResponse) {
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
  if (method === 'POST' && ASSISTANT_SUBMIT_PATHS.has(normalizedRequestPath(pathname))) {
    return { header: ASSISTANT_QUESTION_OPERATOR_HEADER, code: ASSISTANT_QUESTION_SESSION_CHANGED };
  }
  if (method === 'POST' && normalizedRequestPath(pathname) === REORDER_EXPLANATION_PATH) {
    return {
      header: REORDER_EXPLANATION_OPERATOR_HEADER,
      code: REORDER_EXPLANATION_SESSION_CHANGED,
    };
  }
  return null;
}

function isLegalGenerationRequest(method: string, pathname: string): boolean {
  if (method !== 'GET' && method !== 'POST') return false;
  const normalized = normalizedRequestPath(pathname);
  return (
    normalized !== null &&
    ((method === 'POST' && normalized === LEGAL_GENERATION_PATH) ||
      normalized.startsWith(LEGAL_GENERATION_PATH + '/'))
  );
}

function normalizedRequestPath(pathname: string): string | null {
  try {
    // 상위 라우터가 같은 컬렉션으로 해석할 수 있는 표기만 함께 확인한다.
    return decodeURIComponent(pathname)
      .replace(/;[^/]*/g, '')
      .replace(/\/{2,}/g, '/')
      .replace(/\/+$/, '');
  } catch {
    return null;
  }
}

export const dynamic = 'force-dynamic';
export { proxy as DELETE, handler as GET, handler as PATCH, handler as POST, proxy as PUT };
