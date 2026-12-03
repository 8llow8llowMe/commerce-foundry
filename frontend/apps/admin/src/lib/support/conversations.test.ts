import { describe, expect, it } from 'vitest';
import {
  conversationHandoffHref,
  conversationHref,
  conversationListHref,
  conversationListPath,
  conversationMessagesPath,
  parseConversationQuery,
  parseHandoffNoticeId,
} from './conversations';

describe('상담 인박스 조회 조건', () => {
  it('기본 대기 상태에서 잘못된 상태, 담당자와 페이지 조건을 버린다', () => {
    const query = parseConversationQuery({ status: ['CLOSED'], assignee: 'ME', page: '-1' });
    expect(query).toEqual({ status: 'WAITING_AGENT', mine: false, page: 0 });
    expect(conversationListPath(query)).toBe(
      '/api/v1/admin/support/conversations?status=WAITING_AGENT&page=0&size=20',
    );
    expect(parseConversationQuery({ page: '2147483648' }).page).toBe(0);
  });

  it('진행 중 내 담당과 0 기준 페이지를 화면 링크와 API 경로에 적용한다', () => {
    const query = parseConversationQuery({ status: 'HUMAN_ACTIVE', assignee: 'ME', page: '2' });
    expect(conversationListHref(query)).toBe(
      '/support/conversations?status=HUMAN_ACTIVE&assignee=ME&page=2',
    );
    expect(conversationListPath(query)).toBe(
      '/api/v1/admin/support/conversations?status=HUMAN_ACTIVE&assignee=ME&page=2&size=20',
    );
  });

  it('이관 알림은 대기 첫 페이지로 가고 알림 ID는 API로 보내지 않는다', () => {
    const id = '1234567890123456789';
    expect(conversationHandoffHref(id)).toBe(
      `/support/conversations?status=WAITING_AGENT&page=0&handoffNotice=${id}`,
    );
    expect(parseHandoffNoticeId(id)).toBe(id);
    expect(
      conversationListPath(parseConversationQuery({ status: 'WAITING_AGENT', handoffNotice: id })),
    ).toBe('/api/v1/admin/support/conversations?status=WAITING_AGENT&page=0&size=20');
  });

  it('잘못된 알림 ID를 URL이나 페이지 키에 넣지 않는다', () => {
    expect(conversationHandoffHref('1&assignee=ME')).toBe(
      '/support/conversations?status=WAITING_AGENT&page=0',
    );
    expect(parseHandoffNoticeId(['1', '2'])).toBeUndefined();
    expect(parseHandoffNoticeId('12345678901234567890')).toBeUndefined();
  });

  it('상담 ID를 문자열로 유지하고 메시지의 다음 커서를 그대로 보낸다', () => {
    const id = '1234567890123456789';
    expect(conversationHref(id)).toBe('/support/conversations/1234567890123456789');
    expect(conversationMessagesPath(id, 24)).toBe(
      '/api/v1/admin/support/conversations/1234567890123456789/messages?cursor=24&size=20',
    );
  });
});
