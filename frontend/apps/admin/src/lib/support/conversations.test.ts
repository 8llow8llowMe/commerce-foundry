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

const AS_OF = '2026-12-01T01:00:00.123456Z';
const WAITING_PATH = '/api/v1/admin/support/conversations?status=WAITING_AGENT&page=0&size=20';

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

  it.each([
    ['under-5', 'waitMaxMinutes=5'],
    ['5-to-15', 'waitMinMinutes=5&waitMaxMinutes=15'],
    ['15-plus', 'waitMinMinutes=15'],
  ])('대기 범위 %s를 서버 분 단위 경계로 변환하고 기준 시각을 유지한다', (wait, bounds) => {
    const query = parseConversationQuery({ wait, waitAsOf: AS_OF, page: '2' });
    const asOf = encodeURIComponent(AS_OF);
    expect(conversationListHref(query)).toBe(
      `/support/conversations?status=WAITING_AGENT&page=2&wait=${wait}&waitAsOf=${asOf}`,
    );
    expect(conversationListPath(query)).toBe(
      `/api/v1/admin/support/conversations?status=WAITING_AGENT&page=2&size=20&${bounds}&waitAsOf=${asOf}`,
    );
  });

  it.each([
    { wait: 'toString', waitAsOf: AS_OF },
    { wait: ['under-5', '15-plus'], waitAsOf: AS_OF },
    { wait: 'under-5', waitAsOf: [AS_OF, AS_OF] },
    { wait: 'under-5' },
    { waitAsOf: AS_OF },
    { wait: 'under-5', waitAsOf: '2026-02-30T01:00:00Z' },
    { wait: 'under-5', waitAsOf: '0000-12-01T01:00:00Z' },
    { wait: 'under-5', waitAsOf: '2026-12-01T01:00:00.1234567Z' },
  ])('유효하지 않은 대기 필터 %j는 서버에 전달하지 않는다', (params) => {
    const query = parseConversationQuery(params);
    expect(query.wait).toBeUndefined();
    expect(conversationListPath(query)).toBe(WAITING_PATH);
  });

  it('진행 목록에 대기 범위가 있어도 내 담당과 페이지 조건만 유지한다', () => {
    const query = parseConversationQuery({
      status: 'HUMAN_ACTIVE',
      assignee: 'ME',
      page: '2',
      wait: '15-plus',
      waitAsOf: AS_OF,
    });
    expect(query).toEqual({ status: 'HUMAN_ACTIVE', mine: true, page: 2 });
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

  it('상세 링크에 인박스 필터만 유지하고 기본 대기 목록은 기존 주소를 쓴다', () => {
    const path = '/support/conversations/42';
    expect(conversationHref('42', parseConversationQuery({ handoffNotice: '77' }))).toBe(path);
    const query = parseConversationQuery({
      status: 'WAITING_AGENT',
      page: '2',
      wait: '15-plus',
      waitAsOf: AS_OF,
      assignee: 'ME',
      handoffNotice: '77',
    });
    expect(conversationHref('42', query)).toBe(
      `${path}?status=WAITING_AGENT&page=2&wait=15-plus&waitAsOf=${encodeURIComponent(AS_OF)}`,
    );
  });

  it('상담 ID를 문자열로 유지하고 메시지의 다음 커서를 그대로 보낸다', () => {
    const id = '1234567890123456789';
    expect(conversationHref(id)).toBe('/support/conversations/1234567890123456789');
    expect(conversationMessagesPath(id, 24)).toBe(
      '/api/v1/admin/support/conversations/1234567890123456789/messages?cursor=24&size=20',
    );
  });
});
