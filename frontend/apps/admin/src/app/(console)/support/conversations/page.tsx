import type { Metadata } from 'next';
import { ConversationList } from '@/components/support/ConversationList';
import { parseConversationQuery, parseHandoffNoticeId } from '@/lib/support/conversations';

export const metadata: Metadata = { title: '상담 인박스' };

export default async function ConversationsPage({
  searchParams,
}: PageProps<'/support/conversations'>) {
  const params = await searchParams;
  // 대기 목록을 열어 둔 상태에서도 다른 이관 알림을 누르면 새로 조회한다.
  return (
    <ConversationList
      key={parseHandoffNoticeId(params.handoffNotice)}
      query={parseConversationQuery(params)}
    />
  );
}
