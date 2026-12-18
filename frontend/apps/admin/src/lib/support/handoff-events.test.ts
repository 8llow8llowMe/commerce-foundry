import { describe, expect, it, vi } from 'vitest';
import type { NotificationItem } from '@/lib/notification/types';
import {
  announceHandoffs,
  CONVERSATION_HANDOFF_RECEIVED,
  handoffConversationIdOf,
  onHandoffReceived,
} from './handoff-events';

const meta = (code: string) => ({ code, name: code, description: '' });

function item(linkPath: string | null, kind = 'CS_HANDOFF'): NotificationItem {
  return {
    notificationId: '1',
    kind: meta(kind),
    severity: meta('WARNING'),
    title: '상담원 연결을 기다리는 문의가 있습니다',
    linkPath,
    read: false,
    createdAt: '2026-12-01T00:00:00Z',
  };
}

describe('handoffConversationIdOf', () => {
  it.each([
    ['/admin/support/conversations/1234567890123456789', '1234567890123456789'],
    ['/admin/support/conversations/42/', '42'],
    ['/admin/support/conversations/42?from=alert', '42'],
    ['/support/conversations/7', '7'],
  ])('%s → %s', (link, id) => {
    expect(handoffConversationIdOf(item(link))).toBe(id);
  });

  it.each([
    null,
    '/admin/support/conversations',
    '/admin/support/conversations/metrics',
    '/admin/support/conversations/0',
    '/admin/support/conversations/42/messages',
    '/admin/support/conversations/%ZZ',
    'https://example.com/admin/support/conversations/42',
  ])('읽을 수 없는 링크 %s 는 null', (link) => {
    expect(handoffConversationIdOf(item(link))).toBeNull();
  });

  it('상담 이관이 아닌 알림은 null', () => {
    expect(handoffConversationIdOf(item('/admin/support/conversations/42', 'JOB_FAILED'))).toBe(
      null,
    );
  });
});

describe('announceHandoffs · onHandoffReceived', () => {
  it('상담 이관 알림이 있을 때만 한 번 알리고 상담 아이디를 싣는다', () => {
    const target = new EventTarget();
    const listener = vi.fn();
    const stop = onHandoffReceived(listener, target);

    expect(announceHandoffs([item('/admin/jobs/1', 'JOB_FAILED')], target)).toBe(false);
    expect(listener).not.toHaveBeenCalled();

    expect(
      announceHandoffs(
        [
          item('/admin/support/conversations/42'),
          item('/admin/jobs/1', 'JOB_FAILED'),
          item('/admin/elsewhere'),
        ],
        target,
      ),
    ).toBe(true);
    expect(listener).toHaveBeenCalledTimes(1);
    expect(listener).toHaveBeenCalledWith({ conversationIds: ['42', null] });

    stop();
    announceHandoffs([item('/admin/support/conversations/42')], target);
    expect(listener).toHaveBeenCalledTimes(1);
  });

  it('모양이 다른 이벤트 내용은 빈 목록으로 받는다', () => {
    const target = new EventTarget();
    const listener = vi.fn();
    onHandoffReceived(listener, target);
    target.dispatchEvent(new Event(CONVERSATION_HANDOFF_RECEIVED));
    target.dispatchEvent(
      new CustomEvent(CONVERSATION_HANDOFF_RECEIVED, { detail: { conversationIds: [1, '2'] } }),
    );
    expect(listener.mock.calls).toEqual([[{ conversationIds: [] }], [{ conversationIds: ['2'] }]]);
  });
});
