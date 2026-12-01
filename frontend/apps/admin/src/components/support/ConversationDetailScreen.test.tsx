// @vitest-environment jsdom

import { act, type ComponentProps } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ConversationDetail, ConversationMessage } from '@/lib/support/conversations';
import { ConversationDetailScreen } from './ConversationDetailScreen';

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
    vi.unstubAllGlobals();
  });

  async function render(canAssign = true) {
    await act(async () => {
      root.render(
        <ConversationDetailScreen
          conversationId={ID}
          operatorId={OPERATOR}
          canAssign={canAssign}
        />,
      );
    });
  }

  function button(label: string) {
    return [...target.querySelectorAll('button')].find((node) => node.textContent === label);
  }

  it('내 계정으로 본문 없이 한 번만 수락하고 서버가 반환한 상담 정보를 보여준다', async () => {
    fetchMock.mockImplementation(async (input) => {
      if (input === `${PATH}/assign`) return ok(detail(OPERATOR));
      return input === PATH ? ok(detail()) : page([], 0);
    });

    await render();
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
    expect(target.textContent).toContain('상담을 수락했습니다.');
    expect(target.textContent).toContain('내 담당');
    expect(target.textContent).toContain('AI 자동 답변은 중지되었습니다.');
    expect(button('내가 수락하기')).toBeUndefined();
  });

  it('동시 수락 409 뒤 상세를 다시 읽고 다른 운영자의 수락을 안내한다', async () => {
    let assignedElsewhere = false;
    fetchMock.mockImplementation(async (input) => {
      if (input === `${PATH}/assign`) {
        assignedElsewhere = true;
        return Response.json(
          { dataHeader: { success: false, resultCode: 'SUPPORT_021' }, dataBody: null },
          { status: 409 },
        );
      }
      return input === PATH ? ok(detail(assignedElsewhere ? '200' : null)) : page([], 0);
    });

    await render();
    expect(button('내가 수락하기')).toBeDefined();
    await act(async () => button('내가 수락하기')?.click());

    expect(fetchMock.mock.calls.filter(([path]) => path === PATH)).toHaveLength(2);
    expect(fetchMock.mock.calls.filter(([path]) => path === `${PATH}/assign`)).toHaveLength(1);
    expect(target.querySelector('[role="alert"]')?.textContent).toBe(
      '다른 운영자가 먼저 수락했습니다.',
    );
    expect(target.textContent).toContain('200');
    expect(button('내가 수락하기')).toBeUndefined();
  });

  it('조회 권한만 있는 운영자는 이관 사유와 메시지를 읽고 수락 버튼은 보지 않는다', async () => {
    fetchMock.mockImplementation(async (input) =>
      input === PATH ? ok(detail()) : page([message(1, '문의 내용')], 1),
    );

    await render(false);
    expect(target.textContent).toContain('고객 요청');
    expect(target.textContent).toContain('문의 내용');
    expect(button('내가 수락하기')).toBeUndefined();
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
});
