import { consolePathOf } from '@/lib/notification/link';
import type { NotificationItem } from '@/lib/notification/types';
import { CONVERSATIONS_HREF } from './conversations';

/**
 * 알림 스트림으로 새 `CS_HANDOFF` 알림이 들어왔다는 같은 창 이벤트(#473).
 * 알림 센터가 보내고, 상담 목록(대기 목록 다시 읽기) · 상세(같은 상담이면 상세 다시 읽기)가 듣는다.
 * 알림을 눌러 같은 목록을 다시 여는 `CONVERSATION_HANDOFF_REOPENED`(바로 다시 읽기)와 따로 둔다 — 이쪽은 묶어서 조용히 다시 읽는다.
 */
export const CONVERSATION_HANDOFF_RECEIVED = 'cf:conversation-handoff-received';

/** 알림 링크에서 읽은 상담 아이디. 링크를 읽을 수 없으면 null */
export type HandoffReceived = { conversationIds: (string | null)[] };

const CONVERSATION_PATH = new RegExp(`^${CONVERSATIONS_HREF}/([^/?#]+)/?(?:[?#]|$)`);

/** BE 링크 `/admin/support/conversations/{id}` 에서 상담 아이디. 상담 이관 알림이 아니거나 읽을 수 없으면 null */
export function handoffConversationIdOf(item: NotificationItem): string | null {
  if (item.kind.code !== 'CS_HANDOFF') return null;
  const match = CONVERSATION_PATH.exec(consolePathOf(item.linkPath) ?? '');
  if (!match?.[1]) return null;
  try {
    const id = decodeURIComponent(match[1]);
    return /^[1-9]\d{0,18}$/.test(id) ? id : null;
  } catch {
    return null;
  }
}

/** 새로 받은 알림 중 상담 이관이 있으면 한 번 알린다. 알렸으면 true */
export function announceHandoffs(items: NotificationItem[], target: EventTarget = window): boolean {
  const handoffs = items.filter((item) => item.kind.code === 'CS_HANDOFF');
  if (handoffs.length === 0) return false;
  const detail: HandoffReceived = { conversationIds: handoffs.map(handoffConversationIdOf) };
  target.dispatchEvent(new CustomEvent(CONVERSATION_HANDOFF_RECEIVED, { detail }));
  return true;
}

/** 이관 알림을 듣는다. 반환값으로 그만 듣는다 */
export function onHandoffReceived(
  listener: (received: HandoffReceived) => void,
  target: EventTarget = window,
): () => void {
  const handle = (event: Event) => {
    const detail = (event as CustomEvent<unknown>).detail;
    const ids =
      typeof detail === 'object' && detail !== null && 'conversationIds' in detail
        ? detail.conversationIds
        : null;
    listener({
      conversationIds: Array.isArray(ids)
        ? ids.filter((id): id is string | null => id === null || typeof id === 'string')
        : [],
    });
  };
  target.addEventListener(CONVERSATION_HANDOFF_RECEIVED, handle);
  return () => target.removeEventListener(CONVERSATION_HANDOFF_RECEIVED, handle);
}
