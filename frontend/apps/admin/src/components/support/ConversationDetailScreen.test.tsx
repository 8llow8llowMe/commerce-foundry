// @vitest-environment jsdom

import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { formatDateTime } from '@/lib/display/text';
import {
  CONVERSATION_OPERATOR_HEADER,
  CONVERSATION_SESSION_CHANGED,
  type ConversationDetail,
  type ConversationMessage,
} from '@/lib/support/conversations';
import { ConversationDetailScreen } from './ConversationDetailScreen';
import { ConversationMessages } from './ConversationMessages';

vi.mock('next/link', () => ({
  default: (props: ComponentProps<'a'>) => <a {...props} />,
}));
vi.mock('next/navigation', () => ({
  useRouter: () => ({ replace: vi.fn() }),
}));

const ID = '1234567890123456789';
const OPERATOR = '100';
const PATH = `/api/v1/admin/support/conversations/${ID}`;
const metadata = (code: string, name: string) => ({ code, name, description: '' });
const OVERVIEW = '[aria-labelledby="conversation-overview"]';
const EVENTS = '[aria-labelledby="conversation-events"]';
const MESSAGES = '[aria-labelledby="conversation-messages"]';
const EMPTY_MESSAGES = '조회된 고객·상담원 메시지가 없습니다.';
const RESUME_MESSAGES = '메시지 자동 갱신 다시 시작';
const guestHandoff = {
  kind: metadata('HANDOFF_REQUESTED', '상담원 연결 요청'),
  fromStatus: metadata('AI_ACTIVE', 'AI 상담 중'),
  toStatus: metadata('WAITING_AGENT', '상담원 대기'),
  actorType: metadata('GUEST', '비회원 고객'),
  assigneeMemberId: null,
  reason: metadata('CUSTOMER_REQUEST', '고객 요청'),
  occurredAt: '2026-01-01T00:00:00Z',
} satisfies ConversationDetail['events'][number];
const cancelledHandoff = {
  kind: metadata('HANDOFF_CANCELLED', '상담원 연결 취소'),
  fromStatus: guestHandoff.toStatus,
  toStatus: guestHandoff.fromStatus,
  actorType: guestHandoff.actorType,
  assigneeMemberId: null,
  reason: null,
  occurredAt: '2026-01-01T00:01:00Z',
} satisfies ConversationDetail['events'][number];

function detail(assigneeMemberId: string | null = null): ConversationDetail {
  return {
    conversation: {
      id: ID,
      status: assigneeMemberId
        ? metadata('HUMAN_ACTIVE', '상담원 응대 중')
        : metadata('WAITING_AGENT', '상담원 대기'),
      locale: metadata('KO', '한국어'),
      customerType: metadata('GUEST', '비회원'),
      memberId: null,
      assigneeMemberId,
      handoffReason: metadata('CUSTOMER_REQUEST', '고객 요청'),
      handoffRequestedAt: '2026-01-01T00:00:00Z',
      messageCount: 2,
    },
    events: [],
  };
}

function ok(body: unknown) {
  return Response.json({ dataHeader: { success: true }, dataBody: body });
}

function message(seq: number, content: string): ConversationMessage {
  return {
    id: String(seq),
    seq,
    authorType: metadata(seq === 1 ? 'CUSTOMER' : 'AGENT', seq === 1 ? '고객' : '상담원'),
    content,
  };
}

function page(messages: ConversationMessage[], nextCursor: number, hasNext = false) {
  return ok({ messages, hasNext, nextCursor, lastSeq: 2 });
}

describe('상담 상세', () => {
  let target: HTMLElement;
  let root: Root;
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    fetchMock.mockReset();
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

  async function render(
    canAssign = true,
    canManage = canAssign,
    operatorId: string | null = OPERATOR,
    retentionHold = false,
  ) {
    await act(async () => {
      root.render(
        <ConversationDetailScreen
          conversationId={ID}
          operatorId={operatorId}
          canAssign={canAssign}
          canManage={canManage}
          retentionHold={retentionHold}
        />,
      );
    });
  }

  function button(label: string) {
    return [...target.querySelectorAll('button')].find((node) => node.textContent === label);
  }

  it('상담 상세 실패와 메시지 조회 실패를 각 조회 영역에서 구분한다', async () => {
    let finishMessages!: (response: Response) => void;
    const pendingMessages = new Promise<Response>((resolve) => {
      finishMessages = resolve;
    });
    fetchMock
      .mockResolvedValueOnce(apiFailure(503, 'FIXTURE'))
      .mockResolvedValueOnce(ok(detail(OPERATOR)))
      .mockReturnValueOnce(pendingMessages);

    await render(false);
    expect(target.querySelector('[role="alert"]')?.textContent).toContain(
      '상담 상세를 불러오지 못했습니다.',
    );
    expect(target.querySelector(MESSAGES)).toBeNull();

    await act(async () => button('다시 불러오기')?.click());
    expect(target.querySelector(OVERVIEW)).not.toBeNull();
    const messages = target.querySelector(MESSAGES);
    expect(messages?.querySelector('[role="status"]')?.textContent).toBe('메시지를 불러오는 중…');
    expect(messages?.textContent).not.toContain(EMPTY_MESSAGES);

    await act(async () => finishMessages(apiFailure(503, 'FIXTURE')));
    expect(messages?.querySelector('[role="alert"]')?.textContent).toContain(
      '메시지를 불러오지 못했습니다.',
    );
    expect(messages?.textContent).not.toContain(EMPTY_MESSAGES);
    expect(button('메시지를 다시 불러오기')).toBeDefined();
    expect(target.querySelector(OVERVIEW)).not.toBeNull();
  });

  it('메시지 건수나 지원하지 않는 작성자 대신 조회된 고객·상담원 메시지로 빈 상태를 판정한다', async () => {
    const summary = detail();
    summary.conversation.messageCount = 19;
    fetchMock
      .mockResolvedValueOnce(ok(summary))
      .mockResolvedValueOnce(
        page(
          [{ ...message(1, '노출 범위 밖 자동 메시지'), authorType: metadata('AI', '자동 답변') }],
          1,
        ),
      );

    await render(false);
    const messages = target.querySelector(MESSAGES);
    expect(messages?.textContent).toContain(EMPTY_MESSAGES);
    expect(messages?.textContent).not.toContain('노출 범위 밖 자동 메시지');
    expect(messages?.querySelector('ol')).toBeNull();
  });

  it('재연결 후 마지막 조회 커서부터 여러 페이지를 따라잡고 중복 메시지를 제거한다', async () => {
    vi.useFakeTimers();
    let hidden = false;
    let online = true;
    vi.spyOn(document, 'hidden', 'get').mockImplementation(() => hidden);
    vi.spyOn(navigator, 'onLine', 'get').mockImplementation(() => online);
    const cursors: number[] = [];
    fetchMock.mockImplementation(async (input, init) => {
      if (input === PATH) return ok(detail(OPERATOR));
      const cursor = Number(new URL(String(input), 'http://localhost').searchParams.get('cursor'));
      cursors.push(cursor);
      expect(new Headers(init?.headers).get(CONVERSATION_OPERATOR_HEADER)).toBe(OPERATOR);
      if (cursor === 0) return page([message(1, '기존 대화')], 1);
      if (cursor === 1) return page([message(2, '연결 중 빠진 대화')], 2, true);
      return page([message(2, '연결 중 빠진 대화'), message(3, '이후 대화')], 3);
    });

    await render();
    hidden = true;
    online = false;
    await act(async () => {
      document.dispatchEvent(new Event('visibilitychange'));
      window.dispatchEvent(new Event('offline'));
      await vi.advanceTimersByTimeAsync(30_000);
    });
    expect(cursors).toEqual([0]);

    online = true;
    await act(async () => {
      window.dispatchEvent(new Event('online'));
      await vi.advanceTimersByTimeAsync(2_000);
    });
    expect(cursors).toEqual([0]);

    hidden = false;
    await act(async () => {
      document.dispatchEvent(new Event('visibilitychange'));
      await vi.advanceTimersByTimeAsync(1_001);
    });
    expect(cursors).toEqual([0, 1, 2]);
    const history = target.querySelector('[aria-labelledby=conversation-messages] ol');
    expect(
      [...history!.querySelectorAll('li > p:last-child')].map((item) => item.textContent),
    ).toEqual(['기존 대화', '연결 중 빠진 대화', '이후 대화']);
  });

  it.each([401, 403, 404])(
    '자동 조회가 %s이면 상담 정보를 지우고 요청을 중단한다',
    async (status) => {
      vi.useFakeTimers();
      vi.spyOn(document, 'hidden', 'get').mockReturnValue(false);
      vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(true);
      fetchMock.mockImplementation(async (input) => {
        if (input === PATH) return ok(detail(OPERATOR));
        return String(input).includes('cursor=0')
          ? page([message(1, '기존 대화')], 1)
          : Response.json({ dataHeader: { success: false, resultCode: 'fixture' } }, { status });
      });

      await render();
      expect(target.textContent).toContain('기존 대화');
      const inboxLink = target.querySelector<HTMLAnchorElement>('a[href="/support/conversations"]');
      if (status === 403) button('새 메시지 확인')?.focus();
      else inboxLink?.focus();
      await act(async () => {
        await vi.advanceTimersByTimeAsync(30_000);
      });
      expect(target.textContent).not.toContain('기존 대화');
      expect(target.textContent).not.toContain('상담 정보');
      expect(document.activeElement).toBe(status === 403 ? target.querySelector('h1') : inboxLink);
      expect(fetchMock).toHaveBeenCalledTimes(3);
    },
  );

  it.each([
    { header: '2', wait: 2_000 },
    { header: null, wait: 3_000 },
    { header: '99999999999', wait: 3_600_000 },
  ])(
    '자동 조회 429 ($header) 뒤 연결·탭이 돌아와도 수동으로 마지막 커서부터 재시도한다',
    async ({ header, wait }) => {
      vi.useFakeTimers();
      vi.spyOn(document, 'hidden', 'get').mockReturnValue(false);
      vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(true);
      let limited = false;
      fetchMock.mockImplementation(async (input) => {
        if (input === PATH) return ok(detail(OPERATOR));
        if (input === `${PATH}/messages?cursor=0&size=20`)
          return page([message(1, '기존 대화')], 1);
        if (limited) return page([message(2, '다시 읽은 대화')], 2);
        limited = true;
        const response = apiFailure(429, 'GATEWAY_006');
        if (header !== null) response.headers.set('Retry-After', header);
        return response;
      });

      // 상세는 메시지와 따로 30초마다 다시 읽는다(#473). 여기서는 메시지 조회만 센다
      const messageReads = () =>
        fetchMock.mock.calls.map(([path]) => path).filter((path) => path !== PATH);
      await render();
      const refreshButton = button('새 메시지 확인');
      refreshButton?.focus();
      await act(async () => vi.advanceTimersByTimeAsync(10_000));
      expect(target.querySelector(MESSAGES)?.textContent).toContain(
        '메시지 자동 갱신을 일시 중지했습니다.',
      );
      expect(target.textContent).toContain('기존 대화');
      expect(target.querySelector(MESSAGES)?.textContent).toContain('이전에 확인한 메시지입니다.');
      expect(document.activeElement).toBe(refreshButton);
      await act(async () => button(RESUME_MESSAGES)?.click());
      expect(messageReads()).toHaveLength(2);
      expect(button(RESUME_MESSAGES)?.getAttribute('aria-disabled')).toBe('true');
      await act(async () => {
        window.dispatchEvent(new Event('online'));
        document.dispatchEvent(new Event('visibilitychange'));
        await vi.advanceTimersByTimeAsync(wait - 1);
      });
      expect(button(RESUME_MESSAGES)?.getAttribute('aria-disabled')).toBe('true');
      await act(async () => vi.advanceTimersByTimeAsync(1));
      expect(button(RESUME_MESSAGES)?.getAttribute('aria-disabled')).toBe('false');
      await act(async () => {
        window.dispatchEvent(new Event('online'));
        document.dispatchEvent(new Event('visibilitychange'));
        await vi.advanceTimersByTimeAsync(30_000);
      });
      expect(messageReads()).toHaveLength(2);

      await act(async () => button(RESUME_MESSAGES)?.click());
      expect(fetchMock.mock.calls[0]?.[0]).toBe(PATH);
      expect(messageReads()).toEqual([
        `${PATH}/messages?cursor=0&size=20`,
        `${PATH}/messages?cursor=1&size=20`,
        `${PATH}/messages?cursor=1&size=20`,
      ]);
      expect(target.textContent).toContain('다시 읽은 대화');
      expect(target.querySelector(MESSAGES)?.textContent).not.toContain(
        '이전에 확인한 메시지입니다.',
      );
    },
  );

  it('429 수동 재개를 기다리는 중에는 답장 후 갱신도 진행 중인 조회를 대체하지 않는다', async () => {
    vi.useFakeTimers();
    vi.spyOn(document, 'hidden', 'get').mockReturnValue(false);
    vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(true);
    const rateLimited = apiFailure(429, 'GATEWAY_006');
    rateLimited.headers.set('Retry-After', '2');
    let finishManual!: (response: Response) => void;
    const manual = new Promise<Response>((resolve) => {
      finishManual = resolve;
    });
    fetchMock
      .mockResolvedValueOnce(page([message(1, '기존 대화')], 1))
      .mockResolvedValueOnce(rateLimited)
      .mockReturnValueOnce(manual)
      .mockResolvedValueOnce(page([], 2));

    const onReadDenied = vi.fn();
    const onReadMissing = vi.fn();
    async function renderMessages(refresh: number) {
      await act(async () => {
        root.render(
          <ConversationMessages
            conversationId={ID}
            operatorId={OPERATOR}
            refresh={refresh}
            sentReplies={[]}
            onReadDenied={onReadDenied}
            onReadMissing={onReadMissing}
          />,
        );
      });
    }

    await renderMessages(0);
    await act(async () => vi.advanceTimersByTimeAsync(10_000));
    await act(async () => vi.advanceTimersByTimeAsync(2_000));
    await act(async () => button(RESUME_MESSAGES)?.click());
    const manualSignal = fetchMock.mock.calls[2]?.[1]?.signal;
    expect(manualSignal?.aborted).toBe(false);
    expect(target.textContent).toContain('메시지를 갱신하는 중…');

    await renderMessages(1);
    expect(manualSignal?.aborted).toBe(false);
    expect(fetchMock).toHaveBeenCalledTimes(3);
    await act(async () => finishManual(page([message(2, '다시 읽은 대화')], 2)));

    expect(fetchMock.mock.calls.map(([path]) => path)).toEqual(
      [0, 1, 1, 2].map((cursor) => `${PATH}/messages?cursor=${cursor}&size=20`),
    );
    expect(target.textContent).toContain('다시 읽은 대화');
  });

  it.each(['자동 조회', '답장 전송'])(
    '%s 중 계정 전환을 확인하면 이전 대화와 초안을 제거한다',
    async (action) => {
      vi.useFakeTimers();
      vi.spyOn(document, 'hidden', 'get').mockReturnValue(false);
      vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(true);
      fetchMock.mockImplementation(async (input) => {
        if (input === PATH) return ok(detail(OPERATOR));
        return input === `${PATH}/messages?cursor=0&size=20`
          ? page([message(1, '이전 계정 대화')], 1)
          : apiFailure(401, CONVERSATION_SESSION_CHANGED);
      });

      await render();
      await enterReply('이전 계정 초안');
      expect(textarea().value).toBe('이전 계정 초안');
      expect(target.textContent).toContain('이전 계정 대화');
      if (action === '답장 전송') await act(async () => button('답장 보내기')?.click());
      await act(async () => vi.advanceTimersByTimeAsync(30_000));

      expect(target.querySelector('textarea')).toBeNull();
      expect(target.textContent).not.toContain('이전 계정 대화');
      expect(target.textContent).not.toContain('상담 정보');
      expect(target.textContent).toContain('이 상담을 열었던 계정으로 다시 로그인해 주세요.');
      expect(fetchMock).toHaveBeenCalledTimes(3);
    },
  );

  it('내 계정으로 본문 없이 한 번만 수락하고 서버가 반환한 상담 정보를 보여준다', async () => {
    fetchMock.mockImplementation(async (input) => {
      if (input === `${PATH}/assign`) return ok(detail(OPERATOR));
      return input === PATH ? ok(detail()) : page([], 0);
    });

    await render();
    expect(target.querySelector(OVERVIEW)?.textContent).toContain('담당자미지정');
    expect(target.querySelector(OVERVIEW)?.textContent).not.toContain('담당 운영자 ID');
    const accept = button('내가 수락하기');
    expect(accept).toBeDefined();
    await act(async () => {
      accept?.click();
      accept?.click();
    });

    const writes = fetchMock.mock.calls.filter(([path]) => path === `${PATH}/assign`);
    expect(writes).toHaveLength(1);
    expect(writes[0]?.[1]?.method).toBe('POST');
    expect(writes[0]?.[1]?.body).toBeUndefined();
    expect(new Headers(writes[0]?.[1]?.headers).get(CONVERSATION_OPERATOR_HEADER)).toBe(OPERATOR);
    expect(target.textContent).toContain('상담을 수락했습니다.');
    expect(target.textContent).toContain('내 담당');
    expect(target.querySelector(OVERVIEW)?.textContent).toContain(`담당 운영자 ID${OPERATOR}`);
    expect(target.textContent).toContain('AI 자동 답변은 중지되었습니다.');
    expect(button('내가 수락하기')).toBeUndefined();
  });

  it('수락에서 계정 전환이 확인되면 이전 상세와 대화 이력을 지운다', async () => {
    fetchMock.mockImplementation(async (input) => {
      if (input === PATH) return ok(detail());
      return input === `${PATH}/assign`
        ? apiFailure(401, CONVERSATION_SESSION_CHANGED)
        : page([message(1, '이전 계정 대화')], 1);
    });

    await render();
    expect(target.textContent).toContain('이전 계정 대화');
    await act(async () => button('내가 수락하기')?.click());

    expect(button('내가 수락하기')).toBeUndefined();
    expect(target.textContent).not.toContain('이전 계정 대화');
    expect(target.textContent).not.toContain('상담 정보');
    expect(target.textContent).toContain('이 상담을 열었던 계정으로 다시 로그인해 주세요.');
  });

  it('계정 전환이 확인된 뒤 늦게 온 종료 권한 확인 실패로 초안을 복원하지 않는다', async () => {
    vi.useFakeTimers();
    vi.spyOn(document, 'hidden', 'get').mockReturnValue(false);
    vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(true);
    let initialDetail = true;
    let finishCloseRead!: (response: Response) => void;
    const closeRead = new Promise<Response>((resolve) => {
      finishCloseRead = resolve;
    });
    fetchMock.mockImplementation(async (input) => {
      if (input === PATH) {
        if (!initialDetail) return closeRead;
        initialDetail = false;
        return ok(detail(OPERATOR));
      }
      return input === `${PATH}/messages?cursor=0&size=20`
        ? page([message(1, '이전 계정 대화')], 1)
        : apiFailure(401, CONVERSATION_SESSION_CHANGED);
    });

    await render();
    await enterReply('이전 계정 초안');
    await act(async () => button('상담 종료')?.click());
    await act(async () => button('종료 확인')?.click());
    await act(async () => vi.advanceTimersByTimeAsync(10_000));
    await act(async () => finishCloseRead(apiFailure(401, 'SECURITY_001')));

    expect(target.querySelector('textarea')).toBeNull();
    expect(target.textContent).not.toContain('이전 계정 대화');
    expect(target.textContent).toContain('이 상담을 열었던 계정으로 다시 로그인해 주세요.');
    expect(writes('PATCH', `${PATH}/status`)).toHaveLength(0);
  });

  it('종료 성공과 계정 전환이 함께 도착하면 이전 초안을 지우고 상세를 재조회하지 않는다', async () => {
    vi.useFakeTimers();
    vi.spyOn(document, 'hidden', 'get').mockReturnValue(false);
    vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(true);
    let finishClose!: (response: Response) => void;
    const close = new Promise<Response>((resolve) => {
      finishClose = resolve;
    });
    let finishPoll!: (response: Response) => void;
    const poll = new Promise<Response>((resolve) => {
      finishPoll = resolve;
    });
    fetchMock.mockImplementation(async (input) => {
      if (input === PATH) return ok(detail(OPERATOR));
      if (input === `${PATH}/status`) return close;
      return input === `${PATH}/messages?cursor=0&size=20`
        ? page([message(1, '이전 계정 대화')], 1)
        : poll;
    });

    await render();
    await enterReply('이전 계정 초안');
    await act(async () => vi.advanceTimersByTimeAsync(10_000));
    await act(async () => button('상담 종료')?.click());
    await act(async () => button('종료 확인')?.click());
    expect(writes('PATCH', `${PATH}/status`)).toHaveLength(1);

    await act(async () => {
      finishClose(ok(closed()));
      await Promise.resolve();
      finishPoll(apiFailure(401, CONVERSATION_SESSION_CHANGED));
    });

    expect(target.querySelector('textarea')).toBeNull();
    expect(target.textContent).not.toContain('이전 계정 대화');
    expect(target.textContent).toContain('이 상담을 열었던 계정으로 다시 로그인해 주세요.');
    expect(fetchMock.mock.calls.filter(([input]) => input === PATH)).toHaveLength(2);
  });

  it('동시 수락 409 뒤 다른 운영자의 수락과 최신 이관 요청을 표시한다', async () => {
    const initial = detail();
    initial.events = [guestHandoff];
    const newRequest = {
      ...guestHandoff,
      actorType: metadata('SYSTEM', '자동 처리'),
      reason: metadata('AI_DECISION', 'AI 판단'),
      occurredAt: '2026-01-01T00:02:00Z',
    };
    const latest = detail('200');
    latest.conversation.handoffReason = newRequest.reason;
    latest.conversation.handoffRequestedAt = newRequest.occurredAt;
    latest.events = [
      guestHandoff,
      cancelledHandoff,
      newRequest,
      {
        kind: metadata('ASSIGNED', '상담원 배정'),
        fromStatus: newRequest.toStatus,
        toStatus: latest.conversation.status,
        actorType: metadata('ADMIN', '운영자'),
        assigneeMemberId: '200',
        reason: null,
        occurredAt: '2026-01-01T00:03:00Z',
      },
    ];
    let assignedElsewhere = false;
    fetchMock.mockImplementation(async (input) => {
      if (input === `${PATH}/assign`) {
        assignedElsewhere = true;
        return Response.json(
          { dataHeader: { success: false, resultCode: 'SUPPORT_021' }, dataBody: null },
          { status: 409 },
        );
      }
      return input === PATH ? ok(assignedElsewhere ? latest : initial) : page([], 0);
    });

    await render();
    expect(button('내가 수락하기')).toBeDefined();
    expect(target.querySelector(OVERVIEW)?.textContent).toContain('이관 요청 주체비회원 고객');
    await act(async () => button('내가 수락하기')?.click());

    expect(fetchMock.mock.calls.filter(([path]) => path === PATH)).toHaveLength(2);
    expect(fetchMock.mock.calls.filter(([path]) => path === `${PATH}/assign`)).toHaveLength(1);
    expect(target.querySelector('[role="alert"]')?.textContent).toBe(
      '다른 운영자가 먼저 수락했습니다.',
    );
    const overview = target.querySelector(OVERVIEW);
    expect(overview?.textContent).toContain('담당자다른 운영자 담당');
    expect(overview?.textContent).toContain('담당 운영자 ID200');
    expect(overview?.textContent).toContain('이관 요청 주체자동 처리');
    expect(overview?.textContent).toContain('이관 사유AI 판단');
    const requestedAt = overview?.querySelector('time');
    expect(requestedAt?.dateTime).toBe(newRequest.occurredAt);
    expect(requestedAt?.textContent).toBe(formatDateTime(newRequest.occurredAt));
    expect(overview?.textContent).not.toContain('비회원 고객');
    expect(button('내가 수락하기')).toBeUndefined();
  });

  it('배정 이력의 대상 ID를 현재 담당자와 별도로 실제 배정 시점 순서에 표시한다', async () => {
    const latest = detail('400');
    const firstAssignment = {
      kind: metadata('ASSIGNED', '상담원 배정'),
      fromStatus: guestHandoff.toStatus,
      toStatus: latest.conversation.status,
      actorType: metadata('ADMIN', '운영자'),
      assigneeMemberId: '200',
      reason: null,
      occurredAt: '2026-01-01T00:02:00Z',
    } satisfies ConversationDetail['events'][number];
    latest.events = [
      firstAssignment,
      {
        ...firstAssignment,
        fromStatus: firstAssignment.toStatus,
        assigneeMemberId: '400',
        occurredAt: '2026-01-01T00:03:00Z',
      },
      { ...firstAssignment, assigneeMemberId: null, occurredAt: '2026-01-01T00:04:00Z' },
    ];
    fetchMock.mockResolvedValueOnce(ok(latest)).mockResolvedValueOnce(page([], 0));

    await render(false, false, null);
    expect(target.querySelector(OVERVIEW)?.textContent).toContain('담당자배정됨');
    expect(target.querySelector(OVERVIEW)?.textContent).toContain('담당 운영자 ID400');
    const history = target.querySelector(EVENTS);
    expect(
      Array.from(history?.querySelectorAll('li') ?? [], (row) => ({
        target: row.querySelector('p:nth-child(3)')?.textContent,
        dateTime: row.querySelector('time')?.dateTime,
      })),
    ).toEqual([
      { target: '배정된 담당자 ID 200', dateTime: latest.events[0]?.occurredAt },
      { target: '배정된 담당자 ID 400', dateTime: latest.events[1]?.occurredAt },
      { target: undefined, dateTime: latest.events[2]?.occurredAt },
    ]);
  });

  it('조회 권한만 있는 운영자는 이관 요청 주체와 메시지를 읽고 수락 버튼은 보지 않는다', async () => {
    const waiting = detail();
    waiting.events = [guestHandoff];
    fetchMock.mockImplementation(async (input) =>
      input === PATH ? ok(waiting) : page([message(1, '문의 내용')], 1),
    );

    await render(false);
    const overview = target.querySelector(OVERVIEW);
    expect(overview?.textContent).toContain('이관 사유고객 요청');
    expect(overview?.textContent).toContain('이관 요청 주체비회원 고객');
    expect(target.textContent).toContain('문의 내용');
    expect(button('내가 수락하기')).toBeUndefined();
    expect(target.querySelector('details')?.textContent).toContain('상담 상태와 담당자 확인');
    expect(target.querySelector('details')?.textContent).not.toContain('대기 중인 상담 수락');
  });

  it.each([false, true])(
    '현재 이관 요청의 빈 상태를 표시한다 (취소 이력 %s)',
    async (cancelled) => {
      const unrequested = detail();
      unrequested.conversation.status = metadata('AI_ACTIVE', 'AI 상담 중');
      unrequested.conversation.handoffReason = null;
      unrequested.conversation.handoffRequestedAt = null;
      unrequested.events = cancelled ? [guestHandoff, cancelledHandoff] : [];
      fetchMock.mockImplementation(async (input) =>
        input === PATH ? ok(unrequested) : page([], 0),
      );

      await render(false);
      const overview = target.querySelector(OVERVIEW);
      expect(overview?.textContent).toContain('현재 이관 요청이 없습니다.');
      expect(overview?.textContent?.includes('마지막 요청이 취소되었습니다.')).toBe(cancelled);
      expect(overview?.textContent).not.toContain('고객 요청');
      const history = target.querySelector(EVENTS);
      expect(history?.textContent).toContain(
        cancelled ? '상담원 연결 취소' : '아직 처리 이력이 없습니다.',
      );
      expect(target.querySelector(MESSAGES)?.textContent).toContain(EMPTY_MESSAGES);
    },
  );

  it.each([
    ['시각 불일치', [{ ...guestHandoff, occurredAt: '2025-12-31T23:59:00Z' }]],
    ['사유 불일치', [{ ...guestHandoff, reason: metadata('AI_DECISION', 'AI 판단') }]],
    ['최신 이력이 취소', [guestHandoff, cancelledHandoff]],
  ] as const)('이관 요약과 이력이 맞지 않으면 주체를 추정하지 않는다 (%s)', async (_, events) => {
    const waiting = detail();
    waiting.events = [...events];
    fetchMock.mockImplementation(async (input) => (input === PATH ? ok(waiting) : page([], 0)));

    await render(false);
    const overview = target.querySelector(OVERVIEW);
    expect(overview?.textContent).toContain('이관 사유고객 요청');
    expect(overview?.textContent).toContain('이관 요청 주체기록 없음');
    expect(overview?.textContent).not.toContain('이관 요청 주체비회원 고객');
  });

  const aiHandoff = {
    ...guestHandoff,
    actorType: metadata('SYSTEM', '자동 처리'),
    reason: metadata('AI_DECISION', 'AI 판단'),
    reasonDetail: metadata('SENSITIVE_INFO', '민감 정보'),
  } satisfies ConversationDetail['events'][number];

  async function renderDetail(shown: ConversationDetail) {
    fetchMock.mockImplementation(async (input) => (input === PATH ? ok(shown) : page([], 0)));
    await render(false);
  }

  function overviewField(label: string) {
    return [...target.querySelectorAll(`${OVERVIEW} dt`)].find((node) => node.textContent === label)
      ?.nextElementSibling?.textContent;
  }

  it('현재 AI 판단 이관의 세부 사유를 서버 이름으로 개요와 처리 이력에 보인다', async () => {
    const waiting = detail();
    waiting.conversation.handoffReason = aiHandoff.reason;
    waiting.events = [
      {
        ...aiHandoff,
        reasonDetail: metadata('COMPLAINT', '불만'),
        occurredAt: '2025-12-31T23:00:00Z',
      },
      { ...cancelledHandoff, occurredAt: '2025-12-31T23:10:00Z' },
      aiHandoff,
    ];
    await renderDetail(waiting);
    expect(overviewField('이관 사유')).toBe('AI 판단 (민감 정보)');
    expect(overviewField('이관 요청 주체')).toBe('자동 처리');
    const rows = [...target.querySelectorAll(`${EVENTS} li`)].map((row) => row.textContent);
    expect(rows[0]).toContain('AI 판단 (불만)');
    expect(rows[1]).not.toContain('(');
    expect(rows[2]).toContain('AI 판단 (민감 정보)');
  });

  it.each([
    ['null', { ...aiHandoff, reasonDetail: null }],
    ['키 없음', { ...guestHandoff, actorType: aiHandoff.actorType, reason: aiHandoff.reason }],
  ])('세부 사유가 %s 이면 이관 사유만 보인다', async (_, event) => {
    const waiting = detail();
    waiting.conversation.handoffReason = aiHandoff.reason;
    waiting.events = [event];
    await renderDetail(waiting);
    expect(overviewField('이관 사유')).toBe('AI 판단');
    expect(target.querySelector(`${EVENTS} li`)?.textContent).toContain(
      '· 자동 처리 · AI 판단2026',
    );
  });

  it.each([
    ['시각 불일치', [{ ...aiHandoff, occurredAt: '2025-12-31T23:59:00Z' }]],
    ['최신 이력이 취소', [aiHandoff, cancelledHandoff]],
  ])('현재 이관과 맞지 않는 이력의 세부 사유는 개요에 붙이지 않는다 (%s)', async (_, events) => {
    const waiting = detail();
    waiting.conversation.handoffReason = aiHandoff.reason;
    waiting.events = events;
    await renderDetail(waiting);
    expect(overviewField('이관 사유')).toBe('AI 판단');
    expect(overviewField('이관 요청 주체')).toBe('기록 없음');
  });

  const PREVIOUS = '[aria-labelledby="conversation-previous"]';
  const previousConversation = {
    ...detail().conversation,
    id: '1234567890123456000',
    status: metadata('RESOLVED', '해결'),
    customerType: metadata('MEMBER', '회원 고객'),
    memberId: '777000777',
    messageCount: 1234,
  };

  it('상담 정보와 직전 상담에 서버의 분류 · 긴급도를 보인다', async () => {
    const classified = {
      category: metadata('DELIVERY', '배송'),
      urgency: metadata('URGENT', '긴급'),
    };
    await renderDetail({
      ...detail(),
      conversation: { ...detail().conversation, ...classified },
      previousConversation: { ...previousConversation, ...classified },
    });
    expect(overviewField('분류')).toBe('배송');
    expect(overviewField('긴급도')).toBe('긴급');
    const previous = target.querySelector(PREVIOUS)!;
    expect([...previous.querySelectorAll('dd')].map((node) => node.textContent)).toEqual(
      expect.arrayContaining(['배송', '긴급']),
    );
  });

  it.each([
    ['null', { category: null, urgency: null }],
    ['키 없음', {}],
  ])('분류 · 긴급도가 %s 이면 상담 정보에 기록 없음으로 보인다', async (_, extra) => {
    await renderDetail({ ...detail(), conversation: { ...detail().conversation, ...extra } });
    expect(overviewField('분류')).toBe('기록 없음');
    expect(overviewField('긴급도')).toBe('기록 없음');
  });

  it('같은 고객의 직전 상담 요약과 링크를 보이고 회원 아이디는 보이지 않는다', async () => {
    await renderDetail({ ...detail(), previousConversation });
    const previous = target.querySelector(PREVIOUS);
    expect(previous?.querySelector('h2')?.textContent).toBe('같은 고객의 직전 상담');
    expect(
      [...previous!.querySelectorAll('dt')].map((node) => [
        node.textContent,
        node.nextElementSibling?.textContent,
      ]),
    ).toEqual([
      ['상태', '해결'],
      ['이관 사유', '고객 요청'],
      ['이관 요청 시각', formatDateTime('2026-01-01T00:00:00Z')],
      ['메시지 수', '1,234건'],
    ]);
    expect(previous?.querySelector('a')?.getAttribute('href')).toBe(
      '/support/conversations/1234567890123456000',
    );
    expect(target.textContent).not.toContain('777000777');
  });

  it('직전 상담이 이관된 적 없으면 이관 줄을 두지 않고, 링크는 인박스 조건을 잇는다', async () => {
    const shown = {
      ...detail(),
      previousConversation: {
        ...previousConversation,
        handoffReason: null,
        handoffRequestedAt: null,
      },
    };
    fetchMock.mockImplementation(async (input) => (input === PATH ? ok(shown) : page([], 0)));
    const inbox = '?status=HUMAN_ACTIVE&assignee=ME&page=2';
    await act(async () => {
      root.render(
        <ConversationDetailScreen
          conversationId={ID}
          operatorId={OPERATOR}
          canAssign={false}
          canManage={false}
          inboxHref={`/support/conversations${inbox}`}
        />,
      );
    });
    const previous = target.querySelector(PREVIOUS);
    expect([...previous!.querySelectorAll('dt')].map((node) => node.textContent)).toEqual([
      '상태',
      '메시지 수',
    ]);
    expect(previous?.querySelector('a')?.getAttribute('href')).toBe(
      `/support/conversations/1234567890123456000${inbox}`,
    );
  });

  it.each([
    ['null', { previousConversation: null }],
    ['키 없음', {}],
  ])('직전 상담이 %s 이면 영역을 두지 않는다', async (_, extra) => {
    await renderDetail({ ...detail(), ...extra });
    expect(target.querySelector(OVERVIEW)).not.toBeNull();
    expect(target.querySelector(PREVIOUS)).toBeNull();
  });

  it('다음 커서의 메시지를 순번으로 병합하고 평문으로 표시한다', async () => {
    const first = message(1, '<b>문의입니다</b>');
    const second = message(2, '상담원 메시지');
    fetchMock.mockImplementation(async (input) => {
      if (input === PATH) return ok(detail());
      if (input === `${PATH}/messages?cursor=0&size=20`) return page([first], 1, true);
      if (input === `${PATH}/messages?cursor=1&size=20`) return page([second, first], 2);
      return page([], 2);
    });

    await render();
    expect(button('다음 메시지 보기')).toBeDefined();
    await act(async () => button('다음 메시지 보기')?.click());
    expect(fetchMock).toHaveBeenCalledWith(
      `${PATH}/messages?cursor=1&size=20`,
      expect.objectContaining({ credentials: 'same-origin' }),
    );
    const history = target.querySelector('[aria-labelledby="conversation-messages"]');
    expect([...history!.querySelectorAll('li')].map((node) => node.textContent)).toEqual([
      '고객<b>문의입니다</b>',
      '상담원상담원 메시지',
    ]);
    expect(history?.querySelector('b')).toBeNull();
    expect(button('새 메시지 확인')).toBeDefined();
  });

  function textarea() {
    return target.querySelector<HTMLTextAreaElement>('textarea')!;
  }

  async function enterReply(content: string) {
    await act(async () => {
      const setValue = Object.getOwnPropertyDescriptor(
        HTMLTextAreaElement.prototype,
        'value',
      )!.set!;
      setValue.call(textarea(), content);
      textarea().dispatchEvent(new Event('input', { bubbles: true }));
    });
  }

  function writes(method: string, path: string) {
    return fetchMock.mock.calls.filter(
      ([input, init]) => input === path && init?.method === method,
    );
  }

  function apiFailure(status: number, resultCode: string) {
    return Response.json(
      { dataHeader: { success: false, resultCode }, dataBody: null },
      { status },
    );
  }

  function closed(assigneeMemberId = OPERATOR): ConversationDetail {
    const latest = detail(assigneeMemberId);
    const previousStatus = latest.conversation.status;
    latest.conversation.status = metadata('CLOSED', '종료됨');
    latest.events = [
      {
        kind: metadata('STATUS_CHANGED', '상담 종료 처리'),
        fromStatus: previousStatus,
        toStatus: latest.conversation.status,
        actorType: metadata('ADMIN', '운영자'),
        assigneeMemberId: null,
        reason: null,
        occurredAt: '2026-01-02T00:00:00Z',
      },
    ];
    return latest;
  }

  function resolved(assigneeMemberId = OPERATOR): ConversationDetail {
    const latest = closed(assigneeMemberId);
    latest.conversation.status = metadata('RESOLVED', '해결됨');
    latest.events = latest.events.map((event) => ({
      ...event,
      kind: metadata('STATUS_CHANGED', '상담 해결 처리'),
      toStatus: latest.conversation.status,
    }));
    return latest;
  }

  it('답장 연타를 막고 응답의 메시지 뒤에 있는 미확인 페이지를 건너뛰지 않는다', async () => {
    const sent = message(3, '서버가 반환한 답장');
    const received = message(2, '읽지 않은 메시지');
    let sentOnce = false;
    fetchMock.mockImplementation(async (input, init) => {
      if (input === PATH) return ok(detail(OPERATOR));
      if (input === `${PATH}/messages` && init?.method === 'POST') {
        sentOnce = true;
        return ok(sent);
      }
      if (input === `${PATH}/messages?cursor=0&size=20`) return page([message(1, '문의')], 1);
      if (input === `${PATH}/messages?cursor=1&size=20` && sentOnce)
        return page([received, sent], 3);
      return page([], 3);
    });
    await render();
    expect(button('답장 보내기')?.disabled).toBe(true);
    await enterReply('   ');
    expect(button('답장 보내기')?.disabled).toBe(true);
    await enterReply('a'.repeat(2001));
    expect(button('답장 보내기')?.disabled).toBe(true);
    await enterReply('본문\0');
    expect(button('답장 보내기')?.disabled).toBe(true);
    await enterReply('입력한 답장');
    const send = button('답장 보내기')!;
    await act(async () => {
      send.click();
      send.click();
    });

    const replies = writes('POST', `${PATH}/messages`);
    expect(replies).toHaveLength(1);
    expect(replies[0]?.[1]?.body).toBe(JSON.stringify({ content: '입력한 답장' }));
    expect(new Headers(replies[0]?.[1]?.headers).get('idempotency-key')).toMatch(
      /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/,
    );
    expect(textarea().value).toBe('');
    expect(target.textContent).toContain('답장을 보냈습니다.');
    const history = target.querySelector('[aria-labelledby="conversation-messages"]')!;
    expect([...history.querySelectorAll('li')].map((node) => node.textContent)).toEqual([
      '고객문의',
      '상담원읽지 않은 메시지',
      '상담원서버가 반환한 답장',
    ]);
    expect(
      fetchMock.mock.calls.some(([path]) => path === `${PATH}/messages?cursor=3&size=20`),
    ).toBe(false);
  });

  it.each(['network', 'busy'])(
    '답장 결과가 불명확하거나 잠금 경합이면 원래 키와 본문만 명시적으로 다시 보낸다 (%s)',
    async (failure) => {
      let replyCount = 0;
      const sent = message(2, '서버에 저장된 답장');
      fetchMock.mockImplementation(async (input, init) => {
        if (input === PATH)
          return ok(failure === 'network' && replyCount > 0 ? closed() : detail(OPERATOR));
        if (input === `${PATH}/messages` && init?.method === 'POST') {
          replyCount += 1;
          if (replyCount > 1) return ok(sent);
          if (failure === 'network') throw new TypeError('network');
          return apiFailure(409, 'SUPPORT_012');
        }
        return page([], 0);
      });

      const content = ' 같은 답장\n';
      await render();
      await enterReply(content);
      await act(async () => button('답장 보내기')?.click());

      expect(textarea().value).toBe(content);
      expect(textarea().readOnly).toBe(true);
      expect(button('상담 종료')).toBeUndefined();
      expect(button('답장 보내기')).toBeUndefined();
      expect(replyCount).toBe(1);
      expect(target.textContent).toContain('답장 결과를 확인하지 못했습니다.');
      if (failure === 'network') expect(target.textContent).toContain('종료됨');

      await act(async () => button('같은 답장 다시 보내기')?.click());
      const attempts = writes('POST', `${PATH}/messages`).map(([, init]) => ({
        key: new Headers(init?.headers).get('idempotency-key'),
        body: init?.body,
      }));
      expect(attempts).toHaveLength(2);
      expect(attempts[1]).toEqual(attempts[0]);
      expect(attempts[0]?.body).toBe(JSON.stringify({ content }));
      expect(target.textContent).toContain('서버에 저장된 답장');
      expect(button('같은 답장 다시 보내기')).toBeUndefined();
    },
  );

  it.each(['SUPPORT_023', 'SUPPORT_014'])(
    '답장 409 이후 최신 상세를 표시하고 자동으로 다시 보내지 않는다 (%s)',
    async (code) => {
      let conflict = false;
      fetchMock.mockImplementation(async (input, init) => {
        if (input === PATH) return ok(detail(conflict ? '200' : OPERATOR));
        if (input === `${PATH}/messages` && init?.method === 'POST') {
          conflict = true;
          return apiFailure(409, code);
        }
        return page([], 0);
      });
      await render();
      await enterReply('저장할 답장');
      await act(async () => button('답장 보내기')?.click());

      expect(writes('POST', `${PATH}/messages`)).toHaveLength(1);
      expect(target.textContent).toContain('200');
      expect(target.textContent).toContain(
        code === 'SUPPORT_023' ? '담당자가 바뀌었습니다.' : '기존 전송과 충돌했습니다.',
      );
      expect(textarea().value).toBe('저장할 답장');
      expect(textarea().readOnly).toBe(true);
      expect(button('같은 답장 다시 보내기')).toBeUndefined();
      expect(button('상담 종료')).toBeUndefined();
    },
  );

  it.each([
    { canManage: false, assignee: OPERATOR },
    { canManage: true, assignee: '200' },
  ])(
    '상담을 관리할 수 없으면 답장 및 종료를 제공하지 않는다 (%o)',
    async ({ canManage, assignee }) => {
      fetchMock.mockImplementation(async (input) =>
        input === PATH ? ok(detail(assignee)) : page([], 0),
      );
      await render(true, canManage);
      expect(target.querySelector('textarea')).toBeNull();
      expect(button('상담 종료')).toBeUndefined();
      expect(button('해결 처리')).toBeUndefined();
      const help = target.querySelector('details');
      expect(help?.textContent).toContain('처리 이력 확인');
      expect(help?.textContent).not.toContain('답장 보내기 전 확인');
      expect(help?.textContent).not.toContain('상담 종료 확인');
    },
  );

  it('종료 확인의 초기 초점과 Escape 복귀를 지원하고 확인할 때만 종료한다', async () => {
    let patchCount = 0;
    fetchMock.mockImplementation(async (input, init) => {
      if (input === PATH) return ok(patchCount ? closed() : detail(OPERATOR));
      if (input === `${PATH}/status` && init?.method === 'PATCH') {
        patchCount += 1;
        return ok(closed());
      }
      return page([], 0);
    });
    await render();
    await act(async () => button('상담 종료')?.click());
    expect(document.activeElement).toBe(button('취소'));
    expect(patchCount).toBe(0);
    await act(async () => {
      button('취소')?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    });
    expect(document.activeElement).toBe(button('상담 종료'));
    expect(button('종료 확인')).toBeUndefined();
    expect(patchCount).toBe(0);

    await act(async () => button('상담 종료')?.click());
    const confirm = button('종료 확인')!;
    await act(async () => {
      confirm.click();
      confirm.click();
    });
    const patches = writes('PATCH', `${PATH}/status`);
    expect(patches).toHaveLength(1);
    expect(patches[0]?.[1]?.body).toBe(JSON.stringify({ status: 'CLOSED' }));
    expect(new Headers(patches[0]?.[1]?.headers).has('idempotency-key')).toBe(false);
    expect(fetchMock.mock.calls.filter(([path]) => path === PATH)).toHaveLength(3);
    expect(target.textContent).toContain('상담 종료 처리');
    expect(target.textContent).toContain('상담을 종료했습니다.');
    expect(document.activeElement?.textContent).toBe('상담을 종료했습니다.');
    expect(button('상담 종료')).toBeUndefined();
    expect(button('답장 보내기')).toBeUndefined();
  });

  it.each(['closed', 'changed'])(
    '확인 중 상태나 담당자가 바뀌었으면 종료 요청을 생략한다 (%s)',
    async (change) => {
      let detailReads = 0;
      fetchMock.mockImplementation(async (input) => {
        if (input !== PATH) return page([], 0);
        detailReads += 1;
        if (detailReads === 1) return ok(detail(OPERATOR));
        return ok(change === 'closed' ? closed() : detail('200'));
      });
      await render();
      await act(async () => button('상담 종료')?.click());
      await act(async () => button('종료 확인')?.click());
      expect(writes('PATCH', `${PATH}/status`)).toHaveLength(0);
      expect(button('상담 종료')).toBeUndefined();
      expect(target.textContent).toContain(
        change === 'closed' ? '상담 종료 처리' : '담당자가 바뀌었습니다.',
      );
    },
  );

  it('종료 API가 반환한 완료 상태와 이력은 후속 상세 조회가 실패해도 유지한다', async () => {
    let patchSent = false;
    fetchMock.mockImplementation(async (input, init) => {
      if (input === PATH) return patchSent ? apiFailure(503, 'TEMPORARY') : ok(detail(OPERATOR));
      if (input === `${PATH}/status` && init?.method === 'PATCH') {
        patchSent = true;
        return ok(closed());
      }
      return page([], 0);
    });
    await render();
    await act(async () => button('상담 종료')?.click());
    await act(async () => button('종료 확인')?.click());

    expect(fetchMock.mock.calls.filter(([path]) => path === PATH)).toHaveLength(3);
    expect(target.textContent).toContain('상담 종료 처리');
    expect(target.textContent).toContain('불러오지 못했습니다.');
    expect(button('상담 종료')).toBeUndefined();
    expect(button('답장 보내기')).toBeUndefined();
  });

  it('종료 결과 불명 뒤 상세 조회가 종료를 확인해도 PATCH를 자동으로 반복하지 않는다', async () => {
    let patchSent = false;
    fetchMock.mockImplementation(async (input, init) => {
      if (input === PATH) return ok(patchSent ? closed() : detail(OPERATOR));
      if (input === `${PATH}/status` && init?.method === 'PATCH') {
        patchSent = true;
        throw new TypeError('network');
      }
      return page([], 0);
    });
    await render();
    await act(async () => button('상담 종료')?.click());
    await act(async () => button('종료 확인')?.click());

    expect(writes('PATCH', `${PATH}/status`)).toHaveLength(1);
    expect(target.textContent).toContain('상담 종료 처리');
    expect(target.textContent).toContain('상담을 종료했습니다.');
    expect(button('상담 종료')).toBeUndefined();
  });

  it.each([
    { status: 401, code: 'SECURITY_001', notice: '로그인이 만료되어', blocked: false },
    { status: 403, code: 'SECURITY_005', notice: '권한이 없어', blocked: true },
  ])('답장 요청이 거절되면 입력을 보존하고 권한 안내를 표시한다 (%s)', async (failure) => {
    fetchMock.mockImplementation(async (input, init) => {
      if (input === PATH) return ok(detail(OPERATOR));
      if (init?.method === 'POST') return apiFailure(failure.status, failure.code);
      return page([], 0);
    });
    await render();
    await enterReply('아직 보내지 않은 답장');
    await act(async () => button('답장 보내기')?.click());

    expect(writes('POST', `${PATH}/messages`)).toHaveLength(1);
    expect(fetchMock.mock.calls.filter(([path]) => path === PATH)).toHaveLength(1);
    expect(target.textContent).toContain(failure.notice);
    expect(textarea().value).toBe('아직 보내지 않은 답장');
    expect(textarea().readOnly).toBe(failure.blocked);
    expect(!!button('상담 종료')).toBe(!failure.blocked);
    const help = target.querySelector('details');
    expect(help?.textContent).toContain('상담 상태와 담당자 확인');
    expect(help?.textContent?.includes('답장 보내기 전 확인')).toBe(!failure.blocked);
  });

  it('종료 요청이 409로 거절되면 최신 상태를 읽고 종료를 자동으로 반복하지 않는다', async () => {
    let patchSent = false;
    fetchMock.mockImplementation(async (input, init) => {
      if (input === PATH) {
        const latest = detail(OPERATOR);
        if (patchSent) latest.conversation.status = metadata('RESOLVED', '해결됨');
        return ok(latest);
      }
      if (input === `${PATH}/status` && init?.method === 'PATCH') {
        patchSent = true;
        return apiFailure(409, 'SUPPORT_020');
      }
      return page([], 0);
    });
    await render();
    await act(async () => button('상담 종료')?.click());
    await act(async () => button('종료 확인')?.click());

    expect(writes('PATCH', `${PATH}/status`)).toHaveLength(1);
    expect(fetchMock.mock.calls.filter(([path]) => path === PATH)).toHaveLength(3);
    expect(target.textContent).toContain('해결됨');
    expect(target.textContent).toContain('상담 상태나 담당자가 바뀌었습니다.');
    expect(button('상담 종료')).toBeUndefined();
  });

  it('해결 확인의 초기 초점과 Escape 복귀를 지원하고 확인할 때만 해결로 마친다', async () => {
    let patchCount = 0;
    fetchMock.mockImplementation(async (input, init) => {
      if (input === PATH) return ok(patchCount ? resolved() : detail(OPERATOR));
      if (input === `${PATH}/status` && init?.method === 'PATCH') {
        patchCount += 1;
        return ok(resolved());
      }
      return page([], 0);
    });
    await render();
    expect(button('해결 처리')).toBeDefined();
    expect(button('상담 종료')).toBeDefined();

    await act(async () => button('해결 처리')?.click());
    expect(target.textContent).toContain(
      '이 상담을 해결로 마치시겠습니까? 해결한 상담에는 새 답장을 보낼 수 없습니다.',
    );
    expect(document.activeElement).toBe(button('취소'));
    await act(async () => {
      button('취소')?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    });
    expect(document.activeElement).toBe(button('해결 처리'));
    expect(button('해결 확인')).toBeUndefined();

    await act(async () => button('해결 처리')?.click());
    await act(async () => button('취소')?.click());
    expect(document.activeElement).toBe(button('해결 처리'));
    expect(button('해결 확인')).toBeUndefined();
    expect(patchCount).toBe(0);

    await act(async () => button('해결 처리')?.click());
    const confirm = button('해결 확인')!;
    await act(async () => {
      confirm.click();
      confirm.click();
    });
    const patches = writes('PATCH', `${PATH}/status`);
    expect(patches).toHaveLength(1);
    expect(patches[0]?.[1]?.body).toBe(JSON.stringify({ status: 'RESOLVED' }));
    expect(new Headers(patches[0]?.[1]?.headers).get(CONVERSATION_OPERATOR_HEADER)).toBe(OPERATOR);
    expect(fetchMock.mock.calls.filter(([path]) => path === PATH)).toHaveLength(3);
    expect(target.querySelector(OVERVIEW)?.textContent).toContain('해결됨');
    expect(target.textContent).toContain('상담 해결 처리');
    expect(target.textContent).toContain('상담을 해결로 마쳤습니다.');
    expect(document.activeElement?.textContent).toBe('상담을 해결로 마쳤습니다.');
    expect(target.textContent).not.toContain('RESOLVED');
    expect(button('해결 처리')).toBeUndefined();
    expect(button('상담 종료')).toBeUndefined();
    expect(button('답장 보내기')).toBeUndefined();
    expect(target.querySelector('textarea')).toBeNull();
  });

  it.each([
    { change: 'resolved', notice: '상담을 해결로 마쳤습니다.', status: '해결됨' },
    { change: 'closed', notice: '상담 상태나 담당자가 바뀌었습니다.', status: '종료됨' },
    { change: 'changed', notice: '담당자가 바뀌었습니다.', status: '상담원 응대 중' },
  ])('해결 확인 중 최신 상세가 바뀌었으면 해결 요청을 생략한다 ($change)', async (scenario) => {
    let detailReads = 0;
    fetchMock.mockImplementation(async (input) => {
      if (input !== PATH) return page([], 0);
      detailReads += 1;
      if (detailReads === 1) return ok(detail(OPERATOR));
      if (scenario.change === 'resolved') return ok(resolved());
      return ok(scenario.change === 'closed' ? closed() : detail('200'));
    });
    await render();
    await act(async () => button('해결 처리')?.click());
    await act(async () => button('해결 확인')?.click());

    expect(writes('PATCH', `${PATH}/status`)).toHaveLength(0);
    expect(target.textContent).toContain(scenario.notice);
    expect(target.querySelector(OVERVIEW)?.textContent).toContain(scenario.status);
    expect(button('해결 처리')).toBeUndefined();
    expect(button('상담 종료')).toBeUndefined();
    expect(button('답장 보내기')).toBeUndefined();
  });

  it('종료 확인 중 이미 해결되었으면 종료 요청을 생략하고 해결 상태를 유지한다', async () => {
    let detailReads = 0;
    fetchMock.mockImplementation(async (input) => {
      if (input !== PATH) return page([], 0);
      detailReads += 1;
      if (detailReads === 1) return ok(detail(OPERATOR));
      return detailReads === 2 ? ok(resolved()) : apiFailure(503, 'TEMPORARY');
    });
    await render();
    await act(async () => button('상담 종료')?.click());
    await act(async () => button('종료 확인')?.click());

    expect(writes('PATCH', `${PATH}/status`)).toHaveLength(0);
    expect(target.textContent).toContain('상담 상태나 담당자가 바뀌었습니다.');
    expect(target.textContent).not.toContain('상담을 종료했습니다.');
    expect(target.querySelector(OVERVIEW)?.textContent).toContain('해결됨');
    expect(button('해결 처리')).toBeUndefined();
    expect(button('상담 종료')).toBeUndefined();
  });

  it('해결 요청이 409로 거절되면 최신 상태를 읽고 해결을 자동으로 반복하지 않는다', async () => {
    let patchSent = false;
    fetchMock.mockImplementation(async (input, init) => {
      if (input === PATH) return ok(patchSent ? closed() : detail(OPERATOR));
      if (input === `${PATH}/status` && init?.method === 'PATCH') {
        patchSent = true;
        return apiFailure(409, 'SUPPORT_020');
      }
      return page([], 0);
    });
    await render();
    await act(async () => button('해결 처리')?.click());
    await act(async () => button('해결 확인')?.click());

    expect(writes('PATCH', `${PATH}/status`)).toHaveLength(1);
    expect(fetchMock.mock.calls.filter(([path]) => path === PATH)).toHaveLength(3);
    expect(target.querySelector(OVERVIEW)?.textContent).toContain('종료됨');
    expect(target.textContent).toContain('상담 상태나 담당자가 바뀌었습니다.');
    expect(target.textContent).not.toContain('상담을 해결로 마쳤습니다.');
    expect(target.textContent).not.toContain('SUPPORT_020');
    expect(button('해결 처리')).toBeUndefined();
    expect(button('상담 종료')).toBeUndefined();
  });

  it('해결 요청 429의 Retry-After 동안 해결·종료 버튼을 막고 자동으로 다시 보내지 않는다', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      if (input === PATH) return ok(detail(OPERATOR));
      if (input === `${PATH}/status` && init?.method === 'PATCH') {
        const response = apiFailure(429, 'GATEWAY_006');
        response.headers.set('Retry-After', '2');
        return response;
      }
      return page([], 0);
    });
    await render();
    vi.useFakeTimers();
    try {
      await act(async () => button('해결 처리')?.click());
      await act(async () => button('해결 확인')?.click());
      expect(target.textContent).toContain('요청이 많습니다.');
      expect(button('해결 처리')?.disabled).toBe(true);
      expect(button('상담 종료')?.disabled).toBe(true);
      await act(async () => vi.advanceTimersByTimeAsync(1999));
      expect(button('해결 처리')?.disabled).toBe(true);
      await act(async () => vi.advanceTimersByTimeAsync(1));
      expect(button('해결 처리')?.disabled).toBe(false);
      expect(button('상담 종료')?.disabled).toBe(false);
      expect(writes('PATCH', `${PATH}/status`)).toHaveLength(1);
    } finally {
      vi.useRealTimers();
    }
  });

  it.each([
    { confirmed: true, notice: '상담을 해결로 마쳤습니다.' },
    { confirmed: false, notice: '해결 결과를 확인하지 못했습니다.' },
  ])(
    '해결 결과 불명 뒤 PATCH를 자동으로 반복하지 않는다 (상세가 해결을 확인함: $confirmed)',
    async ({ confirmed, notice }) => {
      let patchSent = false;
      fetchMock.mockImplementation(async (input, init) => {
        if (input === PATH) return ok(patchSent && confirmed ? resolved() : detail(OPERATOR));
        if (input === `${PATH}/status` && init?.method === 'PATCH') {
          patchSent = true;
          throw new TypeError('network');
        }
        return page([], 0);
      });
      await render();
      await act(async () => button('해결 처리')?.click());
      await act(async () => button('해결 확인')?.click());

      expect(writes('PATCH', `${PATH}/status`)).toHaveLength(1);
      expect(fetchMock.mock.calls.filter(([path]) => path === PATH)).toHaveLength(3);
      expect(target.textContent).toContain(notice);
      expect(!!button('해결 처리')).toBe(!confirmed);
    },
  );

  it('해결 응답이 다른 상태를 반환하면 해결 완료로 표시하지 않는다', async () => {
    let patchSent = false;
    fetchMock.mockImplementation(async (input, init) => {
      if (input === PATH) return ok(patchSent ? closed() : detail(OPERATOR));
      if (input === `${PATH}/status` && init?.method === 'PATCH') {
        patchSent = true;
        return ok(closed());
      }
      return page([], 0);
    });
    await render();
    await act(async () => button('해결 처리')?.click());
    await act(async () => button('해결 확인')?.click());

    expect(writes('PATCH', `${PATH}/status`)).toHaveLength(1);
    expect(target.textContent).toContain('해결 결과를 확인하지 못했습니다.');
    expect(target.textContent).not.toContain('상담을 해결로 마쳤습니다.');
    expect(target.querySelector(OVERVIEW)?.textContent).toContain('종료됨');
  });

  it('해결 전 최신 상세를 확인하지 못하면 해결 요청을 보내지 않는다', async () => {
    let detailReads = 0;
    fetchMock.mockImplementation(async (input) => {
      if (input !== PATH) return page([], 0);
      detailReads += 1;
      return detailReads === 2 ? apiFailure(503, 'TEMPORARY') : ok(detail(OPERATOR));
    });
    await render();
    await act(async () => button('해결 처리')?.click());
    await act(async () => button('해결 확인')?.click());

    expect(writes('PATCH', `${PATH}/status`)).toHaveLength(0);
    expect(target.textContent).toContain(
      '최신 상담 상태를 확인하지 못해 해결 요청을 보내지 않았습니다.',
    );
    expect(button('해결 처리')).toBeDefined();
  });

  it('해결 요청이 403이면 권한 안내를 표시하고 해결·종료·답장을 숨긴다', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      if (input === PATH) return ok(detail(OPERATOR));
      if (input === `${PATH}/status` && init?.method === 'PATCH') {
        return apiFailure(403, 'SECURITY_005');
      }
      return page([], 0);
    });
    await render();
    await act(async () => button('해결 처리')?.click());
    await act(async () => button('해결 확인')?.click());

    expect(writes('PATCH', `${PATH}/status`)).toHaveLength(1);
    expect(target.textContent).toContain('권한이 없어');
    expect(button('해결 처리')).toBeUndefined();
    expect(button('상담 종료')).toBeUndefined();
    expect(button('답장 보내기')).toBeUndefined();
    expect(target.querySelector('textarea')).toBeNull();
  });

  it.each([401, 403])(
    '첫 메시지 조회가 %s이면 상세와 쓰기 버튼을 숨기고 초안을 유지한다',
    async (status) => {
      let denyMessages!: (response: Response) => void;
      const pendingRead = new Promise<Response>((resolve) => {
        denyMessages = resolve;
      });
      const active = detail(OPERATOR);
      active.events = [guestHandoff];
      fetchMock.mockImplementation(async (input) => (input === PATH ? ok(active) : pendingRead));
      await render();
      expect(target.querySelector(OVERVIEW)?.textContent).toContain('이관 요청 주체비회원 고객');
      await enterReply('권한 확인 전에 쓴 초안');
      await act(async () =>
        denyMessages(apiFailure(status, status === 401 ? 'SECURITY_001' : 'SECURITY_005')),
      );

      expect(target.querySelector(OVERVIEW)).toBeNull();
      expect(target.textContent).not.toContain('고객 요청');
      expect(button('답장 보내기')).toBeUndefined();
      expect(button('상담 종료')).toBeUndefined();
      expect(textarea().value).toBe('권한 확인 전에 쓴 초안');
      expect(textarea().readOnly).toBe(true);
    },
  );

  it('답장 뒤 메시지 조회가 401이면 기록을 숨기고 로그인 뒤에도 키와 본문을 보존한다', async () => {
    let sent = false;
    let reauthenticated = false;
    fetchMock.mockImplementation(async (input, init) => {
      if (input === PATH) return ok(detail(OPERATOR));
      if (input === `${PATH}/messages` && init?.method === 'POST') {
        if (sent) return ok(message(2, '저장된 답장'));
        sent = true;
        return apiFailure(503, 'BFF_002');
      }
      if (sent && !reauthenticated) return apiFailure(401, 'SECURITY_001');
      return page([message(1, '기존 고객 대화')], 1);
    });
    await render();
    await enterReply('수정하지 않은 답장');
    await act(async () => button('답장 보내기')?.click());

    expect(target.textContent).toContain('로그인이 만료되어');
    expect(target.textContent).not.toContain('기존 고객 대화');
    expect(textarea().value).toBe('수정하지 않은 답장');
    expect(button('같은 답장 다시 보내기')?.disabled).toBe(true);

    reauthenticated = true;
    await act(async () => button('다시 불러오기')?.click());
    await act(async () => button('같은 답장 다시 보내기')?.click());

    const sends = writes('POST', `${PATH}/messages`);
    expect(sends).toHaveLength(2);
    expect(sends[0]?.[1]?.body).toBe(sends[1]?.[1]?.body);
    expect(new Headers(sends[0]?.[1]?.headers).get('Idempotency-Key')).toBe(
      new Headers(sends[1]?.[1]?.headers).get('Idempotency-Key'),
    );
  });

  it.each([false, true])(
    '종료 권한 확인 중 401(종료를 전송한 경우 %s)이면 서버 데이터를 숨긴다',
    async (submitted) => {
      let reads = 0;
      fetchMock.mockImplementation(async (input, init) => {
        if (input === PATH) {
          reads++;
          return reads >= (submitted ? 3 : 2)
            ? apiFailure(401, 'SECURITY_001')
            : ok(detail(OPERATOR));
        }
        if (input === `${PATH}/status` && init?.method === 'PATCH') return ok(closed());
        return page([message(1, '기존 고객 대화')], 1);
      });
      await render();
      await enterReply('보존할 초안');
      await act(async () => button('상담 종료')?.click());
      await act(async () => button('종료 확인')?.click());

      expect(writes('PATCH', `${PATH}/status`)).toHaveLength(submitted ? 1 : 0);
      expect(target.textContent).not.toContain('기존 고객 대화');
      expect(target.textContent).not.toContain('상담 종료 처리');
      expect(target.textContent).toContain('로그인이 만료되어');
      expect(textarea().value).toBe('보존할 초안');
    },
  );

  it('답장 429의 Retry-After 동안 같은 키의 수동 재시도 버튼을 막는다', async () => {
    let limited = false;
    fetchMock.mockImplementation(async (input, init) => {
      if (input === PATH) return ok(detail(OPERATOR));
      if (input === `${PATH}/messages` && init?.method === 'POST') {
        if (limited) return ok(message(2, '저장된 답장'));
        limited = true;
        const response = apiFailure(429, 'GATEWAY_006');
        response.headers.set('Retry-After', '2');
        return response;
      }
      return page([], 0);
    });
    await render();
    await enterReply('요청 제한 답장');
    vi.useFakeTimers();
    try {
      await act(async () => button('답장 보내기')?.click());
      expect(target.textContent).toContain('요청이 많습니다.');
      expect(button('같은 답장 다시 보내기')?.disabled).toBe(true);
      await act(async () => vi.advanceTimersByTimeAsync(1999));
      expect(button('같은 답장 다시 보내기')?.disabled).toBe(true);
      await act(async () => vi.advanceTimersByTimeAsync(1));
      expect(button('같은 답장 다시 보내기')?.disabled).toBe(false);

      expect(writes('POST', `${PATH}/messages`)).toHaveLength(1);
      await act(async () => button('같은 답장 다시 보내기')?.click());
      const sends = writes('POST', `${PATH}/messages`);
      expect(sends).toHaveLength(2);
      expect(sends[0]?.[1]?.body).toBe(sends[1]?.[1]?.body);
      expect(new Headers(sends[0]?.[1]?.headers).get('Idempotency-Key')).toBe(
        new Headers(sends[1]?.[1]?.headers).get('Idempotency-Key'),
      );
    } finally {
      vi.useRealTimers();
    }
  });

  describe('본문 삭제 보류 연결', () => {
    const HOLDS = `${PATH}/retention-holds`;
    const HOLD = '[aria-labelledby="conversation-retention-hold"]';
    const none = { conversationId: ID, contentErased: false, activeHold: null, holds: [] };
    const holdReads = () => fetchMock.mock.calls.filter(([input]) => input === HOLDS).length;
    let readHolds: () => Response;
    let placeHold: () => Response;

    beforeEach(() => {
      readHolds = () => ok(none);
      placeHold = () => apiFailure(500, 'COMMON_000');
      let status = detail(OPERATOR);
      fetchMock.mockImplementation(async (input, init) => {
        if (input === HOLDS) return init?.method === 'POST' ? placeHold() : readHolds();
        if (input === PATH) return ok(status);
        if (input === `${PATH}/status` && init?.method === 'PATCH') {
          status = resolved();
          return ok(status);
        }
        if (init?.method === 'POST') return ok(message(2, '보낸 답장'));
        return page([message(1, '기존 고객 대화')], 1);
      });
    });

    async function placeAfterDraft(draft: string) {
      await render(true, true, OPERATOR, true);
      await enterReply(draft);
      await act(async () => button('보류 걸기')?.click());
      await act(async () =>
        target.querySelector<HTMLInputElement>('input[value="CUSTOMER_DISPUTE"]')?.click(),
      );
      await act(async () =>
        target.querySelector<HTMLButtonElement>(`${HOLD} button[type="submit"]`)?.click(),
      );
      expect(writes('POST', HOLDS)).toHaveLength(1);
    }

    it('켜지 않으면 보류를 읽지도 보이지도 않는다', async () => {
      await render();
      expect(target.querySelector(HOLD)).toBeNull();
      expect(holdReads()).toBe(0);
    });

    it('상담 정보와 대화 이력 사이에 둔다', async () => {
      await render(true, true, OPERATOR, true);
      const order = [...target.querySelectorAll('section > h2')].map((node) => node.textContent);
      expect(order).toEqual(['상담 정보', '처리 이력', '본문 삭제 보류', '대화 이력', '상담 처리']);
      expect(target.querySelector(HOLD)?.textContent).toContain('보류 없음');
    });

    it('조회 권한만 있으면 상태만 보이고 버튼을 두지 않는다', async () => {
      await render(false, false, OPERATOR, true);
      expect(target.querySelector(HOLD)?.textContent).toContain('보류 없음');
      expect(target.querySelector(HOLD)?.textContent).toContain(
        '보류를 걸거나 풀 권한이 없습니다.',
      );
      expect(button('보류 걸기')).toBeUndefined();
    });

    it('종료된 상담에도 보류를 걸 수 있다', async () => {
      const current = fetchMock.getMockImplementation()!;
      fetchMock.mockImplementation(async (input, init) =>
        input === PATH ? ok(closed()) : current(input, init),
      );
      await render(true, true, OPERATOR, true);
      expect(button('답장 보내기')).toBeUndefined();
      expect(button('보류 걸기')).toBeDefined();
    });

    it('보류 조회가 500 이어도 상담 정보 · 이력 · 답장 · 해결이 그대로 동작한다', async () => {
      readHolds = () => apiFailure(500, 'COMMON_000');
      await render(true, true, OPERATOR, true);
      expect(target.querySelector(`${HOLD} [role="alert"]`)?.textContent).toContain(
        '보류 상태를 불러오지 못했습니다.',
      );
      expect(target.querySelector(OVERVIEW)?.textContent).toContain('내 담당');
      expect(target.querySelector(MESSAGES)?.textContent).toContain('기존 고객 대화');

      await enterReply('보류와 관계없는 답장');
      await act(async () => button('다시 불러오기')?.click());
      expect(holdReads()).toBe(2);
      expect(textarea().value).toBe('보류와 관계없는 답장');
      await act(async () => button('답장 보내기')?.click());
      expect(target.querySelector(MESSAGES)?.textContent).toContain('보낸 답장');
      await act(async () => button('해결 처리')?.click());
      await act(async () => button('해결 확인')?.click());
      expect(target.querySelector(OVERVIEW)?.textContent).toContain('해결됨');
    });

    it('보류 쓰기가 실패해도 초안 · 상담 상태를 두고 상세 · 메시지를 다시 읽지 않는다', async () => {
      await placeAfterDraft('남겨 둘 초안');
      expect(target.querySelector(HOLD)?.textContent).toContain('결과를 확인하지 못했습니다');
      expect(textarea().value).toBe('남겨 둘 초안');
      expect(textarea().readOnly).toBe(false);
      expect(button('답장 보내기')?.disabled).toBe(false);
      expect(target.querySelector(OVERVIEW)?.textContent).toContain('내 담당');
      expect(fetchMock.mock.calls.filter(([input]) => input === PATH)).toHaveLength(1);
      expect(
        fetchMock.mock.calls.filter(([input]) => String(input).startsWith(`${PATH}/messages`)),
      ).toHaveLength(1);
    });

    it('보류 쓰기 403 이면 보류 버튼과 답장을 함께 막고 초안은 남긴다', async () => {
      placeHold = () => apiFailure(403, 'SECURITY_005');
      await placeAfterDraft('권한 확인 전 초안');
      expect(target.querySelector(`${HOLD} [role="alert"]`)?.textContent).toContain('권한이 없어');
      expect(button('보류 걸기')).toBeUndefined();
      expect(button('답장 보내기')).toBeUndefined();
      expect(textarea().value).toBe('권한 확인 전 초안');
      expect(textarea().readOnly).toBe(true);
    });

    it.each([
      ['계정 전환', 401, CONVERSATION_SESSION_CHANGED, '이 상담을 열었던 계정으로 다시 로그인'],
      ['상담 없음', 404, 'SUPPORT_010', '상담을 찾을 수 없습니다.'],
    ])(
      '보류 새로고침에서 %s 이 확인되면 상세 · 이력과 함께 지우고 초점을 제목으로 옮긴다',
      async (_, status, code, text) => {
        await render(true, true, OPERATOR, true);
        readHolds = () => apiFailure(status, code);
        button('보류 상태 새로고침')?.focus();
        await act(async () => button('보류 상태 새로고침')?.click());
        expect(target.textContent).toContain(text);
        expect(target.querySelector(HOLD)).toBeNull();
        expect(target.querySelector(OVERVIEW)).toBeNull();
        expect(target.querySelector(MESSAGES)).toBeNull();
        expect(document.activeElement).toBe(target.querySelector('h1'));
      },
    );

    it.each([
      ['계정 전환', 401, CONVERSATION_SESSION_CHANGED],
      ['상담 없음', 404, 'SUPPORT_010'],
    ])('보류 쓰기에서 %s 이 확인돼도 초점을 제목으로 옮긴다', async (_, status, code) => {
      let finish!: (response: Response) => void;
      const response = new Promise<Response>((done) => (finish = done));
      const answer = fetchMock.getMockImplementation()!;
      fetchMock.mockImplementation((input, init) =>
        input === HOLDS && init?.method === 'POST' ? response : answer(input, init),
      );
      await render(true, true, OPERATOR, true);
      await act(async () => button('보류 걸기')?.click());
      await act(async () =>
        target.querySelector<HTMLInputElement>('input[value="CUSTOMER_DISPUTE"]')?.click(),
      );
      const submit = target.querySelector<HTMLButtonElement>(`${HOLD} button[type="submit"]`)!;
      submit.focus();
      await act(async () => submit.click());
      // disabled 면 브라우저가 초점을 뺀다
      expect(submit.disabled).toBe(false);
      expect(submit.closest('fieldset, form')?.querySelector('fieldset')?.disabled).toBe(false);
      await act(async () => finish(apiFailure(status, code)));
      expect(target.querySelector(HOLD)).toBeNull();
      expect(document.activeElement).toBe(target.querySelector('h1'));
    });
  });
});
