// @vitest-environment jsdom

import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import ConversationDetailPage from '@/app/(console)/support/conversations/[conversationId]/page';
import type { NotificationItem } from '@/lib/notification/types';
import {
  CONVERSATION_SESSION_CHANGED,
  type ConversationDetail,
  type ConversationMessage,
} from '@/lib/support/conversations';
import { announceHandoffs } from '@/lib/support/handoff-events';
import {
  CHANGE_NOTICE_REFILL_MS,
  ConversationDetailScreen,
  DETAIL_REFRESH_INTERVAL,
} from './ConversationDetailScreen';

vi.mock('next/link', () => ({
  default: (props: ComponentProps<'a'>) => <a {...props} />,
}));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ replace: vi.fn() }),
}));
vi.mock('next/headers', () => ({
  cookies: async () => ({
    get: () => ({ value: `h.${btoa(JSON.stringify({ sub: '100', role: 'MANAGER' }))}.s` }),
  }),
}));

const ID = '1234567890123456789';
const OPERATOR = '100';
const OTHER = '200';
const PATH = `/api/v1/admin/support/conversations/${ID}`;
const ACCEPT = '내가 수락하기';
const CHANGED = '다른 곳에서 상담이 바뀌어 최신 정보로 갱신했습니다';
const changed = (...items: string[]) => `${CHANGED}: ${items.join(', ')}.`;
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

function ended(code: 'RESOLVED' | 'CLOSED'): ConversationDetail {
  const detail = acceptedBy(OPERATOR);
  detail.conversation.status = metadata(code, code === 'RESOLVED' ? '해결' : '종료');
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

function deferredResponse() {
  let resolve!: (response: Response) => void;
  let reject!: (reason: unknown) => void;
  const promise = new Promise<Response>((complete, fail) => {
    resolve = complete;
    reject = fail;
  });
  return { promise, resolve, reject };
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
  /** 쓰기(POST · PATCH) 응답 */
  let writeResponse: (path: string) => Response | Promise<Response>;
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
    writeResponse = (path) => {
      throw new Error(`unexpected write ${path}`);
    };
    fetchMock.mockReset();
    fetchMock.mockImplementation(async (input, init) => {
      if (init?.method && init.method !== 'GET') return writeResponse(String(input));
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

  const changeNotice = () => target.querySelector('[data-change-notice]');

  async function enterReply(content: string) {
    const textarea = target.querySelector('textarea')!;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(
        textarea,
        content,
      );
      textarea.dispatchEvent(new Event('input', { bubbles: true }));
    });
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
    // 알림 영역은 처음부터 비어 있는 채로 있다(문구를 넣을 때 읽히게)
    expect(changeNotice()?.getAttribute('role')).toBe('status');
    expect(changeNotice()?.textContent).toBe('');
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
    expect(changeNotice()?.textContent).toBe(
      changed('상태 상담원 응대 중', '담당자 다른 운영자 담당'),
    );
    expect(target.querySelector('[role="alert"]')).toBeNull();
    expect(document.activeElement).toBe(target.querySelector('h1'));
    const headers = new Headers(
      fetchMock.mock.calls.findLast(([input]) => input === PATH)?.[1]?.headers,
    );
    expect(headers.get('x-cf-support-operator')).toBe(OPERATOR);

    // 바뀐 것이 없는 재조회는 이전 안내를 지운다
    await advance(DETAIL_REFRESH_INTERVAL);
    expect(detailReads()).toBe(3);
    expect(changeNotice()?.textContent).toBe('');
  });

  it('세부 사유와 직전 상담만 새로 오면 화면에 보이되 변경 안내는 내지 않는다', async () => {
    const handoff = {
      kind: metadata('HANDOFF_REQUESTED', '상담원 연결 요청'),
      fromStatus: metadata('AI_ACTIVE', 'AI 상담 중'),
      toStatus: metadata('WAITING_AGENT', '상담원 대기'),
      actorType: metadata('SYSTEM', '자동 처리'),
      assigneeMemberId: null,
      reason: metadata('AI_DECISION', 'AI 판단'),
      occurredAt: '2026-01-01T00:00:00Z',
    };
    const conversation = { ...waiting().conversation, handoffReason: handoff.reason };
    detailResponse = () => ok({ ...waiting(), conversation, events: [handoff] });
    await render();
    expect(field('이관 사유')).toBe('AI 판단');

    detailResponse = () =>
      ok({
        ...waiting(),
        conversation,
        events: [{ ...handoff, reasonDetail: metadata('INCIDENT', '사고') }],
        previousConversation: { ...ended('CLOSED').conversation, id: '42' },
      });
    await advance(DETAIL_REFRESH_INTERVAL);
    expect(detailReads()).toBe(2);
    expect(field('이관 사유')).toBe('AI 판단 (사고)');
    expect(target.querySelector('[aria-labelledby="conversation-previous"]')).not.toBeNull();
    expect(changeNotice()?.textContent).toBe('');
  });

  it('직전 상담으로 옮기면 이전 상담의 이력 · 초안 · 폴링을 섞지 않는다', async () => {
    const previousId = '1234567890123456000';
    const previousPath = `/api/v1/admin/support/conversations/${previousId}`;
    const search = { status: 'HUMAN_ACTIVE', assignee: 'ME', page: '2' };
    const open = async (conversationId: string) => {
      const element = await ConversationDetailPage({
        params: Promise.resolve({ conversationId }),
        searchParams: Promise.resolve(search),
      });
      await act(async () => root.render(element));
    };
    const previous = acceptedBy(OPERATOR);
    previous.conversation = { ...previous.conversation, id: previousId };
    detailResponse = () =>
      ok({ ...acceptedBy(OPERATOR), previousConversation: previous.conversation });
    messagesResponse = (cursor) =>
      cursor === 0 ? page([message(1, 'CUSTOMER', '지금 상담 문의')], 1) : page([], 1);
    const current = fetchMock.getMockImplementation()!;
    fetchMock.mockImplementation(async (input, init) => {
      if (String(input).includes('/ai-answers?')) return failure(404, 'NOT_FOUND');
      if (input === previousPath) return ok(previous);
      if (String(input).startsWith(`${previousPath}/messages`)) {
        return String(input).includes('cursor=0')
          ? page([message(1, 'CUSTOMER', '직전 상담 문의')], 1)
          : page([], 1);
      }
      return current(input, init);
    });

    await open(ID);
    expect(target.textContent).toContain('지금 상담 문의');
    expect(field('고객 마지막 문의')).toBe('지금 상담 문의');
    await enterReply('지금 상담에만 쓰는 초안');
    // 옮기기 전에 나간 화면 뒤 재조회가 늦게 끝난다
    let finishLate!: (response: Response) => void;
    detailResponse = () => new Promise((resolve) => (finishLate = resolve));
    await advance(DETAIL_REFRESH_INTERVAL);
    const readsBefore = detailReads();
    expect(readsBefore).toBe(2);
    const href = target
      .querySelector('[aria-labelledby="conversation-previous"] a')
      ?.getAttribute('href');
    expect(href).toBe(
      `/support/conversations/${previousId}?status=HUMAN_ACTIVE&assignee=ME&page=2`,
    );

    await open(previousId);
    await act(async () => finishLate(ok(acceptedBy(OTHER))));
    expect(target.querySelector('h1')?.textContent).toBe(`상담 상세 #${previousId}`);
    expect(target.querySelector('a')?.getAttribute('href')).toBe(
      '/support/conversations?status=HUMAN_ACTIVE&assignee=ME&page=2',
    );
    expect(field('담당자')).toBe('내 담당');
    expect(field('고객 마지막 문의')).toBe('직전 상담 문의');
    expect(target.textContent).not.toContain('지금 상담 문의');
    expect(target.querySelector('textarea')?.value).toBe('');
    expect(target.querySelector('[aria-labelledby="conversation-previous"]')).toBeNull();
    expect(changeNotice()?.textContent).toBe('');

    const from = fetchMock.mock.calls.length;
    await advance(DETAIL_REFRESH_INTERVAL);
    const later = fetchMock.mock.calls.slice(from).map(([input]) => String(input));
    expect(later).toContain(previousPath);
    expect(later.every((input) => input.startsWith(previousPath))).toBe(true);
    expect(detailReads()).toBe(readsBefore);
  });

  it('같은 안내가 이어지면 비웠다가 다시 채워 다시 읽히게 한다', async () => {
    detailResponse = () => ok(acceptedBy(OPERATOR));
    await render();
    detailResponse = () => ok(acceptedBy(OTHER));
    await advance(DETAIL_REFRESH_INTERVAL);
    expect(changeNotice()?.textContent).toBe(changed('담당자 다른 운영자 담당'));

    detailResponse = () => ok(acceptedBy('300'));
    await advance(DETAIL_REFRESH_INTERVAL);
    expect(changeNotice()?.textContent).toBe('');
    await advance(CHANGE_NOTICE_REFILL_MS);
    expect(changeNotice()?.textContent).toBe(changed('담당자 다른 운영자 담당'));
  });

  it('고객이 이관을 취소하면 이관 요청 정보를 비우고 수락 버튼을 거둔다', async () => {
    await render();
    detailResponse = () => ok(cancelled());
    await advance(DETAIL_REFRESH_INTERVAL);

    expect(button(ACCEPT)).toBeUndefined();
    expect(field('이관 요청')).toBe('현재 이관 요청이 없습니다.');
    expect(field('이관 사유')).toBeNull();
    expect(changeNotice()?.textContent).toBe(changed('상태 AI 상담 중', '이관 요청 취소'));
  });

  it('바뀐 것이 없으면 안내를 띄우지 않는다', async () => {
    await render();
    await advance(DETAIL_REFRESH_INTERVAL);
    expect(detailReads()).toBe(2);
    expect(changeNotice()?.textContent).toBe('');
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

  it('첫 이력 요청 전에 연결이 끊겼으면 온라인 복귀에서 커서 0을 읽는다', async () => {
    online = false;
    const cursors: number[] = [];
    messagesResponse = (cursor) => {
      cursors.push(cursor);
      if (!online) throw new TypeError('offline');
      return page([message(1, 'CUSTOMER', '복구한 첫 문의')], 1);
    };

    await render();
    expect(cursors).toEqual([]);

    hidden = true;
    online = true;
    await act(async () => window.dispatchEvent(new Event('online')));
    expect(cursors).toEqual([]);

    hidden = false;
    await act(async () => document.dispatchEvent(new Event('visibilitychange')));
    expect(cursors).toEqual([0]);
    expect(target.textContent).toContain('복구한 첫 문의');
  });

  it('다음 이력 페이지 조회가 오프라인 이벤트보다 먼저 실패해도 같은 커서에서 복구한다', async () => {
    const cursors: number[] = [];
    messagesResponse = (cursor) => {
      cursors.push(cursor);
      if (cursor === 0) return page([message(1, 'CUSTOMER', '첫 페이지')], 1, true);
      if (cursors.length === 2) {
        online = false;
        throw new TypeError('offline');
      }
      return page([message(1, 'CUSTOMER', '첫 페이지'), message(2, 'AGENT', '다음 페이지')], 2);
    };

    await render();
    await act(async () => button('다음 메시지 보기')?.click());
    await act(async () => window.dispatchEvent(new Event('offline')));
    expect(cursors).toEqual([0, 1]);

    online = true;
    await act(async () => window.dispatchEvent(new Event('online')));
    expect(cursors).toEqual([0, 1, 1]);
    expect(
      [
        ...target.querySelectorAll('[aria-labelledby="conversation-messages"] li > p:last-child'),
      ].map((message) => message.textContent),
    ).toEqual(['첫 페이지', '다음 페이지']);
  });

  it.each([
    ['해결 처리', '해결 확인'],
    ['상담 종료', '종료 확인'],
  ])(
    '짧은 연결 중단 후 담당 변경을 확인하고 담당이 돌아와도 이전 %s 확인을 다시 열지 않는다',
    async (open, confirm) => {
      detailResponse = () => ok(acceptedBy(OPERATOR));
      await render();
      await enterReply('보내지 않은 답장');
      await act(async () => button(open)?.click());
      expect(button(confirm)).toBeDefined();

      online = false;
      await act(async () => window.dispatchEvent(new Event('offline')));
      detailResponse = () => ok(acceptedBy(OTHER));
      await advance(1_000);
      expect(detailReads()).toBe(1);

      online = true;
      await act(async () => window.dispatchEvent(new Event('online')));
      expect(detailReads()).toBe(2);
      expect(changeNotice()?.textContent).toBe(changed('담당자 다른 운영자 담당'));
      expect(button(confirm)).toBeUndefined();
      expect(target.querySelector('textarea')?.value).toBe('보내지 않은 답장');
      expect(target.querySelector('textarea')?.readOnly).toBe(true);

      detailResponse = () => ok(acceptedBy(OPERATOR));
      await advance(DETAIL_REFRESH_INTERVAL);
      expect(button(confirm)).toBeUndefined();
      expect(button(open)).toBeDefined();
      expect(button('답장 보내기')?.disabled).toBe(false);
      expect(target.querySelector('textarea')?.value).toBe('보내지 않은 답장');
      expect(target.querySelector('textarea')?.readOnly).toBe(false);
      expect(fetchMock.mock.calls.every(([, init]) => !init?.method || init.method === 'GET')).toBe(
        true,
      );
    },
  );

  it.each(['조회 시작 전', '오프라인에서 조회 실패', '재연결 뒤 조회 실패'])(
    '답장 결과 확인 중 끊겨도 상세 조회만 복구하고 답장에는 같은 키를 쓴다 (%s)',
    async (interruption) => {
      const beforeDetailRead = interruption === '조회 시작 전';
      const firstReply = deferredResponse();
      const failedDetail = deferredResponse();
      const sends = () => fetchMock.mock.calls.filter(([, init]) => init?.method === 'POST');
      detailResponse = () => ok(acceptedBy(OPERATOR));
      messagesResponse = (cursor) =>
        cursor === 0 ? page([message(1, 'CUSTOMER', '처음 문의')], 1) : page([], cursor);
      writeResponse = () => firstReply.promise;
      await render();
      await enterReply('결과를 다시 확인할 답장');
      await act(async () => button('답장 보내기')?.click());
      expect(sends()).toHaveLength(1);
      detailResponse = () => failedDetail.promise;

      if (!beforeDetailRead) {
        await act(async () => firstReply.resolve(failure(503, 'TEMPORARY')));
        expect(detailReads()).toBe(2);
      }
      const pending = fetchMock.mock.calls.findLast(([input]) => input === PATH)?.[1]?.signal;
      online = false;
      if (beforeDetailRead) {
        await act(async () => window.dispatchEvent(new Event('offline')));
        await act(async () => firstReply.resolve(failure(503, 'TEMPORARY')));
        expect(detailReads()).toBe(1);
      } else if (interruption === '오프라인에서 조회 실패') {
        await act(async () => failedDetail.reject(new TypeError('offline')));
        await act(async () => window.dispatchEvent(new Event('offline')));
      } else {
        await act(async () => window.dispatchEvent(new Event('offline')));
        expect(pending?.aborted).toBe(true);
      }
      expect(button('같은 답장 다시 보내기')?.disabled).toBe(true);
      expect(target.querySelector('textarea')?.value).toBe('결과를 다시 확인할 답장');

      const savedReply = message(2, 'AGENT', '결과를 다시 확인할 답장');
      messagesResponse = () => page([savedReply], 2);
      detailResponse = () => ok(acceptedBy(OPERATOR));
      online = true;
      await act(async () => window.dispatchEvent(new Event('online')));
      if (interruption === '재연결 뒤 조회 실패') {
        await act(async () => failedDetail.reject(new TypeError('offline')));
      }
      // 복구 후 이력에서 새 답장을 확인하면 상세를 한 번 더 확인한다.
      expect(detailReads()).toBe(beforeDetailRead ? 3 : 4);
      expect(button('같은 답장 다시 보내기')?.disabled).toBe(false);
      expect(target.querySelector('textarea')?.value).toBe(savedReply.content);
      expect(sends()).toHaveLength(1);
      const renderedMessages = () =>
        [
          ...target.querySelectorAll('[aria-labelledby="conversation-messages"] li > p:last-child'),
        ].map((message) => message.textContent);
      expect(renderedMessages()).toEqual(['처음 문의', savedReply.content]);

      writeResponse = () => ok(savedReply);
      await act(async () => button('같은 답장 다시 보내기')?.click());
      expect(sends()).toHaveLength(2);
      const [first, retry] = sends().map(([, init]) => ({
        key: new Headers(init?.headers).get('idempotency-key'),
        body: init?.body,
      }));
      expect(first?.key).toBeTruthy();
      expect(retry).toEqual(first);
      expect(target.querySelector('textarea')?.value).toBe('');
      expect(renderedMessages()).toEqual(['처음 문의', savedReply.content]);
    },
  );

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

  it.each([
    { status: 403, code: 'SECURITY_002', shown: '이 기능을 사용할 권한이 없습니다.' },
    { status: 401, code: 'SECURITY_001', shown: '로그인이 만료되어 상담을 불러올 수 없습니다.' },
    {
      status: 401,
      code: CONVERSATION_SESSION_CHANGED,
      shown: '이 상담을 열었던 계정으로 다시 로그인해 주세요.',
    },
    { status: 404, code: 'SUPPORT_010', shown: '상담을 찾을 수 없습니다.' },
  ])(
    '재조회가 $status $code 이면 메시지 조회처럼 상담 정보와 대화 이력을 지우고 멈춘다',
    async ({ status, code, shown }) => {
      messagesResponse = (cursor) =>
        cursor === 0 ? page([message(1, 'CUSTOMER', '지워질 대화')], 1) : page([], 1);
      await render();
      expect(field('고객 마지막 문의')).toBe('지워질 대화');
      detailResponse = () => failure(status, code);
      await advance(DETAIL_REFRESH_INTERVAL);

      expect(target.querySelector(OVERVIEW)).toBeNull();
      expect(target.textContent).not.toContain('지워질 대화');
      expect(target.textContent).toContain(shown);
      expect(button(ACCEPT)).toBeUndefined();
      // 같은 상담의 알림 · 새 주기에도 다시 읽지 않는다
      await act(async () => void announceHandoffs([handoffNotification(ID)]));
      await advance(DETAIL_REFRESH_INTERVAL * 2);
      expect(detailReads()).toBe(2);
    },
  );

  it('화면을 떠나면 30초가 지나도 다시 읽지 않는다', async () => {
    await render();
    const calls = fetchMock.mock.calls.length;
    await act(async () => root.unmount());
    root = createRoot(target);
    await act(async () => void announceHandoffs([handoffNotification(ID)]));
    await advance(DETAIL_REFRESH_INTERVAL * 3);
    expect(fetchMock.mock.calls.length).toBe(calls);
  });

  it.each(['RESOLVED', 'CLOSED'] as const)(
    '%s 로 끝난 상담은 상세 재조회를 멈춘다',
    async (code) => {
      await render();
      detailResponse = () => ok(ended(code));
      await advance(DETAIL_REFRESH_INTERVAL);
      expect(detailReads()).toBe(2);
      expect(button(ACCEPT)).toBeUndefined();
      await act(async () => void announceHandoffs([handoffNotification(ID)]));
      await advance(DETAIL_REFRESH_INTERVAL * 3);
      expect(detailReads()).toBe(2);
    },
  );

  it('숨긴 탭이 되면 진행 중인 재조회를 취소하고, 밀린 요청은 돌아온 뒤 한 번만 읽는다', async () => {
    await render();
    detailResponse = () => new Promise<Response>(() => {});
    await advance(DETAIL_REFRESH_INTERVAL);
    expect(detailReads()).toBe(2);
    const signal = fetchMock.mock.calls.findLast(([input]) => input === PATH)?.[1]?.signal;
    // 읽는 중 들어온 요청(끝난 뒤 한 번 더)은 숨김으로 버린다
    await act(async () => void announceHandoffs([handoffNotification(ID)]));

    hidden = true;
    await act(async () => document.dispatchEvent(new Event('visibilitychange')));
    expect(signal?.aborted).toBe(true);

    detailResponse = () => ok(acceptedBy(OTHER));
    hidden = false;
    await act(async () => document.dispatchEvent(new Event('visibilitychange')));
    expect(detailReads()).toBe(3);
    expect(button(ACCEPT)).toBeUndefined();
    await advance(DETAIL_REFRESH_INTERVAL - 1);
    expect(detailReads()).toBe(3);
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

  it('답장 중 늦게 도착한 재조회 결과는 버리고, 답장 뒤에는 상세를 한 번만 읽는다', async () => {
    detailResponse = () => ok(acceptedBy(OPERATOR));
    // 답장은 보낸 뒤에야 메시지 조회에 나타난다
    let replied = false;
    messagesResponse = (cursor) =>
      cursor === 0
        ? page([message(1, 'CUSTOMER', '문의')], 1)
        : cursor === 1 && replied
          ? page([message(2, 'AGENT', '보낸 답장')], 2)
          : page([], cursor);
    await render();
    let finishRead!: (response: Response) => void;
    detailResponse = () => new Promise<Response>((resolve) => (finishRead = resolve));
    await advance(DETAIL_REFRESH_INTERVAL);
    expect(detailReads()).toBe(2);

    let finishReply!: (response: Response) => void;
    writeResponse = () => new Promise<Response>((resolve) => (finishReply = resolve));
    await enterReply('보낸 답장');
    await act(async () => button('답장 보내기')?.click());

    // 답장 전에 나간 재조회가 "다른 운영자 담당"을 늦게 가져와도 버린다
    await act(async () => finishRead(ok(acceptedBy(OTHER))));
    expect(field('담당자')).toBe('내 담당');
    expect(changeNotice()?.textContent).toBe('');

    detailResponse = () => ok(acceptedBy(OPERATOR));
    replied = true;
    await act(async () => finishReply(ok(message(2, 'AGENT', '보낸 답장'))));
    await advance(0);
    // 답장 뒤 상세 읽기는 화면의 재조회 한 번뿐이다 — 내가 보낸 답장은 새 메시지 알림이 아니다
    expect(detailReads()).toBe(3);
    expect(target.textContent).toContain('보낸 답장');
    // 메시지 조회가 답장을 커서로 지나갔는지(답장 뒤 GET 이 cursor=1 로 나갔는지) 확인한다
    expect(fetchMock.mock.calls.map(([input]) => input)).toContain(
      `${PATH}/messages?cursor=1&size=20`,
    );
    await advance(10_000);
    expect(detailReads()).toBe(3);
    expect(field('담당자')).toBe('내 담당');
  });

  it('Retry-After 는 쓰기 뒤 재조회로 자동 갱신이 다시 시작돼도 지킨다', async () => {
    detailResponse = () => ok(acceptedBy(OPERATOR));
    await render();
    detailResponse = () => failure(429, 'GATEWAY_006', '45');
    await advance(DETAIL_REFRESH_INTERVAL);
    expect(detailReads()).toBe(2);

    detailResponse = () => ok(acceptedBy(OPERATOR));
    writeResponse = () => ok(message(1, 'AGENT', '답장'));
    await enterReply('답장');
    await act(async () => button('답장 보내기')?.click());
    await advance(0);
    // 답장 뒤 재조회는 사용자 동작이라 바로 읽는다(t=30초)
    expect(detailReads()).toBe(3);

    // 새로 시작한 주기(t=60초)도 Retry-After(t=75초)까지 미룬다
    await advance(45_000 - 1);
    expect(detailReads()).toBe(3);
    await advance(1);
    expect(detailReads()).toBe(4);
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
    expect(changeNotice()?.textContent).toBe('');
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
