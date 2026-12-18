// @vitest-environment jsdom

import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { NotificationItem } from '@/lib/notification/types';
import type { ConversationDetail, ConversationMessage } from '@/lib/support/conversations';
import { announceHandoffs } from '@/lib/support/handoff-events';
import { ConversationDetailScreen, DETAIL_REFRESH_INTERVAL } from './ConversationDetailScreen';

vi.mock('next/link', () => ({
  default: (props: ComponentProps<'a'>) => <a {...props} />,
}));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ replace: vi.fn() }),
}));

const ID = '1234567890123456789';
const OPERATOR = '100';
const OTHER = '200';
const PATH = `/api/v1/admin/support/conversations/${ID}`;
const ACCEPT = '내가 수락하기';
const CHANGED = '다른 곳에서 상담 상태가 바뀌어 최신 정보로 갱신했습니다.';
const OVERVIEW = '[aria-labelledby="conversation-overview"]';
const metadata = (code: string, name: string) => ({ code, name, description: '' });

function waiting(): ConversationDetail {
  return {
    conversation: {
      id: ID,
      status: metadata('WAITING_AGENT', '상담원 대기'),
      locale: metadata('KO', '한국어'),
      customerType: metadata('GUEST', '비회원'),
      memberId: null,
      assigneeMemberId: null,
      handoffReason: metadata('CUSTOMER_REQUEST', '고객 요청'),
      handoffRequestedAt: '2026-01-01T00:00:00Z',
      messageCount: 2,
    },
    events: [],
  };
}

function acceptedBy(assignee: string): ConversationDetail {
  const detail = waiting();
  detail.conversation.status = metadata('HUMAN_ACTIVE', '상담원 응대 중');
  detail.conversation.assigneeMemberId = assignee;
  return detail;
}

function cancelled(): ConversationDetail {
  const detail = waiting();
  detail.conversation.status = metadata('AI_ACTIVE', 'AI 상담 중');
  detail.conversation.handoffReason = null;
  detail.conversation.handoffRequestedAt = null;
  return detail;
}

const ok = (body: unknown) => Response.json({ dataHeader: { success: true }, dataBody: body });

function failure(status: number, code: string, retryAfter?: string) {
  const response = Response.json(
    { dataHeader: { success: false, resultCode: code, resultMessage: 'fixture' } },
    { status },
  );
  if (retryAfter) response.headers.set('Retry-After', retryAfter);
  return response;
}

function message(seq: number, author: 'CUSTOMER' | 'AGENT' | 'AI', content: string) {
  const names = { CUSTOMER: '고객', AGENT: '상담원', AI: '자동 답변' };
  return {
    id: String(seq),
    seq,
    authorType: metadata(author, names[author]),
    content,
  } satisfies ConversationMessage;
}

function page(messages: ConversationMessage[], nextCursor: number, hasNext = false) {
  return ok({ messages, hasNext, nextCursor, lastSeq: nextCursor });
}

function handoffNotification(conversationId: string): NotificationItem {
  return {
    notificationId: '9001',
    kind: metadata('CS_HANDOFF', 'CS 이관'),
    severity: metadata('WARNING', '주의'),
    title: '상담원 연결을 기다리는 문의가 있습니다',
    linkPath: `/admin/support/conversations/${conversationId}`,
    read: false,
    createdAt: '2026-01-01T00:00:00Z',
  };
}

describe('상담 상세 자동 갱신', () => {
  let target: HTMLElement;
  let root: Root;
  let hidden: boolean;
  let online: boolean;
  /** 상세 GET 응답. 함수면 부를 때마다 계산한다 */
  let detailResponse: () => Response | Promise<Response>;
  /** 메시지 GET 응답(커서별) */
  let messagesResponse: (cursor: number) => Response | Promise<Response>;
  const fetchMock = vi.fn<typeof fetch>();
  const detailReads = () => fetchMock.mock.calls.filter(([input]) => input === PATH).length;

  beforeEach(() => {
    vi.useFakeTimers();
    hidden = false;
    online = true;
    vi.spyOn(document, 'hidden', 'get').mockImplementation(() => hidden);
    vi.spyOn(navigator, 'onLine', 'get').mockImplementation(() => online);
    detailResponse = () => ok(waiting());
    messagesResponse = (cursor) => page([], cursor);
    fetchMock.mockReset();
    fetchMock.mockImplementation(async (input) => {
      if (input === PATH) return detailResponse();
      const url = new URL(String(input), 'http://localhost');
      if (url.pathname === `${PATH}/messages`) {
        return messagesResponse(Number(url.searchParams.get('cursor')));
      }
      throw new Error(`unexpected ${String(input)}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    target = document.createElement('div');
    document.body.append(target);
    root = createRoot(target);
  });

  afterEach(async () => {
    await act(async () => root.unmount());
    target.remove();
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  async function render(canAssign = true) {
    await act(async () => {
      root.render(
        <ConversationDetailScreen
          conversationId={ID}
          operatorId={OPERATOR}
          canAssign={canAssign}
          canManage={canAssign}
        />,
      );
    });
  }

  const advance = (ms: number) => act(async () => vi.advanceTimersByTimeAsync(ms));

  function button(label: string) {
    return [...target.querySelectorAll('button')].find((node) => node.textContent === label);
  }

  function field(label: string) {
    const term = [...target.querySelectorAll(`${OVERVIEW} dt`)].find(
      (node) => node.textContent === label,
    );
    return term?.nextElementSibling?.textContent ?? null;
  }

  it('30초마다 상세를 다시 읽어 다른 운영자의 수락을 반영하고 수락 버튼을 거둔다', async () => {
    await render();
    expect(detailReads()).toBe(1);
    const accept = button(ACCEPT);
    accept?.focus();

    detailResponse = () => ok(acceptedBy(OTHER));
    await advance(DETAIL_REFRESH_INTERVAL - 1);
    expect(detailReads()).toBe(1);
    await advance(1);

    expect(detailReads()).toBe(2);
    expect(button(ACCEPT)).toBeUndefined();
    expect(field('담당자')).toBe('다른 운영자 담당');
    // 초점을 빼앗지 않고 알리되, 사라진 버튼의 초점은 제목으로 옮긴다
    expect(target.querySelector('[role="status"]')?.textContent).toBe(CHANGED);
    expect(target.querySelector('[role="alert"]')).toBeNull();
    expect(document.activeElement).toBe(target.querySelector('h1'));
    const headers = new Headers(
      fetchMock.mock.calls.findLast(([input]) => input === PATH)?.[1]?.headers,
    );
    expect(headers.get('x-cf-support-operator')).toBe(OPERATOR);

    await advance(DETAIL_REFRESH_INTERVAL);
    expect(detailReads()).toBe(3);
  });

  it('고객이 이관을 취소하면 이관 요청 정보를 비우고 수락 버튼을 거둔다', async () => {
    await render();
    detailResponse = () => ok(cancelled());
    await advance(DETAIL_REFRESH_INTERVAL);

    expect(button(ACCEPT)).toBeUndefined();
    expect(field('이관 요청')).toBe('현재 이관 요청이 없습니다.');
    expect(field('이관 사유')).toBeNull();
    expect(target.textContent).toContain(CHANGED);
  });

  it('바뀐 것이 없으면 안내를 띄우지 않는다', async () => {
    await render();
    await advance(DETAIL_REFRESH_INTERVAL);
    expect(detailReads()).toBe(2);
    expect(target.textContent).not.toContain(CHANGED);
    expect(button(ACCEPT)).toBeDefined();
  });

  it('탭이 숨었거나 오프라인이면 읽지 않고, 돌아오면 바로 읽는다', async () => {
    await render();
    hidden = true;
    await advance(DETAIL_REFRESH_INTERVAL * 3);
    expect(detailReads()).toBe(1);

    hidden = false;
    online = false;
    await act(async () => document.dispatchEvent(new Event('visibilitychange')));
    expect(detailReads()).toBe(1);

    online = true;
    await act(async () => window.dispatchEvent(new Event('online')));
    expect(detailReads()).toBe(2);

    // 다시 보이게 된 뒤에는 그때부터 30초 주기로 돌아간다
    await advance(DETAIL_REFRESH_INTERVAL - 1);
    expect(detailReads()).toBe(2);
    await advance(1);
    expect(detailReads()).toBe(3);
  });

  it('오프라인이 되면 진행 중인 재조회를 취소하고 연결이 돌아오면 다시 읽는다', async () => {
    await render();
    let finish!: (response: Response) => void;
    detailResponse = () => new Promise<Response>((resolve) => (finish = resolve));
    await advance(DETAIL_REFRESH_INTERVAL);
    expect(detailReads()).toBe(2);
    const signal = fetchMock.mock.calls.findLast(([input]) => input === PATH)?.[1]?.signal;

    online = false;
    await act(async () => window.dispatchEvent(new Event('offline')));
    expect(signal?.aborted).toBe(true);

    detailResponse = () => ok(acceptedBy(OTHER));
    online = true;
    await act(async () => window.dispatchEvent(new Event('online')));
    expect(detailReads()).toBe(3);
    expect(button(ACCEPT)).toBeUndefined();
    finish(ok(waiting()));
  });

  it.each([
    { header: '45', wait: 45_000 },
    // 값이 없으면 3초
    { header: undefined, wait: 3_000 },
  ])('429 면 Retry-After($header) 전에는 다시 읽지 않는다', async ({ header, wait }) => {
    await render();
    detailResponse = () => failure(429, 'GATEWAY_006', header);
    await advance(DETAIL_REFRESH_INTERVAL);
    expect(detailReads()).toBe(2);
    expect(field('상태')).toBe('상담원 대기');

    // 그 사이 같은 상담의 이관 알림이 와도 미룬다
    await act(async () => void announceHandoffs([handoffNotification(ID)]));
    await advance(wait - 1);
    expect(detailReads()).toBe(2);

    detailResponse = () => ok(acceptedBy(OTHER));
    await advance(1);
    expect(detailReads()).toBe(3);
    expect(field('상태')).toBe('상담원 응대 중');
  });

  it('429 Retry-After 가 짧아도 요청이 없으면 다음 30초 주기에 읽는다', async () => {
    await render();
    detailResponse = () => failure(429, 'GATEWAY_006', '2');
    await advance(DETAIL_REFRESH_INTERVAL);
    detailResponse = () => ok(waiting());
    await advance(DETAIL_REFRESH_INTERVAL - 1);
    expect(detailReads()).toBe(2);
    await advance(1);
    expect(detailReads()).toBe(3);
  });

  it('재조회가 실패하면 화면을 그대로 두고 다음 주기에 조용히 다시 읽는다', async () => {
    messagesResponse = (cursor) =>
      cursor === 0 ? page([message(1, 'CUSTOMER', '주문 확인 부탁드립니다')], 1) : page([], 1);
    await render();
    detailResponse = () => failure(503, 'GATEWAY_003');
    await advance(DETAIL_REFRESH_INTERVAL);

    expect(detailReads()).toBe(2);
    expect(target.querySelector(OVERVIEW)).not.toBeNull();
    expect(button(ACCEPT)).toBeDefined();
    expect(target.textContent).toContain('주문 확인 부탁드립니다');
    expect(target.textContent).not.toContain('상담 상세를 불러오지 못했습니다.');

    detailResponse = () => ok(acceptedBy(OTHER));
    await advance(DETAIL_REFRESH_INTERVAL);
    expect(detailReads()).toBe(3);
    expect(button(ACCEPT)).toBeUndefined();
  });

  it('재조회가 403 이면 메시지 조회처럼 상담 정보와 대화 이력을 지우고 멈춘다', async () => {
    messagesResponse = (cursor) =>
      cursor === 0 ? page([message(1, 'CUSTOMER', '지워질 대화')], 1) : page([], 1);
    await render();
    detailResponse = () => failure(403, 'SECURITY_002');
    await advance(DETAIL_REFRESH_INTERVAL);

    expect(target.querySelector(OVERVIEW)).toBeNull();
    expect(target.textContent).not.toContain('지워질 대화');
    await advance(DETAIL_REFRESH_INTERVAL * 2);
    expect(detailReads()).toBe(2);
  });

  it('읽는 중 들어온 요청은 겹쳐 보내지 않고 끝난 뒤 한 번만 더 읽는다', async () => {
    await render();
    let finish!: (response: Response) => void;
    detailResponse = () => new Promise<Response>((resolve) => (finish = resolve));
    await advance(DETAIL_REFRESH_INTERVAL);
    expect(detailReads()).toBe(2);

    await act(async () => {
      announceHandoffs([handoffNotification(ID)]);
      announceHandoffs([handoffNotification(ID)]);
    });
    expect(detailReads()).toBe(2);

    detailResponse = () => ok(acceptedBy(OTHER));
    await act(async () => finish(ok(waiting())));
    expect(detailReads()).toBe(3);
    expect(button(ACCEPT)).toBeUndefined();
    await advance(0);
    expect(detailReads()).toBe(3);
  });

  it('같은 상담의 이관 알림이면 바로 다시 읽고 다른 상담이면 읽지 않는다', async () => {
    await render();
    await act(async () => void announceHandoffs([handoffNotification('42')]));
    expect(detailReads()).toBe(1);

    detailResponse = () => ok(acceptedBy(OTHER));
    await act(async () => void announceHandoffs([handoffNotification(ID)]));
    expect(detailReads()).toBe(2);
    expect(button(ACCEPT)).toBeUndefined();
  });

  it('메시지 폴링이 새 메시지를 받으면 상세를 한 번 다시 읽는다. 처음 읽기는 제외한다', async () => {
    messagesResponse = (cursor) =>
      cursor === 0
        ? page([message(1, 'CUSTOMER', '처음 메시지')], 1)
        : cursor === 1
          ? page([message(2, 'AGENT', '다른 상담원 답장')], 2)
          : page([], cursor);
    await render();
    expect(detailReads()).toBe(1);

    detailResponse = () => ok(acceptedBy(OTHER));
    await advance(10_000);
    expect(target.textContent).toContain('다른 상담원 답장');
    expect(detailReads()).toBe(2);
    expect(button(ACCEPT)).toBeUndefined();

    // 빈 폴링은 상세를 읽지 않는다
    await advance(10_000);
    expect(detailReads()).toBe(2);
  });

  it('새 메시지를 여러 페이지로 따라잡으면 끝 페이지에서 한 번만 상세를 읽는다', async () => {
    messagesResponse = (cursor) => {
      if (cursor === 0) return page([message(1, 'CUSTOMER', '처음')], 1);
      if (cursor === 1) return page([message(2, 'CUSTOMER', '둘째')], 2, true);
      if (cursor === 2) return page([message(3, 'CUSTOMER', '셋째')], 3);
      return page([], cursor);
    };
    await render();
    await advance(10_000);
    expect(detailReads()).toBe(1);
    await advance(1_000);
    expect(target.textContent).toContain('셋째');
    expect(detailReads()).toBe(2);
  });

  it('수락 요청 중 늦게 도착한 재조회 결과로 수락 결과를 덮지 않는다', async () => {
    await render();
    let finishRead!: (response: Response) => void;
    detailResponse = () => new Promise<Response>((resolve) => (finishRead = resolve));
    await advance(DETAIL_REFRESH_INTERVAL);
    const base = fetchMock.getMockImplementation()!;
    fetchMock.mockImplementation(async (input, init) =>
      input === `${PATH}/assign` ? ok(acceptedBy(OPERATOR)) : base(input, init),
    );

    await act(async () => button(ACCEPT)?.click());
    expect(field('담당자')).toBe('내 담당');
    await act(async () => finishRead(ok(waiting())));
    expect(field('담당자')).toBe('내 담당');
    expect(button(ACCEPT)).toBeUndefined();
    expect(target.textContent).not.toContain(CHANGED);
  });

  describe('고객 마지막 문의', () => {
    it('상담원 첫 메시지 전의 마지막 고객 메시지를 줄여 보인다', async () => {
      const long = '배송지를 바꾸고 싶어요. '.repeat(10);
      messagesResponse = (cursor) =>
        cursor === 0
          ? page(
              [
                message(1, 'CUSTOMER', '안녕하세요'),
                message(2, 'AI', '무엇을 도와드릴까요?'),
                message(3, 'CUSTOMER', long),
                message(4, 'AGENT', '확인해 드리겠습니다'),
                message(5, 'CUSTOMER', '감사합니다'),
              ],
              5,
            )
          : page([], 5);
      detailResponse = () => ok(acceptedBy(OPERATOR));
      await render();

      const value = field('고객 마지막 문의');
      expect(value?.endsWith('…')).toBe(true);
      expect(value?.startsWith('배송지를 바꾸고 싶어요.')).toBe(true);
      expect(Array.from(value ?? '').length).toBeLessThanOrEqual(81);
      expect(value).not.toContain('감사합니다');
      // 전체 본문은 대화 이력에 그대로 있다
      expect(target.textContent).toContain(long.trimEnd());
    });

    it('대기 중 새 고객 메시지가 오면 마지막 문의를 바꾼다', async () => {
      messagesResponse = (cursor) =>
        cursor === 0
          ? page([message(1, 'CUSTOMER', '첫 문의')], 1)
          : cursor === 1
            ? page([message(2, 'CUSTOMER', '아직 기다리고 있어요')], 2)
            : page([], cursor);
      await render();
      expect(field('고객 마지막 문의')).toBe('첫 문의');
      await advance(10_000);
      expect(field('고객 마지막 문의')).toBe('아직 기다리고 있어요');
    });

    it('읽은 범위 뒤에 더 있으면 대화 이력에서 확인하라고 안내한다', async () => {
      messagesResponse = (cursor) =>
        cursor === 0 ? page([message(1, 'CUSTOMER', '첫 페이지 문의')], 1, true) : page([], 1);
      await render();
      expect(field('고객 마지막 문의')).toBe('아래 대화 이력에서 확인해 주세요.');
    });

    it('고객 메시지가 없거나 이관 요청이 없으면 행을 숨긴다', async () => {
      messagesResponse = (cursor) =>
        cursor === 0 ? page([message(1, 'AGENT', '상담원 메시지')], 1) : page([], 1);
      await render();
      expect(field('이관 요청 시각')).not.toBeNull();
      expect(field('고객 마지막 문의')).toBeNull();

      detailResponse = () => ok(cancelled());
      await advance(DETAIL_REFRESH_INTERVAL);
      expect(field('고객 마지막 문의')).toBeNull();
    });
  });
});
