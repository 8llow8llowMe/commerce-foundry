// @vitest-environment jsdom
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { SessionProvider } from '@/components/auth/SessionProvider';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { getDictionary } from '@/lib/i18n/dictionaries';
import { SupportWidget } from './SupportWidget';

vi.mock('@/components/i18n/Link', () => ({
  Link: ({ href, children }: { href: string; children: ReactNode }) => (
    <a href={href}>{children}</a>
  ),
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const path = '/api/v1/support/conversations';
const conversation = (status: string) => ({ id: '123', status });
const message = (seq: number, authorType: string, content: string) => ({
  seq,
  authorType,
  content,
});
const labels = getDictionary('en').support;
const request = vi.fn<typeof fetch>();
let container: HTMLDivElement;
let root: Root;

function envelope(body: unknown, status = 200, code: string | null = null) {
  return new Response(
    JSON.stringify({
      dataHeader: {
        success: status === 200,
        resultCode: code,
        resultMessage: null,
        fieldErrors: null,
      },
      dataBody: body,
    }),
    { status, headers: { 'content-type': 'application/json' } },
  );
}

function render(signedIn = true, locale: 'ko' | 'en' = 'en') {
  act(() =>
    root.render(
      <LocaleProvider
        locale={locale}
        prefix={locale === 'en' ? '/en' : ''}
        dict={getDictionary(locale)}
      >
        <SessionProvider signedIn={signedIn}>
          <SupportWidget />
        </SessionProvider>
      </LocaleProvider>,
    ),
  );
  const dialog = container.querySelector('dialog');
  if (dialog) {
    // 렌더와 비동기 상태는 실제로 실행하며, jsdom 의 네이티브 창 열기만 대체한다.
    dialog.showModal = () => {
      dialog.open = true;
    };
    dialog.close = () => {
      dialog.open = false;
      dialog.dispatchEvent(new Event('close'));
    };
  }
}

function button(label: string) {
  const match = [...container.querySelectorAll('button')].find(
    (node) => node.textContent === label,
  );
  if (!match) throw new Error(`Missing button: ${label}`);
  return match;
}

async function click(label: string) {
  await act(async () => button(label).click());
}

function textInOrder() {
  return [...container.querySelectorAll('li')].map((node) => node.textContent);
}

beforeEach(() => {
  request.mockReset();
  vi.stubGlobal('fetch', request);
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.unstubAllGlobals();
});

describe('SupportWidget', () => {
  it('회원이 열면 커서 이력을 읽어 상담원 상태와 세 작성자 말풍선을 순서대로 그린다', async () => {
    request
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(
        envelope({
          messages: [message(1, 'CUSTOMER', 'Question'), message(2, 'AGENT', '<b>Reply</b>')],
          hasNext: true,
          nextCursor: 2,
          lastSeq: 3,
        }),
      )
      .mockResolvedValueOnce(
        envelope({
          messages: [message(3, 'FUTURE_AUTHOR', 'Follow-up')],
          hasNext: false,
          nextCursor: 3,
          lastSeq: 3,
        }),
      );

    render();
    expect(request).not.toHaveBeenCalled();
    await click(labels.title);

    expect(request.mock.calls.map(([url]) => url)).toEqual([
      path,
      `${path}/123/messages?cursor=0`,
      `${path}/123/messages?cursor=2`,
    ]);
    expect(request.mock.calls[0]?.[1]).toMatchObject({
      method: 'POST',
      body: '{"locale":"EN"}',
      credentials: 'same-origin',
    });
    expect(container.textContent).toContain(labels.waiting);
    const rows = [...container.querySelectorAll('li')];
    expect(textInOrder()).toEqual([
      'YouQuestion',
      'Support agent<b>Reply</b>',
      'Other participantFollow-up',
    ]);
    expect(rows.map((row) => row.className)).toEqual([
      expect.stringContaining('self-end'),
      expect.stringContaining('self-start'),
      expect.stringContaining('self-start'),
    ]);
    expect(container.querySelector('li b')).toBeNull();
    expect(container.textContent).not.toContain('FUTURE_AUTHOR');
  });

  it('국문 새 대화에서 이관 요청과 취소를 보내고 새로고침하면 수락 상태를 보여 준다', async () => {
    const ko = getDictionary('ko').support;
    const emptyPage = { messages: [], hasNext: false, nextCursor: 0, lastSeq: 0 };
    request
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(envelope(emptyPage))
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockResolvedValueOnce(envelope(emptyPage));

    render(true, 'ko');
    await click(ko.title);
    expect(request.mock.calls[0]?.[1]?.body).toBe('{"locale":"KO"}');
    await click(ko.requestAgent);
    expect(request.mock.calls[2]).toEqual([
      `${path}/123/handoff`,
      expect.objectContaining({ method: 'POST', body: undefined }),
    ]);
    expect(container.textContent).toContain(ko.waiting);
    await click(ko.cancelRequest);
    expect(request.mock.calls[3]?.[0]).toBe(`${path}/123/handoff/cancel`);
    await click(ko.refresh);
    expect(container.textContent).toContain(ko.connected);
    expect(container.textContent).not.toContain(ko.cancelRequest);
  });

  it('중복 송신을 막고 같은 본문의 재시도 키를 유지하며 다음 조회에서 빠진 답장을 채운다', async () => {
    const first = message(1, 'CUSTOMER', 'First');
    const sent = message(3, 'CUSTOMER', 'Next');
    request
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockResolvedValueOnce(
        envelope({ messages: [first], hasNext: false, nextCursor: 1, lastSeq: 1 }),
      )
      .mockRejectedValueOnce(new TypeError('network'))
      .mockResolvedValueOnce(envelope(sent))
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockResolvedValueOnce(
        envelope({
          messages: [message(2, 'AGENT', 'Reply'), sent],
          hasNext: false,
          nextCursor: 3,
          lastSeq: 3,
        }),
      );

    render();
    await click(labels.title);
    const input = container.querySelector('textarea')!;
    act(() => {
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')?.set?.call(
        input,
        'Next',
      );
      input.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await act(async () => {
      button(labels.send).click();
      button(labels.send).click();
    });
    expect(request).toHaveBeenCalledTimes(3);
    expect(container.textContent).toContain(labels.tryAgain);
    await click(labels.send);

    const firstSend = request.mock.calls[2]?.[1];
    const retry = request.mock.calls[3]?.[1];
    const key = new Headers(firstSend?.headers).get('idempotency-key');
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(new Headers(retry?.headers).get('idempotency-key')).toBe(key);
    expect(firstSend?.body).toBe('{"content":"Next"}');
    expect(retry?.body).toBe(firstSend?.body);
    await click(labels.refresh);
    expect(request.mock.calls[5]?.[0]).toBe(`${path}/123/messages?cursor=1`);
    expect(textInOrder()).toEqual(['YouFirst', 'Support agentReply', 'YouNext']);
  });

  it('이력을 열거나 새 메시지가 추가될 때만 맨 아래로 이동한다', async () => {
    const initial = message(1, 'CUSTOMER', 'Question');
    request
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(
        envelope({ messages: [initial], hasNext: false, nextCursor: 1, lastSeq: 1 }),
      )
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(envelope({ messages: [], hasNext: false, nextCursor: 1, lastSeq: 1 }))
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockResolvedValueOnce(
        envelope({
          messages: [message(2, 'AGENT', 'Reply')],
          hasNext: false,
          nextCursor: 2,
          lastSeq: 2,
        }),
      );

    render();
    const scroll = container.querySelector<HTMLDivElement>('dialog .overflow-y-auto')!;
    Object.defineProperty(scroll, 'scrollHeight', { value: 900, configurable: true });
    await click(labels.title);
    expect(scroll.scrollTop).toBe(900);

    scroll.scrollTop = 110;
    await click(labels.refresh);
    expect(scroll.scrollTop).toBe(110);

    Object.defineProperty(scroll, 'scrollHeight', { value: 1200 });
    await click(labels.refresh);
    expect(textInOrder()).toEqual(['YouQuestion', 'Support agentReply']);
    expect(scroll.scrollTop).toBe(1200);
    const status = container.querySelector('[role=status]');
    expect(status?.textContent).toBe(labels.connected);
    expect(scroll.contains(status)).toBe(false);
  });

  it('다시 열 때 이력을 복원하고 401 뒤에는 대화 내용을 지운다', async () => {
    request
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockResolvedValueOnce(
        envelope({
          messages: [message(1, 'AGENT', 'First')],
          hasNext: false,
          nextCursor: 1,
          lastSeq: 1,
        }),
      )
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockResolvedValueOnce(
        envelope({
          messages: [message(1, 'AGENT', 'First'), message(2, 'AGENT', 'Later')],
          hasNext: false,
          nextCursor: 2,
          lastSeq: 2,
        }),
      )
      .mockResolvedValueOnce(envelope(null, 401, 'AUTH_001'))
      .mockResolvedValueOnce(envelope({ messages: [], hasNext: false, nextCursor: 2, lastSeq: 2 }));

    render(false);
    expect(container.innerHTML).toBe('');
    render(true);
    await click(labels.title);
    expect(textInOrder()).toEqual(['Support agentFirst']);
    await click(labels.close);
    expect(textInOrder()).toEqual([]);
    await click(labels.title);
    expect(textInOrder()).toEqual(['Support agentFirst', 'Support agentLater']);
    await click(labels.refresh);
    expect(textInOrder()).toEqual([]);
    expect(container.querySelector('[role=alert]')?.textContent).toBe(labels.signInAgain);
    expect(container.querySelector('a')?.getAttribute('href')).toBe('/login');
  });
});
