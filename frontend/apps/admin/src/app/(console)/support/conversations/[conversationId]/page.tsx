import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { notFound } from 'next/navigation';
import { ConversationDetailScreen } from '@/components/support/ConversationDetailScreen';
import { authCookies } from '@/lib/auth-cookies';
import { memberIdOfToken, operatorRoleOfToken } from '@/lib/auth/session-member';
import { conversationListHref, parseConversationQuery } from '@/lib/support/conversations';

export const metadata: Metadata = { title: '상담 상세' };

export default async function ConversationDetailPage({
  params,
  searchParams,
}: PageProps<'/support/conversations/[conversationId]'>) {
  const [{ conversationId }, search] = await Promise.all([params, searchParams]);
  if (!/^[1-9]\d{0,18}$/.test(conversationId)) notFound();
  const store = await cookies();
  const token = store.get(authCookies.accessName)?.value;
  const role = operatorRoleOfToken(token);
  const operatorId = memberIdOfToken(token);
  const inboxHref =
    search.status === 'WAITING_AGENT' || search.status === 'HUMAN_ACTIVE'
      ? conversationListHref(parseConversationQuery(search))
      : undefined;
  // STAFF는 CS_READ만 보유한다. 실제 수락 권한과 본인 판정은 API가 확인한다.
  // AI 답변 피드백 등록은 CS_MANAGE다. 역할을 모르면 숨기지 않고 서버 403 안내에 맡긴다.
  return (
    <ConversationDetailScreen
      key={`${conversationId}:${operatorId ?? ''}`}
      conversationId={conversationId}
      canAssign={role !== 'STAFF'}
      canManage={role === 'ADMIN' || role === 'OWNER' || role === 'MANAGER'}
      operatorId={operatorId}
      inboxHref={inboxHref}
      aiAnswers={{ canFeedback: role !== 'STAFF' }}
    />
  );
}
