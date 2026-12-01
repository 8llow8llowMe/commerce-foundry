import type { Metadata } from 'next';
import { ConversationList } from '@/components/support/ConversationList';
import { parseConversationQuery } from '@/lib/support/conversations';

export const metadata: Metadata = { title: '상담 인박스' };

export default async function ConversationsPage({
  searchParams,
}: PageProps<'/support/conversations'>) {
  return <ConversationList query={parseConversationQuery(await searchParams)} />;
}
