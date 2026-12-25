// @vitest-environment jsdom
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { SessionProvider } from '@/components/auth/SessionProvider';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { announceSessionChange } from '@/lib/auth/session-change';
import { supportHoursNotice } from '@/lib/support';
import { supportStreamUrl } from '@/lib/support-realtime';
import { getDictionary } from '@/lib/i18n/dictionaries';
import { SupportEntry } from './SupportEntry';
import { SupportWidget } from './SupportWidget';

const router = vi.hoisted(() => ({ refresh: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => router }));

vi.mock('next/link', () => ({
  default: ({
    href,
    children,
    prefetch,
    target,
    rel,
    onNavigate,
  }: {
    href: string;
    children: ReactNode;
    prefetch?: boolean;
    target?: string;
    rel?: string;
    onNavigate?: () => void;
  }) => (
    <a
      href={href}
      data-prefetch={prefetch}
      target={target}
      rel={rel}
      onClick={(event) => {
        event.preventDefault();
        onNavigate?.();
      }}
    >
      {children}
    </a>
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

function render(
  signedIn = true,
  locale: 'ko' | 'en' = 'en',
  realtime = false,
  entry = false,
  customerCareHref?: string,
) {
  act(() =>
    root.render(
      <LocaleProvider
        locale={locale}
        prefix={locale === 'en' ? '/en' : ''}
        dict={getDictionary(locale)}
      >
        <SessionProvider signedIn={signedIn}>
          <SupportWidget realtime={realtime} customerCareHref={customerCareHref} />
          {entry && (
            <>
              <SupportEntry returnPath="/customer-care" contactId="contact" />
              <dl id="contact" tabIndex={-1}>
                <dt>Contact</dt>
                <dd>Example</dd>
              </dl>
            </>
          )}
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
  router.refresh.mockReset();
  request.mockReset();
  vi.stubGlobal('fetch', request);
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe('고객 안내에서 상담 이어가기', () => {
  it.each(['ko', 'en'] as const)(
    '%s 회원은 단일 기존 위젯을 열고 명시적으로 이관할 수 있다',
    async (locale) => {
      const copy = getDictionary(locale);
      request
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(1, [message(1, 'CUSTOMER', 'Existing conversation')]))
        .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')));
      render(true, locale, false, true);
      expect(request).not.toHaveBeenCalled();

      await click(copy.customerCare.openSupport);
      expect(container.querySelectorAll('dialog')).toHaveLength(1);
      expect(container.querySelector('dialog')?.open).toBe(true);
      expect(textInOrder()).toEqual([`${copy.support.customer}Existing conversation`]);
      expect(request.mock.calls[0]?.[1]?.body).toBe(
        JSON.stringify({ locale: locale.toUpperCase() }),
      );
      await click(copy.customerCare.openSupport);
      expect(request).toHaveBeenCalledTimes(2);

      await click(copy.support.requestAgent);
      expect(request.mock.calls[2]?.[0]).toBe(`${path}/123/handoff`);
      expect(container.textContent).toContain(copy.support.waiting);
    },
  );

  it.each(['ko', 'en'] as const)(
    '%s 비회원은 검색어 없이 고객센터로 돌아오는 로그인 링크를 받는다',
    (locale) => {
      const copy = getDictionary(locale).customerCare;
      render(false, locale, false, true);
      const link = container.querySelector('a');
      expect(link?.textContent).toBe(copy.signInForSupport);
      expect(link?.getAttribute('href')).toBe(
        `${locale === 'en' ? '/en' : ''}/login?next=%2Fcustomer-care`,
      );
      expect(container.querySelector('dialog')).toBeNull();
      expect(request).not.toHaveBeenCalled();
    },
  );

  it('세션 전환 중 위젯이 없으면 새 대화 대신 공개 연락처로 초점을 옮긴다', async () => {
    render(true, 'en', false, true);
    act(() => announceSessionChange('changing'));
    await click(getDictionary('en').customerCare.openSupport);
    expect(document.activeElement).toBe(container.querySelector('#contact'));
    expect(request).not.toHaveBeenCalled();
  });
});

describe('SupportWidget', () => {
  it('후속 페이지의 저장 상한이 바뀌어도 받은 이력과 작성자를 순서대로 표시한다', async () => {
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
          messages: [
            message(3, 'FUTURE_AUTHOR', 'Follow-up'),
            message(4, 'AGENT', 'Newly saved reply'),
          ],
          hasNext: true,
          nextCursor: 4,
          lastSeq: 5,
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
      'Support agentNewly saved reply',
    ]);
    expect(rows.map((row) => row.className)).toEqual([
      expect.stringContaining('self-end'),
      expect.stringContaining('self-start'),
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
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockResolvedValueOnce(page(1, [message(1, 'AGENT', '무엇을 도와드릴까요?')]));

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
    await click(ko.requestAgent);
    expect(container.textContent).toContain(ko.waiting);
    await click(ko.refresh);
    expect(container.textContent).toContain(ko.connected);
    expect(container.textContent).not.toContain(ko.cancelRequest);
    expect(textInOrder()).toEqual([`${ko.agent}무엇을 도와드릴까요?`]);
  });

  it.each([
    { locale: 'ko', start: 'AI_ACTIVE', current: 'RESOLVED', cancel: false },
    { locale: 'en', start: 'WAITING_AGENT', current: 'HUMAN_ACTIVE', cancel: true },
  ] as const)(
    '$locale 이관 충돌은 같은 요청을 반복하지 않고 서버 상태와 다음 메시지를 반영한다',
    async ({ locale, start, current, cancel }) => {
      const copy = getDictionary(locale).support;
      const action = cancel ? copy.cancelRequest : copy.requestAgent;
      request
        .mockResolvedValueOnce(envelope(conversation(start)))
        .mockResolvedValueOnce(page(1, [message(1, 'CUSTOMER', 'First')]))
        .mockResolvedValueOnce(envelope(null, 409, 'SUPPORT_020'))
        .mockResolvedValueOnce(envelope(conversation(current)))
        .mockResolvedValueOnce(page(2, [message(2, 'AGENT', 'Next')]));

      render(true, locale);
      await click(copy.title);
      setDraft('Current draft');
      button(action).focus();
      await click(action);

      expect(request.mock.calls.map(([url, init]) => [url, init?.method ?? 'GET'])).toEqual([
        [path, 'POST'],
        [path + '/123/messages?cursor=0', 'GET'],
        [path + '/123/handoff' + (cancel ? '/cancel' : ''), 'POST'],
        [path + '/123', 'GET'],
        [path + '/123/messages?cursor=1', 'GET'],
      ]);
      expect(textInOrder()).toEqual([copy.customer + 'First', copy.agent + 'Next']);
      expect(container.textContent).toContain(cancel ? copy.connected : copy.ended);
      expect(container.textContent).not.toContain(action);
      expect(container.querySelector('[role="alert"]')).toBeNull();
      expect(document.activeElement).toBe(button(copy.close));
      if (cancel) {
        expect(container.querySelector('textarea')?.value).toBe('Current draft');
        expect(button(copy.send).disabled).toBe(false);
      } else {
        expect(container.querySelector('textarea')).toBeNull();
        expect(button(copy.startNew).disabled).toBe(false);
      }
    },
  );

  it.each(['ko', 'en'] as const)(
    '%s 연결 요청과 재확인을 같은 상태 영역에서 알리고 최신 대기는 확인 뒤에 표시한다',
    async (locale) => {
      const copy = getDictionary(locale).support;
      const submission = pendingResponse();
      const verification = pendingResponse();
      request
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(1, [message(1, 'CUSTOMER', 'Synthetic inquiry')]))
        .mockReturnValueOnce(submission.promise)
        .mockReturnValueOnce(verification.promise)
        .mockResolvedValueOnce(page(1))
        .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
        .mockResolvedValueOnce(page(1));

      render(true, locale);
      await click(copy.title);
      const announcement = container.querySelector('[role="status"]');
      expect(announcement?.textContent).toBe('');
      button(copy.requestAgent).focus();
      await click(copy.requestAgent);
      expect(announcement?.textContent).toBe(copy.requestingAgent);
      expect(button(copy.requestAgent).disabled).toBe(true);
      expect(document.activeElement).toBe(button(copy.close));

      await act(async () => submission.resolve(envelope(null, 409, 'SUPPORT_020')));
      expect(container.querySelector('[role="status"]')).toBe(announcement);
      expect(announcement?.textContent).toBe(copy.checkingHandoff);
      expect(container.textContent).not.toContain(copy.loading);

      await act(async () => verification.resolve(envelope(null, 503)));
      expect(announcement?.textContent).toBe('');
      expect(container.querySelector('[role="alert"]')?.textContent).toBe(copy.statusUnavailable);
      expect(button(copy.requestAgent).disabled).toBe(true);
      expect(textInOrder()).toEqual([copy.customer + 'Synthetic inquiry']);

      await click(copy.refresh);
      expect(container.querySelector('[role="alert"]')).toBeNull();
      expect(container.querySelector('[role="status"]')).toBe(announcement);
      expect(announcement?.textContent).toBe(copy.waiting);
      expect(button(copy.cancelRequest).disabled).toBe(false);
      expect(request.mock.calls.filter(([url]) => url === path + '/123/handoff')).toHaveLength(1);
    },
  );

  it.each([503, 429])(
    '이관 충돌 후 상태 조회가 %s이면 다시 읽을 때까지 쓰기가 잠긴다',
    async (status) => {
      vi.useFakeTimers();
      const failedRead = envelope(null, status);
      if (status === 429) failedRead.headers.set('Retry-After', '65');
      const detail = pendingResponse();
      request
        .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
        .mockResolvedValueOnce(page(1, [message(1, 'CUSTOMER', 'First')]))
        .mockResolvedValueOnce(envelope(null, 409, 'SUPPORT_020'))
        .mockReturnValueOnce(detail.promise)
        .mockResolvedValueOnce(page(1))
        .mockResolvedValueOnce(envelope(conversation('CLOSED')))
        .mockResolvedValueOnce(page(1));

      render();
      await click(labels.title);
      setDraft('Current draft');
      const announcement = container.querySelector('[role="status"]');
      expect(announcement?.textContent).toBe(labels.waiting);
      await click(labels.cancelRequest);
      expect(announcement?.textContent).toBe(labels.checkingHandoff);
      expect(button(labels.refresh).disabled).toBe(true);
      expect(button(labels.cancelRequest).disabled).toBe(true);
      expect(button(labels.send).disabled).toBe(true);

      await act(async () => detail.resolve(failedRead));
      expect(container.querySelector('[role="alert"]')?.textContent).toBe(
        status === 429 ? labels.statusRateLimited : labels.statusUnavailable,
      );
      expect(announcement?.textContent).toBe('');
      expect(textInOrder()).toEqual(['YouFirst']);
      expect(button(labels.cancelRequest).disabled).toBe(true);
      expect(button(labels.send).disabled).toBe(true);
      const refresh = button(labels.refresh);
      if (status === 429) {
        await advance(64_999);
        expect(refresh.disabled).toBe(true);
        await click(labels.refresh);
        expect(request).toHaveBeenCalledTimes(5);
        await advance(1);
      }
      expect(refresh.disabled).toBe(false);
      await click(labels.refresh);
      expect(container.querySelector('[role="alert"]')).toBeNull();
      expect(container.textContent).toContain(labels.ended);
      expect(container.querySelector('textarea')).toBeNull();
      expect(button(labels.startNew).disabled).toBe(false);
      expect(request.mock.calls.filter(([, init]) => init?.method === 'POST')).toHaveLength(2);
    },
  );

  it.each(['ko', 'en'] as const)(
    '%s 연결 취소 충돌 후에는 상세와 이력을 모두 확인해야 연결과 답장을 알린다',
    async (locale) => {
      const copy = getDictionary(locale).support;
      const detail = pendingResponse();
      const history = pendingResponse();
      const inquiry = 'Synthetic inquiry';
      const reply = 'Synthetic agent reply';
      const draft = 'Draft to keep';
      const replyPage = () => page(2, [message(2, 'AGENT', reply)]);
      request
        .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
        .mockResolvedValueOnce(page(1, [message(1, 'CUSTOMER', inquiry)]))
        .mockResolvedValueOnce(envelope(null, 409, 'SUPPORT_020'))
        .mockResolvedValueOnce(envelope(null, 503))
        .mockResolvedValueOnce(replyPage())
        .mockReturnValueOnce(detail.promise)
        .mockReturnValueOnce(history.promise);

      render(true, locale);
      await click(copy.title);
      setDraft(draft);
      const announcement = container.querySelector('[role="status"]');
      expect(announcement?.textContent).toBe(copy.waiting);
      button(copy.cancelRequest).focus();
      await click(copy.cancelRequest);

      const warning = container.querySelectorAll('[role="alert"]');
      expect(warning).toHaveLength(1);
      expect(warning[0]?.textContent).toBe(copy.statusUnavailable);
      expect(announcement?.textContent).toBe('');
      expect(container.textContent).not.toContain(copy.waiting);
      expect(textInOrder()).toEqual([copy.customer + inquiry]);
      expect(container.querySelector('textarea')?.value).toBe(draft);
      expect(button(copy.cancelRequest).disabled).toBe(true);
      expect(button(copy.send).disabled).toBe(true);
      expect(document.activeElement).toBe(button(copy.close));

      button(copy.refresh).focus();
      await click(copy.refresh);
      await act(async () => detail.resolve(envelope(conversation('HUMAN_ACTIVE'))));
      expect(container.textContent).not.toContain(copy.waiting);
      expect(container.textContent).not.toContain(copy.connected);
      expect(container.textContent).not.toContain(copy.newAgentReply);
      expect(textInOrder()).toEqual([copy.customer + inquiry]);
      expect(container.querySelector('textarea')?.value).toBe(draft);
      expect(container.querySelector('textarea')?.disabled).toBe(true);
      expect(button(copy.cancelRequest).disabled).toBe(true);
      expect(button(copy.send).disabled).toBe(true);

      await act(async () => history.resolve(replyPage()));
      expect(container.querySelector('[role="alert"]')).toBeNull();
      expect(container.querySelector('[role="status"]')).toBe(announcement);
      expect(announcement?.textContent).toBe(copy.connected);
      expect(
        [...container.querySelectorAll('[role="status"]')].filter(
          (region) => region.textContent === copy.newAgentReply,
        ),
      ).toHaveLength(1);
      expect(textInOrder()).toEqual([copy.customer + inquiry, copy.agent + reply]);
      expect(container.querySelector('textarea')?.value).toBe(draft);
      expect(container.querySelector('textarea')?.disabled).toBe(false);
      expect(button(copy.send).disabled).toBe(false);
      expect(document.activeElement).toBe(button(copy.close));
      expect(request.mock.calls.map(([url, init]) => [url, init?.method ?? 'GET'])).toEqual([
        [path, 'POST'],
        [path + '/123/messages?cursor=0', 'GET'],
        [path + '/123/handoff/cancel', 'POST'],
        [path + '/123', 'GET'],
        [path + '/123/messages?cursor=1', 'GET'],
        [path + '/123', 'GET'],
        [path + '/123/messages?cursor=1', 'GET'],
      ]);
    },
  );

  it('이관 재조회에서 일시 오류가 먼저 와도 다른 응답이 401이면 기존 이력과 초안을 비운다', async () => {
    const history = pendingResponse();
    request
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(page(1, [message(1, 'CUSTOMER', 'First')]))
      .mockResolvedValueOnce(envelope(null, 503))
      .mockResolvedValueOnce(envelope(null, 409, 'SUPPORT_020'))
      .mockResolvedValueOnce(envelope(null, 503))
      .mockReturnValueOnce(history.promise)
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(page(0));

    render();
    await click(labels.title);
    setDraft('Undelivered draft');
    await click(labels.send);
    button(labels.cancelRequest).focus();
    await click(labels.cancelRequest);
    expect(textInOrder()).toEqual(['YouFirst']);
    await act(async () => history.resolve(envelope(null, 401, 'AUTH_001')));
    expect(textInOrder()).toEqual([]);
    expect(container.querySelector('textarea')).toBeNull();
    expect(container.querySelector('[role="alert"]')?.textContent).toBe(labels.signInAgain);
    expect(container.querySelector('a')?.getAttribute('href')).toBe('/en/login');
    expect(document.activeElement).toBe(button(labels.close));

    await click(labels.close);
    await click(labels.title);
    expect(container.querySelector('textarea')?.value).toBe('');
  });

  it('종료 이력은 별도 대화의 첫 메시지 페이지를 읽을 때까지 그대로 둔다', async () => {
    const ko = getDictionary('ko').support;
    const fresh = { id: '456', status: 'AI_ACTIVE' };
    const newHistory = pendingResponse();
    request
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(page(1, [message(1, 'CUSTOMER', '기존 문의')]))
      .mockResolvedValueOnce(envelope(null, 503))
      .mockResolvedValueOnce(envelope(conversation('RESOLVED')))
      .mockResolvedValueOnce(page(2, [message(2, 'AGENT', '이전 답변')]))
      .mockResolvedValueOnce(envelope(fresh))
      .mockResolvedValueOnce(envelope(null, 503))
      .mockResolvedValueOnce(envelope(fresh))
      .mockReturnValueOnce(newHistory.promise)
      .mockResolvedValueOnce(envelope(fresh))
      .mockResolvedValueOnce(page(1));

    render(true, 'ko');
    await click(ko.title);
    setDraft('전송 실패한 초안');
    await click(ko.send);
    await click(ko.refresh);
    expect(container.textContent).toContain(ko.ended);
    expect(container.querySelector('textarea')).toBeNull();

    button(ko.startNew).focus();
    await click(ko.startNew);
    expect(container.querySelector('[role="alert"]')?.textContent).toBe(ko.tryAgain);
    expect(textInOrder()).toEqual([ko.customer + '기존 문의', ko.agent + '이전 답변']);
    expect(document.activeElement).toBe(button(ko.close));

    await click(ko.startNew);
    expect(button(ko.startNew).disabled).toBe(true);
    expect(container.textContent).toContain(ko.ended);
    expect(request.mock.calls[7]).toEqual([
      path,
      expect.objectContaining({ method: 'POST', body: '{"locale":"KO"}' }),
    ]);
    expect(request.mock.calls[8]?.[0]).toBe(path + '/456/messages?cursor=0');
    await act(async () => newHistory.resolve(page(1, [message(1, 'AI', '새 대화')])));
    expect(textInOrder()).toEqual([ko.ai + '새 대화']);
    expect(container.textContent).not.toContain(ko.startNew);
    expect(container.textContent).not.toContain(ko.newAgentReply);
    expect(container.querySelector('textarea')?.value).toBe('');
    expect(document.activeElement).toBe(button(ko.close));
    await click(ko.refresh);
    expect(request.mock.calls[10]?.[0]).toBe(path + '/456/messages?cursor=1');
  });

  it('같은 상담의 이력 읽기가 끝난 뒤에만 닫기 전 초안을 되살린다', async () => {
    const existing = [message(1, 'CUSTOMER', 'Previous inquiry')];
    const reopenedHistory = pendingResponse();
    request
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(page(1, existing))
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockReturnValueOnce(reopenedHistory.promise);

    render();
    await click(labels.title);
    const draft = 'Edited draft with trailing space ';
    setDraft(draft);
    await click(labels.close);
    expect(container.querySelector('textarea')).toBeNull();

    await click(labels.title);
    expect(container.querySelector('textarea')).toBeNull();
    expect(textInOrder()).toEqual([]);
    await act(async () => reopenedHistory.resolve(page(1, existing)));
    expect(textInOrder()).toEqual(['YouPrevious inquiry']);
    expect(container.querySelector('textarea')?.value).toBe(draft);
    expect(button(labels.order.label).disabled).toBe(true);
    expect(
      request.mock.calls.filter(([url, init]) => url !== path && init?.method === 'POST'),
    ).toEqual([]);
  });

  it.each(['다른 상담', '이력 권한 거부', '새 세션'] as const)(
    '%s에서는 닫은 위젯의 초안을 복원하지 않는다',
    async (boundary) => {
      const same = conversation('WAITING_AGENT');
      request.mockResolvedValueOnce(envelope(same)).mockResolvedValueOnce(page(0));

      render();
      await click(labels.title);
      setDraft('Previous private draft');
      await click(labels.close);

      if (boundary === '새 세션') {
        render(false);
        render();
      }
      const reopened = boundary === '다른 상담' ? { ...same, id: '456' } : same;
      request
        .mockResolvedValueOnce(envelope(reopened))
        .mockResolvedValueOnce(boundary === '이력 권한 거부' ? envelope(null, 403) : page(0));
      await click(labels.title);
      if (boundary === '이력 권한 거부') {
        expect(container.querySelector('textarea')).toBeNull();
        await click(labels.close);
        request.mockResolvedValueOnce(envelope(same)).mockResolvedValueOnce(page(0));
        await click(labels.title);
      }
      expect(container.querySelector('textarea')?.value).toBe('');
    },
  );

  it.each(['ko', 'en'] as const)(
    '%s 고객센터를 열 수 있을 때만 고객 안내 찾기 링크를 새 탭으로 둔다',
    async (locale) => {
      const copy = getDictionary(locale).support;
      const guideLink = () =>
        [...container.querySelectorAll<HTMLAnchorElement>('a')].find((link) =>
          link.textContent?.startsWith(copy.searchGuides),
        );
      request
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(0));
      render(true, locale);
      await click(copy.title);
      expect(container.querySelector('textarea')).not.toBeNull();
      expect(guideLink()).toBeUndefined();

      render(false);
      request
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(0));
      render(true, locale, false, false, '/customer-care');
      await click(copy.title);
      const link = guideLink()!;
      expect(link.closest('[role="group"]')?.getAttribute('aria-label')).toBe(copy.quickTopics);
      expect(link.textContent).toBe(`${copy.searchGuides} (${copy.viewOrdersNewTab})`);
      expect(link.getAttribute('href')).toBe(
        locale === 'en' ? '/en/customer-care' : '/customer-care',
      );
      expect(link.getAttribute('data-prefetch')).toBe('false');
      expect(link.target).toBe('_blank');
      expect(link.rel).toContain('noopener');
    },
  );

  it.each(['ko', 'en'] as const)(
    '%s 빠른 문의는 초안을 채우거나 배송 확인을 안내한다',
    async (locale) => {
      const copy = getDictionary(locale).support;
      request
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(0));

      render(true, locale);
      await click(copy.title);
      expect(container.querySelector('[role="group"]')?.getAttribute('aria-label')).toBe(
        copy.quickTopics,
      );
      expect(button(copy.delivery).getAttribute('aria-expanded')).toBe('false');
      const ordersLink = container.querySelector<HTMLAnchorElement>('a')!;
      expect(ordersLink.textContent).toBe(`${copy.viewOrders} (${copy.viewOrdersNewTab})`);
      expect(ordersLink.getAttribute('href')).toBe(
        locale === 'en' ? '/en/mypage/orders' : '/mypage/orders',
      );
      expect(ordersLink.getAttribute('data-prefetch')).toBe('false');
      expect(ordersLink.target).toBe('_blank');
      expect(ordersLink.rel).toContain('noopener');
      for (const topic of [copy.size, copy.exchange, copy.order]) {
        await click(topic.label);
        expect(container.querySelector('textarea')?.value).toBe(topic.draft);
        expect(document.activeElement).toBe(container.querySelector('textarea'));
        setDraft('');
      }
      setDraft('Existing draft');
      expect(button(copy.size.label).disabled).toBe(true);
      await click(copy.delivery);
      expect(button(copy.delivery).getAttribute('aria-expanded')).toBe('true');
      expect(container.textContent).toContain(copy.deliveryGuide);
      const input = container.querySelector('textarea')!;
      expect(input.value).toBe('Existing draft');
      const hint = document.getElementById(
        input.getAttribute('aria-describedby') ?? '',
      )?.textContent;
      expect(hint).toContain(locale === 'en' ? 'Track order' : '배송 조회 주문번호');
      expect(hint).toContain(
        locale === 'en'
          ? 'If automated delivery lookup is available'
          : '자동 배송 조회가 제공되는 경우',
      );

      await act(async () => ordersLink.click());
      expect(container.querySelector('dialog')?.open).toBe(true);
      expect(input.value).toBe('Existing draft');
      expect(container.querySelectorAll('a')).toHaveLength(1);
      expect(request.mock.calls.map(([url]) => url)).toEqual([
        path,
        `${path}/123/messages?cursor=0`,
      ]);
    },
  );

  it.each(['ko', 'en'] as const)(
    '%s 게시된 교환·반품 안내를 열 때만 읽고 상담 상태와 기존 초안을 보존한다',
    async (locale) => {
      const copy = getDictionary(locale).support;
      const guide = pendingResponse();
      const publishedText = '<b>Synthetic guide</b>';
      request
        .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
        .mockResolvedValueOnce(page(1, [message(1, 'CUSTOMER', 'Previous inquiry')]))
        .mockReturnValueOnce(guide.promise);
      render(true, locale);
      await click(copy.title);
      setDraft('Existing draft');
      expect(request).toHaveBeenCalledTimes(2);

      const trigger = button(copy.exchangeGuide);
      expect(trigger.getAttribute('aria-expanded')).toBe('false');
      await click(copy.exchangeGuide);
      const panel = document.getElementById(trigger.getAttribute('aria-controls')!);
      const status = panel?.querySelector('[role="status"]');
      expect(trigger.getAttribute('aria-expanded')).toBe('true');
      expect(status?.textContent).toBe(copy.exchangeGuideLoading);
      expect(request.mock.calls.at(-1)).toEqual([
        `/api/v1/store/customer-care-guides?locale=${locale}`,
        expect.objectContaining({ cache: 'no-store', credentials: 'same-origin' }),
      ]);

      await act(async () => {
        guide.resolve(
          envelope({
            locale,
            publishedAt: '2026-12-01T00:00:00Z',
            exchangeReturnText: publishedText,
          }),
        );
      });
      expect(status?.textContent).toBe(copy.exchangeGuideReady);
      expect(panel?.textContent).toContain(publishedText);
      expect(panel?.querySelector('b')).toBeNull();
      expect(container.querySelector('textarea')?.value).toBe('Existing draft');
      expect(container.textContent).toContain(copy.waiting);
      expect(textInOrder()).toEqual([`${copy.customer}Previous inquiry`]);
      expect(request).toHaveBeenCalledTimes(3);
    },
  );

  it('교환·반품 안내를 닫으면 이전 조회를 취소하고 빈 안내와 조회 실패를 구분한다', async () => {
    const copy = getDictionary('en');
    const old = pendingResponse();
    request
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockResolvedValueOnce(page(0))
      .mockReturnValueOnce(old.promise)
      .mockResolvedValueOnce(envelope(null, 404, 'CUSTOMER_CARE_GUIDE_001'))
      .mockResolvedValueOnce(
        envelope({
          locale: 'ko',
          publishedAt: '2026-12-01T00:00:00Z',
          exchangeReturnText: 'Other locale',
        }),
      );

    render();
    await click(copy.support.title);
    await click(copy.support.exchangeGuide);
    const signal = request.mock.calls.at(-1)?.[1]?.signal;
    expect(signal?.aborted).toBe(false);
    await click(copy.support.exchangeGuide);
    expect(signal?.aborted).toBe(true);
    await click(copy.support.exchangeGuide);
    expect(container.textContent).toContain(copy.customerCare.guideEmpty);
    await act(async () => {
      old.resolve(
        envelope({
          locale: 'en',
          publishedAt: '2026-12-01T00:00:00Z',
          exchangeReturnText: 'Old guide',
        }),
      );
    });
    expect(container.textContent).not.toContain('Old guide');
    await click(copy.support.exchangeGuide);
    await click(copy.support.exchangeGuide);
    expect(container.textContent).toContain(copy.customerCare.guideUnavailable);
    expect(container.textContent).not.toContain('Other locale');
    expect(container.querySelector('dialog')?.open).toBe(true);
  });

  it('새 자동 답변은 작성자와 라이브 알림으로 구분하고 이력을 다시 읽어도 중복하지 않는다', async () => {
    const answer = message(1, 'AI', 'The confirmed shipment status is in transit.');
    request
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(0))
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(1, [answer]))
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(1, [answer]));

    render();
    await click(labels.title);
    await click(labels.refresh);
    await click(labels.refresh);

    expect(textInOrder()).toEqual([`Automated reply${answer.content}`]);
    expect(
      [...container.querySelectorAll('[role="status"]')].map((node) => node.textContent),
    ).toContain('A new automated reply is available.');
  });

  it.each(['ko', 'en'] as const)(
    '%s 명시적 전송 뒤 접수와 서버 자동 이관을 보여주고 갱신 시 상담원 답장을 확인한다',
    async (locale) => {
      const copy = getDictionary(locale).support;
      const edited =
        locale === 'ko' ? '이 상품을 교환하고 싶어요.' : 'I want to exchange this item.';
      const stored = message(1, 'CUSTOMER', edited);
      request
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(0))
        .mockResolvedValueOnce(envelope(stored))
        .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
        .mockResolvedValueOnce(page(1, [stored]))
        .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
        .mockResolvedValueOnce(page(2, [message(2, 'AGENT', 'Agent reply')]));

      render(true, locale);
      await click(copy.title);
      await click(copy.exchange.label);
      expect(container.querySelector('textarea')?.value).toBe(copy.exchange.draft);
      setDraft(edited);
      expect(request).toHaveBeenCalledTimes(2);
      expect(container.textContent).not.toContain(copy.messageReceived);
      await click(copy.send);
      expect(request.mock.calls[2]?.[1]).toMatchObject({
        method: 'POST',
        body: JSON.stringify({ content: edited, includeFaqAnswer: true }),
      });
      expect(container.textContent).toContain(copy.messageReceived);
      expect(container.textContent).toContain(copy.waiting);
      expect(textInOrder()).toEqual([`${copy.customer}${stored.content}`]);
      expect(container.querySelector('textarea')?.value).toBe('');

      await click(copy.refresh);
      expect(request.mock.calls[6]?.[0]).toBe(`${path}/123/messages?cursor=1`);
      expect(container.textContent).toContain(copy.connected);
      expect(textInOrder()).toEqual([
        `${copy.customer}${stored.content}`,
        `${copy.agent}Agent reply`,
      ]);
    },
  );

  it('처음 이력 읽기에 실패한 뒤 다시 시도하면 닫기 버튼으로 초점을 옮긴다', async () => {
    const history = pendingResponse();
    request
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(envelope(null, 503))
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockReturnValueOnce(history.promise);
    render();
    await click(labels.title);
    const retry = button(labels.retry);
    retry.focus();
    await act(async () => retry.click());
    expect(retry.isConnected).toBe(false);
    expect(document.activeElement).toBe(button(labels.close));
    expect(container.textContent).toContain(labels.loading);

    await act(async () => history.resolve(page(1, [message(1, 'CUSTOMER', 'Old')])));
    expect(textInOrder()).toEqual(['YouOld']);
    expect(document.activeElement).toBe(button(labels.close));
  });

  it('접수 직후 상태 조회가 실패해도 저장된 메시지를 유지하고 다시 읽기만 한다', async () => {
    const stored = message(1, 'CUSTOMER', 'My question');
    request
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(0))
      .mockResolvedValueOnce(envelope(stored))
      .mockRejectedValueOnce(new TypeError('read failed'))
      .mockResolvedValueOnce(page(1, [stored]))
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(page(1, [stored]));

    render();
    await click(labels.title);
    setDraft(stored.content);
    await click(labels.send);
    expect(container.textContent).toContain(labels.messageReceived);
    expect(container.querySelector('[role="alert"]')?.textContent).toBe(labels.statusUnavailable);
    expect(textInOrder()).toEqual(['YouMy question']);
    expect(button(labels.send).disabled).toBe(true);

    await click(labels.refresh);
    expect(container.textContent).toContain(labels.waiting);
    expect(container.querySelector('[role="alert"]')).toBeNull();
    expect(textInOrder()).toEqual(['YouMy question']);
    expect(request.mock.calls.filter(([, init]) => init?.method === 'POST')).toHaveLength(2);
    expect(request.mock.calls[6]?.[0]).toBe(`${path}/123/messages?cursor=0`);
  });

  it('접수 뒤 조회 제한은 Retry-After 동안 조회만 막는다', async () => {
    vi.useFakeTimers();
    const received = message(1, 'CUSTOMER', 'My question');
    const limited = envelope(null, 429);
    limited.headers.set('Retry-After', '3');
    request
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(0))
      .mockResolvedValueOnce(envelope(received))
      .mockResolvedValueOnce(limited)
      .mockResolvedValueOnce(page(1, [received]))
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(page(1, [received]));

    render();
    await click(labels.title);
    setDraft(received.content);
    await click(labels.send);
    expect(container.textContent).toContain(labels.messageReceived);
    expect(button(labels.refresh).disabled).toBe(true);
    setDraft('A new question');
    expect(button(labels.send).disabled).toBe(false);
    await advance(2_999);
    await click(labels.refresh);
    expect(request).toHaveBeenCalledTimes(5);

    await advance(1);
    await click(labels.refresh);
    expect(request).toHaveBeenCalledTimes(7);
    expect(container.textContent).toContain(labels.waiting);
    expect(container.querySelector('textarea')?.value).toBe('A new question');
  });

  it.each([
    ['ko', '배송 상태가 궁금해요.', '요청이 너무 많습니다. 잠시 후 다시 시도해 주세요.'],
    ['en', 'Where is my shipment?', 'Too many requests. Try again shortly.'],
  ] as const)(
    '%s 메시지 전송이 제한되면 초안을 보존하고 Retry-After 뒤 같은 키로 재시도한다',
    async (locale, content, rateLimited) => {
      vi.useFakeTimers();
      const copy = getDictionary(locale).support;
      const draft = `  ${content}  `;
      const stored = message(1, 'CUSTOMER', content);
      const limited = envelope(null, 429);
      limited.headers.set('Retry-After', '3');
      request
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(0))
        .mockResolvedValueOnce(limited)
        .mockResolvedValueOnce(envelope(stored))
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(1, [stored]));

      render(true, locale);
      await click(copy.title);
      setDraft(draft);
      await click(copy.send);
      expect(container.querySelector('[role="alert"]')?.textContent).toBe(rateLimited);
      expect(container.querySelector('textarea')?.value).toBe(draft);
      expect(container.textContent).not.toContain(copy.messageReceived);
      expect(textInOrder()).toEqual([]);

      await advance(2_999);
      expect(button(copy.send).disabled).toBe(true);
      await click(copy.send);
      expect(request).toHaveBeenCalledTimes(3);

      await advance(1);
      expect(request).toHaveBeenCalledTimes(3);
      expect(button(copy.send).disabled).toBe(false);
      expect(container.querySelector('textarea')?.value).toBe(draft);
      await click(copy.send);

      expect(request).toHaveBeenCalledTimes(6);
      const [firstUrl, firstSend] = request.mock.calls[2]!;
      const [retryUrl, retrySend] = request.mock.calls[3]!;
      const key = new Headers(firstSend?.headers).get('Idempotency-Key');
      expect(key).toMatch(/^[0-9a-f-]{36}$/);
      expect(firstUrl).toBe(`${path}/123/messages`);
      expect(retryUrl).toBe(firstUrl);
      expect(firstSend).toMatchObject({
        method: 'POST',
        body: JSON.stringify({ content, includeFaqAnswer: true }),
      });
      expect(retrySend).toMatchObject({ method: 'POST', body: firstSend?.body });
      expect(new Headers(retrySend?.headers).get('Idempotency-Key')).toBe(key);
      expect(container.querySelector('[role="alert"]')).toBeNull();
      expect(container.querySelector('textarea')?.value).toBe('');
      expect(container.textContent).toContain(copy.messageReceived);
      expect(textInOrder()).toEqual([`${copy.customer}${content}`]);
    },
  );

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
    expect(container.textContent).not.toContain(labels.messageReceived);
    await click(labels.send);
    expect(container.textContent).toContain(labels.messageReceived);

    const firstSend = request.mock.calls[2]?.[1];
    const retry = request.mock.calls[3]?.[1];
    const key = new Headers(firstSend?.headers).get('idempotency-key');
    expect(key).toMatch(/^[0-9a-f-]{36}$/);
    expect(new Headers(retry?.headers).get('idempotency-key')).toBe(key);
    expect(firstSend?.body).toBe('{"content":"Next","includeFaqAnswer":true}');
    expect(retry?.body).toBe(firstSend?.body);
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
    expect(container.querySelector('a')?.getAttribute('href')).toBe('/en/login');
  });
});

describe('자동 답변과 해결 확인', () => {
  const ko = getDictionary('ko').support;
  const question = message(1, 'CUSTOMER', '세탁은 어떻게 하나요?');
  const faqAnswer = {
    id: '9007199254740993',
    seq: 2,
    sourceCustomerMessageId: '11',
    content: '찬물에 손세탁해 주세요.',
    documentId: '31',
    revisionNumber: 4,
  };
  const answered = () => envelope({ ...question, id: '11', faqAnswer });
  const shipmentReply = { ...message(1, 'AI', '배송 중입니다.'), id: '21' };

  function statuses() {
    return [...container.querySelectorAll('[role="status"]')].map((node) => node.textContent);
  }

  function hasButton(label: string) {
    return [...container.querySelectorAll('button')].some((node) => node.textContent === label);
  }

  /** 배송 자동 답변이 마지막인 상담을 연다 */
  async function openAnswered(locale: 'ko' | 'en' = 'ko') {
    request
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(1, [shipmentReply]));
    render(true, locale);
    await click(getDictionary(locale).support.title);
  }

  it.each(['ko', 'en'] as const)(
    '%s 전송 응답의 자동 답변을 순번대로 합치고 이후 조회에 없어도 유지한다',
    async (locale) => {
      const copy = getDictionary(locale).support;
      const submission = pendingResponse();
      const detail = pendingResponse();
      request
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(0))
        .mockReturnValueOnce(submission.promise)
        .mockReturnValueOnce(detail.promise)
        .mockResolvedValueOnce(page(1, [question]))
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(1));

      render(true, locale);
      await click(copy.title);
      setDraft(question.content);
      await click(copy.send);
      expect(statuses()).toContain(copy.sendingForAnswer);
      expect(statuses()).not.toContain(copy.loading);

      await act(async () => submission.resolve(answered()));
      const rows = [`${copy.customer}${question.content}`, `${copy.ai}${faqAnswer.content}`];
      expect(textInOrder()).toEqual(rows);
      expect(statuses()).toContain(copy.newAiReply);
      expect(statuses()).toContain(copy.messageReceived);
      expect(statuses()).not.toContain(copy.sendingForAnswer);

      await act(async () => detail.resolve(envelope(conversation('AI_ACTIVE'))));
      await click(copy.refresh);
      expect(textInOrder()).toEqual(rows);
      expect(button(copy.resolve).disabled).toBe(false);
      expect(
        request.mock.calls.map(([url]) => String(url)).filter((url) => url.includes('cursor')),
      ).toEqual([0, 0, 1].map((cursor) => `${path}/123/messages?cursor=${cursor}`));
    },
  );

  it.each(['ko', 'en'] as const)(
    '%s 새로고침하거나 창을 다시 열어도 이력의 자동 답변을 한 번만 보이고 해결을 확인할 수 있다',
    async (locale) => {
      const copy = getDictionary(locale).support;
      const stored = {
        id: faqAnswer.id,
        seq: faqAnswer.seq,
        authorType: 'AI',
        content: faqAnswer.content,
      };
      const rows = [`${copy.customer}${question.content}`, `${copy.ai}${faqAnswer.content}`];
      request
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(0))
        .mockResolvedValueOnce(answered())
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(2, [question, stored]))
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(2, [question, stored]))
        .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
        .mockResolvedValueOnce(page(2, [question, stored]));
      render(true, locale);
      await click(copy.title);
      setDraft(question.content);
      await click(copy.send);
      expect(textInOrder()).toEqual(rows);

      await click(copy.close);
      expect(textInOrder()).toEqual([]);
      await click(copy.title);
      expect(textInOrder()).toEqual(rows);
      expect(button(copy.resolve).disabled).toBe(false);

      // 상담원이 받은 뒤 새로 불러와도 이미 받은 답변은 남고 해결 확인만 사라진다.
      await click(copy.close);
      await click(copy.title);
      expect(textInOrder()).toEqual(rows);
      expect(hasButton(copy.resolve)).toBe(false);
    },
  );

  it.each(['다음 전송', '상태 변경', '닫기'] as const)(
    '고정 안내는 대화가 아닌 상태로 알리고 %s에서 지운다',
    async (clearing) => {
      const faqNotice = '확인된 답변을 찾지 못했습니다.';
      request
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(0))
        .mockResolvedValueOnce(envelope({ ...question, faqNotice }))
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(1, [question]));
      render(true, 'ko');
      await click(ko.title);
      setDraft(question.content);
      await click(ko.send);
      expect(statuses()).toContain(faqNotice);
      expect(textInOrder()).toEqual([`${ko.customer}${question.content}`]);
      expect(hasButton(ko.resolve)).toBe(false);

      if (clearing === '다음 전송') {
        request.mockReturnValueOnce(pendingResponse().promise);
        setDraft('다른 질문');
        await click(ko.send);
      } else if (clearing === '상태 변경') {
        request
          .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
          .mockResolvedValueOnce(page(1));
        await click(ko.refresh);
        expect(statuses()).toContain(ko.waiting);
      } else {
        await click(ko.close);
      }
      expect(container.textContent).not.toContain(faqNotice);
    },
  );

  it.each(['AI_ACTIVE', 'WAITING_AGENT', 'HUMAN_ACTIVE'])(
    '%s 전송 응답에 자동 답변 필드가 없으면 고객 메시지와 접수만 보인다',
    async (status) => {
      const submission = pendingResponse();
      request
        .mockResolvedValueOnce(envelope(conversation(status)))
        .mockResolvedValueOnce(page(0))
        .mockReturnValueOnce(submission.promise)
        .mockResolvedValueOnce(envelope(conversation(status)))
        .mockResolvedValueOnce(page(1, [question]));
      render(true, 'ko');
      await click(ko.title);
      setDraft(question.content);
      await click(ko.send);
      expect(statuses()).toContain(status === 'AI_ACTIVE' ? ko.sendingForAnswer : ko.sending);

      await act(async () => submission.resolve(envelope(question)));
      expect(textInOrder()).toEqual([`${ko.customer}${question.content}`]);
      expect(statuses().filter(Boolean)).toEqual(
        [
          { AI_ACTIVE: '', WAITING_AGENT: ko.waiting, HUMAN_ACTIVE: ko.connected }[status],
          ko.messageReceived,
        ].filter(Boolean),
      );
      expect(hasButton(ko.resolve)).toBe(false);
    },
  );

  it('전송 응답을 잃으면 같은 본문과 키로 다시 보내 저장된 자동 답변을 한 번만 보인다', async () => {
    request
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(0))
      .mockRejectedValueOnce(new TypeError('network'))
      .mockResolvedValueOnce(answered())
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(1, [question]));
    render(true, 'ko');
    await click(ko.title);
    setDraft(question.content);
    await click(ko.send);
    expect(container.querySelector('[role="alert"]')?.textContent).toBe(ko.tryAgain);
    expect(textInOrder()).toEqual([]);

    await click(ko.send);
    const [first, retry] = [request.mock.calls[2]?.[1], request.mock.calls[3]?.[1]];
    expect(retry?.body).toBe(first?.body);
    expect(new Headers(retry?.headers).get('idempotency-key')).toBe(
      new Headers(first?.headers).get('idempotency-key'),
    );
    expect(textInOrder()).toEqual([
      `${ko.customer}${question.content}`,
      `${ko.ai}${faqAnswer.content}`,
    ]);
  });

  it.each(['ko', 'en'] as const)(
    '%s 자동 답변으로 해결을 확인하면 상담이 끝나고 새 상담을 시작할 수 있다',
    async (locale) => {
      const copy = getDictionary(locale).support;
      const resolution = pendingResponse();
      request
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(0))
        .mockResolvedValueOnce(answered())
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(1, [question]))
        .mockReturnValueOnce(resolution.promise);
      render(true, locale);
      await click(copy.title);
      setDraft(question.content);
      await click(copy.send);

      button(copy.resolve).focus();
      await act(async () => {
        button(copy.resolve).click();
        button(copy.resolve).click();
      });
      const announcement = container.querySelector('[role="status"]');
      expect(announcement?.textContent).toBe(copy.resolving);
      expect(button(copy.resolve).disabled).toBe(true);
      expect(document.activeElement).toBe(button(copy.close));

      await act(async () => resolution.resolve(envelope(conversation('RESOLVED'))));
      expect(request).toHaveBeenCalledTimes(6);
      const [url, init] = request.mock.calls[5]!;
      expect(url).toBe(`${path}/123/resolve`);
      expect(init).toMatchObject({
        method: 'POST',
        body: JSON.stringify({ answerMessageId: faqAnswer.id }),
      });
      expect(new Headers(init?.headers).has('idempotency-key')).toBe(false);
      expect(announcement?.textContent).toBe(copy.ended);
      expect(hasButton(copy.resolve)).toBe(false);
      expect(container.querySelector('textarea')).toBeNull();
      expect(button(copy.startNew).disabled).toBe(false);
      expect(textInOrder()).toContain(`${copy.ai}${faqAnswer.content}`);
    },
  );

  it.each([
    ['배송 자동 답변', 'AI_ACTIVE', [shipmentReply], true],
    ['아이디 없는 답변', 'AI_ACTIVE', [message(1, 'AI', '답변')], false],
    ['답변 뒤 고객 질문', 'AI_ACTIVE', [shipmentReply, message(2, 'CUSTOMER', '질문')], false],
    ['상담원 대기', 'WAITING_AGENT', [shipmentReply], false],
    ['상담원 연결', 'HUMAN_ACTIVE', [shipmentReply], false],
    ['종료', 'RESOLVED', [shipmentReply], false],
  ] as const)(
    '%s이면 해결 확인 버튼 노출은 정해진 조건을 따른다',
    async (_, status, rows, shown) => {
      request
        .mockResolvedValueOnce(envelope(conversation(status)))
        .mockResolvedValueOnce(page(rows.length, [...rows]));
      render(true, 'ko');
      await click(ko.title);
      expect(textInOrder()).toHaveLength(rows.length);
      expect(hasButton(ko.resolve)).toBe(shown);
    },
  );

  it.each([
    { code: 'SUPPORT_020', current: 'WAITING_AGENT', next: [] },
    { code: 'SUPPORT_025', current: 'AI_ACTIVE', next: [] },
    {
      code: 'SUPPORT_025',
      current: 'AI_ACTIVE',
      next: [{ ...message(2, 'AI', '새 답변입니다.'), id: '22' }],
    },
  ])(
    '해결 확인이 $code 로 거절되면 반복하지 않고 현재 상담을 다시 읽는다 ($next.length)',
    async ({ code, current, next }) => {
      const detail = pendingResponse();
      await openAnswered();
      request
        .mockResolvedValueOnce(envelope(null, 409, code))
        .mockReturnValueOnce(detail.promise)
        .mockResolvedValueOnce(page(1 + next.length, next));
      button(ko.resolve).focus();
      await click(ko.resolve);
      const announcement = container.querySelector('[role="status"]');
      expect(announcement?.textContent).toBe(ko.checkingResolution);
      expect(document.activeElement).toBe(button(ko.close));

      await act(async () => detail.resolve(envelope(conversation(current))));
      expect(announcement?.textContent).toBe(current === 'WAITING_AGENT' ? ko.waiting : '');
      expect(container.querySelector('[role="alert"]')).toBeNull();
      expect(textInOrder()).toHaveLength(1 + next.length);
      // 거절된 답변에는 다시 권하지 않고, 그 뒤에 온 답변에는 권한다.
      expect(hasButton(ko.resolve)).toBe(next.length > 0);
      expect(statuses().filter((text) => text === ko.notResolved)).toHaveLength(
        code === 'SUPPORT_025' && next.length === 0 ? 1 : 0,
      );
      expect(button(ko.send)).toBeTruthy();
      expect(request).toHaveBeenCalledTimes(5);
    },
  );

  it.each(['RESOLVED', '새 메시지'])(
    '종료하지 않은 이유는 %s 를 확인하면 사라진다',
    async (change) => {
      await openAnswered('en');
      request
        .mockResolvedValueOnce(envelope(null, 409, 'SUPPORT_025'))
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(1));
      await click(labels.resolve);
      expect(statuses()).toContain(labels.notResolved);

      const ended = change === 'RESOLVED';
      request
        .mockResolvedValueOnce(envelope(conversation(ended ? change : 'AI_ACTIVE')))
        .mockResolvedValueOnce(ended ? page(1) : page(2, [message(2, 'CUSTOMER', 'Other tab')]));
      await click(labels.refresh);
      expect(container.textContent).not.toContain(labels.notResolved);
      expect(hasButton(labels.resolve)).toBe(false);
    },
  );

  it('거절 뒤 상태 조회도 실패하면 다시 읽을 때까지 쓰기를 잠근다', async () => {
    await openAnswered();
    request
      .mockResolvedValueOnce(envelope(null, 409, 'SUPPORT_020'))
      .mockResolvedValueOnce(envelope(null, 503))
      .mockResolvedValueOnce(page(1))
      .mockResolvedValueOnce(envelope(conversation('RESOLVED')))
      .mockResolvedValueOnce(page(1));
    await click(ko.resolve);
    expect(container.querySelector('[role="alert"]')?.textContent).toBe(ko.statusUnavailable);
    expect(button(ko.resolve).disabled).toBe(true);
    expect(button(ko.requestAgent).disabled).toBe(true);
    expect(container.textContent).not.toContain(ko.notResolved);

    await click(ko.refresh);
    expect(container.querySelector('[role="alert"]')).toBeNull();
    expect(statuses()).toContain(ko.ended);
  });

  it('해결 확인이 제한되면 Retry-After 동안 막고 응답을 잃으면 다시 누를 수 있다', async () => {
    vi.useFakeTimers();
    const limited = envelope(null, 429);
    limited.headers.set('Retry-After', '3');
    await openAnswered('en');
    request
      .mockResolvedValueOnce(limited)
      .mockRejectedValueOnce(new TypeError('network'))
      .mockResolvedValueOnce(envelope(conversation('RESOLVED')));

    await click(labels.resolve);
    expect(container.querySelector('[role="alert"]')?.textContent).toBe(labels.rateLimited);
    await advance(2_999);
    await click(labels.resolve);
    expect(request).toHaveBeenCalledTimes(3);

    await advance(1);
    await click(labels.resolve);
    expect(container.querySelector('[role="alert"]')?.textContent).toBe(labels.tryAgain);
    expect(statuses()).not.toContain(labels.ended);
    await click(labels.resolve);
    expect(container.querySelector('[role="alert"]')).toBeNull();
    expect(statuses()).toContain(labels.ended);
    expect(request).toHaveBeenCalledTimes(5);
  });

  it('해결 확인 중 창을 닫으면 늦은 응답이 다시 연 상담을 바꾸지 않는다', async () => {
    const resolution = pendingResponse();
    await openAnswered();
    request.mockReturnValueOnce(resolution.promise);
    await click(ko.resolve);
    await click(ko.close);
    request
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(1, [shipmentReply]));
    await click(ko.title);
    await act(async () => resolution.resolve(envelope(conversation('RESOLVED'))));
    expect(statuses()).not.toContain(ko.ended);
    expect(button(ko.resolve).disabled).toBe(false);
  });

  it('답변을 기다리는 중 계정이 바뀌면 늦은 자동 답변을 보이지 않는다', async () => {
    const submission = pendingResponse();
    request
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(0))
      .mockReturnValueOnce(submission.promise);
    render(true, 'ko');
    await click(ko.title);
    setDraft(question.content);
    await click(ko.send);
    act(() => announceSessionChange('changing'));
    await act(async () => submission.resolve(answered()));
    act(() => announceSessionChange('changed'));
    expect(container.textContent).not.toContain(faqAnswer.content);
    expect(request).toHaveBeenCalledTimes(3);
  });
});

describe('상담 시간 안내', () => {
  const time = '2026-12-28T00:00:00Z';
  const notice = (code: string, fields = {}) => ({
    code: { code, name: 'Server name', description: 'Server description' },
    ...fields,
  });
  // ICU 판에 따라 오전 · 오후 앞이 좁은 공백일 수 있다.
  const hours = (locale: 'ko' | 'en', value: Parameters<typeof supportHoursNotice>[0]) =>
    supportHoursNotice(
      value,
      getDictionary(locale).support.hours,
      locale,
      'Asia/Seoul',
    )?.replaceAll('\u202f', ' ');

  it('영업시간 밖에서는 다음 시작 시각을, 안에서는 끝과 예상 응답 시간을 시간대와 함께 알린다', () => {
    const outside = notice('RECEIVED_OUTSIDE_HOURS', { nextOpenAt: time });
    expect(hours('ko', outside)).toBe(
      '지금은 상담 운영 시간이 아닙니다. 다음 상담은 12월 28일 (월) 오전 9:00 GMT+9에 시작합니다.',
    );
    expect(hours('en', outside)).toBe(
      'Support is currently outside operating hours. Support reopens on Mon, December 28 at 9:00 AM GMT+9.',
    );
    const within = notice('RECEIVED_WITHIN_HOURS', { closesAt: time, expectedResponseMinutes: 30 });
    expect(hours('ko', within)).toBe(
      '상담 운영은 12월 28일 (월) 오전 9:00 GMT+9에 끝납니다. 예상 응답 시간은 약 30분입니다.',
    );
    expect(hours('en', within)).toBe(
      'Support is open until Mon, December 28 at 9:00 AM GMT+9. Expected response time is about 30 min.',
    );
  });

  it('없는 값은 그 문장만 빼고, 읽을 수 없는 안내는 통째로 뺀다', () => {
    const { outside } = getDictionary('ko').support.hours;
    expect(hours('ko', notice('RECEIVED_OUTSIDE_HOURS'))).toBe(outside);
    expect(hours('ko', notice('RECEIVED_WITHIN_HOURS', { expectedResponseMinutes: 5 }))).toBe(
      '예상 응답 시간은 약 5분입니다.',
    );
    for (const value of [
      undefined,
      notice('RECEIVED_WITHIN_HOURS'),
      notice('FUTURE_CODE', { nextOpenAt: time }),
      notice('RECEIVED_OUTSIDE_HOURS', { nextOpenAt: 'invalid' }),
      notice('RECEIVED_WITHIN_HOURS', { closesAt: 'invalid', expectedResponseMinutes: 5 }),
    ]) {
      expect(hours('ko', value) ?? null).toBeNull();
    }
  });

  it.each(['ko', 'en'] as const)(
    '%s 대기 안내에 상담 시간을 덧붙이고 필드가 사라지면 기존 대기 문구만 보인다',
    async (locale) => {
      const copy = getDictionary(locale).support;
      request
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(0))
        .mockResolvedValueOnce(
          envelope({
            ...conversation('WAITING_AGENT'),
            handoffNotice: notice('RECEIVED_OUTSIDE_HOURS'),
          }),
        )
        .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
        .mockResolvedValueOnce(page(0));
      render(true, locale);
      await click(copy.title);
      await click(copy.requestAgent);
      const announcement = container.querySelector('[role="status"]');
      expect(announcement?.textContent).toBe(`${copy.waiting} ${copy.hours.outside}`);
      expect(container.textContent).not.toContain('Server');
      await click(copy.refresh);
      expect(announcement?.textContent).toBe(copy.waiting);
    },
  );
});

const sockets: FakeSocket[] = [];
const streamTicket = { ticket: 'A'.repeat(43), path: '/ws/v1/support', expiresInSeconds: 60 };

class FakeSocket {
  sent: unknown[] = [];
  close = vi.fn();
  onopen?: () => void;
  onmessage?: (event: { data: string }) => void;
  onclose?: (event: { code: number }) => void;

  constructor(readonly url: string) {
    sockets.push(this);
  }

  send(data: string) {
    this.sent.push(JSON.parse(data));
  }

  frame(type: string, fields?: object) {
    this.onmessage?.({ data: JSON.stringify({ type, ...fields }) });
  }
}

function page(nextCursor: number, messages: ReturnType<typeof message>[] = []) {
  return envelope({ messages, hasNext: false, nextCursor, lastSeq: nextCursor });
}

function pendingResponse() {
  let resolve!: (response: Response) => void;
  const promise = new Promise<Response>((resolveResponse) => {
    resolve = resolveResponse;
  });
  return { promise, resolve };
}

function setDraft(value: string) {
  const input = container.querySelector('textarea')!;
  act(() => {
    Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')?.set?.call(
      input,
      value,
    );
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
}

async function advance(ms: number) {
  await act(async () => vi.advanceTimersByTimeAsync(ms));
}

function ticketUrls() {
  return request.mock.calls.filter(([url]) => String(url).endsWith('/stream-tickets'));
}

describe('SupportWidget live updates', () => {
  beforeEach(() => {
    sockets.length = 0;
    vi.useFakeTimers();
    vi.stubGlobal('WebSocket', FakeSocket);
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
    vi.spyOn(document, 'hasFocus').mockReturnValue(true);
  });

  async function open() {
    request
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(page(1, [message(1, 'CUSTOMER', 'Old')]))
      .mockResolvedValueOnce(envelope(streamTicket));
    render(true, 'en', true);
    await click(labels.title);
    expect(ticketUrls()[0]?.[1]).toMatchObject({ method: 'POST', cache: 'no-store' });
    const socket = sockets[0]!;
    act(() => socket.onopen?.());
    return socket;
  }

  it('현재 인증의 REST로 최신 상담원 답장을 읽고, 재접속에서 커서와 미확정 송신 키를 보존한다', async () => {
    const socket = await open();
    expect(socket.sent).toEqual([{ type: 'subscribe', afterSeq: 1 }]);
    request
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockResolvedValueOnce(page(2, [message(2, 'AGENT', 'Verified reply')]));
    act(() => {
      socket.frame('snapshot', { conversation: conversation('WAITING_AGENT'), messages: [] });
      socket.frame('message.created', { message: message(99, 'AGENT', 'Ignored content') });
      socket.frame('conversation.status.changed', { status: 'CLOSED' });
    });
    await advance(100);
    expect(request).toHaveBeenCalledTimes(5);
    expect(textInOrder()).toEqual(['YouOld', 'Support agentVerified reply']);
    expect(container.textContent).toContain(labels.connected);
    expect(container.querySelector('p[role="status"].sr-only')?.textContent).toBe(
      labels.newAgentReply,
    );

    setDraft('Retry me');
    request.mockRejectedValueOnce(new TypeError('connection interrupted'));
    await click(labels.send);
    const firstSend = request.mock.calls.at(-1)?.[1];
    const retryTicket = { ...streamTicket, ticket: 'B'.repeat(43) };
    request.mockResolvedValueOnce(envelope(retryTicket));
    act(() => socket.onclose?.({ code: 1001 }));
    await advance(1500);
    expect(ticketUrls()).toHaveLength(2);
    const next = sockets[1]!;
    expect(new URL(next.url).searchParams.get('ticket')).toBe(retryTicket.ticket);
    act(() => next.onopen?.());
    expect(next.sent).toEqual([{ type: 'subscribe', afterSeq: 2 }]);

    const stored = message(4, 'CUSTOMER', 'Retry me');
    request
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockResolvedValueOnce(
        envelope({
          messages: [message(3, 'AGENT', 'Missing reply')],
          hasNext: true,
          nextCursor: 3,
          lastSeq: 4,
        }),
      )
      .mockResolvedValueOnce(page(4, [stored]))
      .mockResolvedValueOnce(envelope(stored));
    act(() => {
      socket.frame('message.created');
      next.frame('snapshot', { truncated: true });
    });
    await advance(100);
    expect(request.mock.calls.slice(-2).map(([url]) => url)).toEqual([
      `${path}/123/messages?cursor=2`,
      `${path}/123/messages?cursor=3`,
    ]);
    expect(request.mock.calls.filter(([, init]) => init?.method === 'POST')).toHaveLength(4);
    await click(labels.send);
    const retry = request.mock.calls.at(-1)?.[1];
    expect(new Headers(retry?.headers).get('idempotency-key')).toBe(
      new Headers(firstSend?.headers).get('idempotency-key'),
    );
    expect(retry?.body).toBe(firstSend?.body);
    expect(textInOrder()).toEqual([
      'YouOld',
      'Support agentVerified reply',
      'Support agentMissing reply',
      'YouRetry me',
    ]);
    expect(container.textContent).toContain(labels.messageReceived);

    request
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockResolvedValueOnce(page(5, [message(5, 'AGENT', 'Reply after retry')]));
    await advance(1);
    expect(request.mock.calls.at(-1)?.[0]).toBe(`${path}/123/messages?cursor=4`);
    expect(textInOrder().at(-1)).toBe('Support agentReply after retry');
  });

  it.each([
    ['HUMAN_ACTIVE', labels.connected],
    ['WAITING_AGENT', labels.waiting],
  ])('REST가 %s를 확인한 뒤 늦게 온 취소 응답이 상태를 되돌리지 않는다', async (status, notice) => {
    const socket = await open();
    const cancel = pendingResponse();
    request
      .mockReturnValueOnce(cancel.promise)
      .mockResolvedValueOnce(envelope(conversation(status)))
      .mockResolvedValueOnce(page(1));
    await click(labels.cancelRequest);
    const announcement = container.querySelector('[role="status"]');
    expect(announcement?.textContent).toBe(labels.cancellingAgent);
    act(() => socket.frame('snapshot'));
    await advance(100);
    expect(announcement?.textContent).toBe(notice);

    request.mockResolvedValueOnce(envelope(null, 503)).mockResolvedValueOnce(page(1));
    await act(async () => cancel.resolve(envelope(conversation('AI_ACTIVE'))));
    await advance(0);
    expect(container.textContent).toContain(notice);
    expect(container.textContent).not.toContain(labels.requestAgent);
    expect(
      request.mock.calls.filter(([url]) => String(url).endsWith('/handoff/cancel')),
    ).toHaveLength(1);
  });

  it('취소 전에 시작한 조회가 늦게 끝나도 취소 성공 상태로 전환한다', async () => {
    const socket = await open();
    const history = pendingResponse();
    const cancel = pendingResponse();
    request
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockReturnValueOnce(history.promise)
      .mockReturnValueOnce(cancel.promise)
      .mockResolvedValueOnce(envelope(null, 503))
      .mockResolvedValueOnce(page(1));

    act(() => socket.frame('snapshot'));
    await advance(100);
    await click(labels.cancelRequest);
    await act(async () => history.resolve(page(1)));
    await act(async () => cancel.resolve(envelope(conversation('AI_ACTIVE'))));
    await advance(0);

    expect(container.textContent).not.toContain(labels.waiting);
    expect(button(labels.requestAgent).disabled).toBe(false);
    expect(
      request.mock.calls.filter(([url]) => String(url).endsWith('/handoff/cancel')),
    ).toHaveLength(1);
  });

  it('탭이 돌아오면 이전 이력을 숨긴 상태로 소유권을 확인하고 잃었으면 새 티켓을 받지 않는다', async () => {
    const socket = await open();
    act(() => window.dispatchEvent(new Event('blur')));
    expect(socket.close).toHaveBeenCalledTimes(1);
    expect(textInOrder()).toEqual([]);
    request
      .mockResolvedValueOnce(envelope(null, 404, 'SUPPORT_010'))
      .mockResolvedValueOnce(page(1));
    act(() => window.dispatchEvent(new Event('focus')));
    await advance(0);
    act(() => socket.frame('snapshot', { messages: [message(2, 'AGENT', 'Stale')] }));
    await advance(1500);
    expect(ticketUrls()).toHaveLength(1);
    expect(container.textContent).toContain(labels.noAccess);
    expect(textInOrder()).toEqual([]);
  });

  it('탭 복귀 뒤 이전 자동 답변은 다시 알리지 않고 배송 조회 장애로 바뀐 상담 대기를 알린다', async () => {
    const socket = await open();
    request
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(2, [message(2, 'AI', 'Delivery reply')]));
    act(() => socket.frame('snapshot'));
    await advance(100);
    expect(container.textContent).toContain(labels.newAiReply);
    const conversationStatus = container.querySelector('[role="status"]');
    expect(conversationStatus?.textContent).toBe('');

    act(() => window.dispatchEvent(new Event('blur')));
    expect(container.querySelector('[role="status"]')).toBe(conversationStatus);
    request
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(page(2))
      .mockResolvedValueOnce(envelope(streamTicket));
    act(() => window.dispatchEvent(new Event('focus')));
    await advance(0);

    expect(container.querySelector('[role="status"]')).toBe(conversationStatus);
    expect(conversationStatus?.textContent).toBe(labels.waiting);
    expect(textInOrder()).toEqual(['YouOld', 'Automated replyDelivery reply']);
    expect(container.textContent).not.toContain(labels.newAiReply);
  });

  it('전송 응답의 자동 답변은 실시간 조회와 탭 복귀 뒤에도 남고 해결 확인은 상태 조회로 이어진다', async () => {
    const socket = await open();
    const asked = message(2, 'CUSTOMER', 'How do I wash this?');
    request
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(1));
    act(() => socket.frame('snapshot'));
    await advance(100);

    request
      .mockResolvedValueOnce(
        envelope({ ...asked, faqAnswer: { id: '33', seq: 3, content: 'Hand wash cold.' } }),
      )
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(2, [asked]));
    setDraft(asked.content);
    await click(labels.send);
    await advance(0);
    const rows = ['YouOld', 'YouHow do I wash this?', 'Automated replyHand wash cold.'];
    expect(textInOrder()).toEqual(rows);
    setDraft(asked.content);

    act(() => window.dispatchEvent(new Event('blur')));
    expect(textInOrder()).toEqual([]);
    request
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(2))
      .mockResolvedValueOnce(envelope(streamTicket));
    act(() => window.dispatchEvent(new Event('focus')));
    await advance(0);
    expect(textInOrder()).toEqual(rows);
    // 이미 받은 전송은 같은 내용을 다시 적어도 끊긴 전송으로 안내하지 않는다.
    expect(container.textContent).not.toContain(labels.sendInterrupted);

    request
      .mockResolvedValueOnce(envelope(conversation('RESOLVED')))
      .mockResolvedValueOnce(envelope(conversation('RESOLVED')))
      .mockResolvedValueOnce(page(2));
    await click(labels.resolve);
    await advance(0);
    expect(container.textContent).toContain(labels.ended);
    expect(request.mock.calls.filter(([url]) => String(url).endsWith('/resolve'))).toHaveLength(1);
  });

  const asked = message(2, 'CUSTOMER', 'How do I wash this?');
  const answered = () =>
    envelope({ ...asked, faqAnswer: { id: '33', seq: 3, content: 'Hand wash cold.' } });
  const hasResolve = () =>
    [...container.querySelectorAll('button')].some((node) => node.textContent === labels.resolve);

  /** 자동 상담으로 바꾸고 배송 답변(seq 1 뒤)을 필요할 때만 더한다 */
  async function openAutomated(...replies: ReturnType<typeof message>[]) {
    const socket = await open();
    request
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(1 + replies.length, replies));
    act(() => socket.frame('snapshot'));
    await advance(100);
    return socket;
  }

  /** 응답을 기다리는 전송을 창 이탈로 끊고 돌아온다 */
  async function interruptSend(status: string, stored = false) {
    const submission = pendingResponse();
    request.mockReturnValueOnce(submission.promise);
    setDraft(asked.content);
    await click(labels.send);
    const sent = request.mock.calls.at(-1)?.[1];
    act(() => window.dispatchEvent(new Event('blur')));
    expect(container.textContent).not.toContain(labels.sendInterrupted);
    request
      .mockResolvedValueOnce(envelope(conversation(status)))
      .mockResolvedValueOnce(stored ? page(2, [asked]) : page(1))
      .mockResolvedValueOnce(envelope(streamTicket));
    act(() => window.dispatchEvent(new Event('focus')));
    await advance(0);
    await act(async () => submission.resolve(answered()));
    expect(container.textContent).not.toContain('Hand wash cold.');
    return sent;
  }

  it('전송 응답을 기다리다 창을 벗어나면 안내하고 다시 보내기로 자동 답변을 이어서 받는다', async () => {
    await openAutomated();
    const sent = await interruptSend('AI_ACTIVE', true);
    const messagePosts = () =>
      request.mock.calls.filter(
        ([url, init]) => init?.method === 'POST' && String(url).endsWith('/messages'),
      );
    expect(messagePosts()).toHaveLength(1);
    expect(textInOrder()).toEqual(['YouOld', 'YouHow do I wash this?']);
    const notices = () =>
      [...container.querySelectorAll('[role="status"]')].filter(
        (node) => node.textContent === labels.sendInterrupted,
      );
    expect(notices()).toHaveLength(1);
    setDraft('Another question');
    expect(notices()).toHaveLength(0);
    setDraft(asked.content);
    expect(notices()).toHaveLength(1);

    request
      .mockResolvedValueOnce(answered())
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(2));
    await click(labels.send);
    await advance(0);
    expect(messagePosts()).toHaveLength(2);
    const retry = messagePosts()[1]?.[1];
    expect(retry?.body).toBe(sent?.body);
    expect(new Headers(retry?.headers).get('idempotency-key')).toBe(
      new Headers(sent?.headers).get('idempotency-key'),
    );
    expect(notices()).toHaveLength(0);
    expect(textInOrder()).toEqual([
      'YouOld',
      'YouHow do I wash this?',
      'Automated replyHand wash cold.',
    ]);
    expect(button(labels.resolve).disabled).toBe(false);
  });

  it.each(['종료', '닫기'])('끊긴 전송 안내는 %s 뒤에 남지 않는다', async (clearing) => {
    await openAutomated();
    await interruptSend(clearing === '종료' ? 'RESOLVED' : 'AI_ACTIVE');
    if (clearing === '종료') {
      expect(container.textContent).toContain(labels.ended);
    } else {
      expect(container.textContent).toContain(labels.sendInterrupted);
      await click(labels.close);
      request
        .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
        .mockResolvedValueOnce(page(1, [message(1, 'CUSTOMER', 'Old')]))
        .mockResolvedValueOnce(envelope(streamTicket));
      await click(labels.title);
      expect(textInOrder()).toEqual(['YouOld']);
    }
    expect(container.textContent).not.toContain(labels.sendInterrupted);
  });

  it('조회가 뒤 순번을 먼저 읽어도 늦은 전송 응답을 제자리에 넣고 커서를 되돌리지 않는다', async () => {
    const socket = await openAutomated();
    const submission = pendingResponse();
    request.mockReturnValueOnce(submission.promise);
    setDraft(asked.content);
    await click(labels.send);
    request
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(4, [asked, message(4, 'CUSTOMER', 'From another tab')]));
    act(() => socket.frame('message.created'));
    await advance(100);

    request
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(4));
    await act(async () => submission.resolve(answered()));
    await advance(0);
    expect(textInOrder()).toEqual([
      'YouOld',
      'YouHow do I wash this?',
      'Automated replyHand wash cold.',
      'YouFrom another tab',
    ]);
    expect(request.mock.calls.at(-1)?.[0]).toBe(`${path}/123/messages?cursor=4`);
    expect(hasResolve()).toBe(false);
  });

  const reply = { ...message(2, 'AI', 'In transit.'), id: '22' };

  it('해결 요청 중 조회가 이전 상태로 끝나도 최종 종료를 보인다', async () => {
    const socket = await openAutomated(reply);
    const resolution = pendingResponse();
    request
      .mockReturnValueOnce(resolution.promise)
      .mockResolvedValueOnce(envelope(conversation('AI_ACTIVE')))
      .mockResolvedValueOnce(page(2));
    await click(labels.resolve);
    act(() => socket.frame('snapshot'));
    await advance(100);
    expect(container.textContent).not.toContain(labels.ended);

    request
      .mockResolvedValueOnce(envelope(conversation('RESOLVED')))
      .mockResolvedValueOnce(page(2));
    await act(async () => resolution.resolve(envelope(conversation('RESOLVED'))));
    await advance(0);
    expect(container.querySelector('[role="status"]')?.textContent).toBe(labels.ended);
    expect(hasResolve()).toBe(false);
    expect(button(labels.startNew).disabled).toBe(false);
  });

  it.each([
    { failure: '응답 유실', first: '실패', alert: undefined },
    { failure: '응답 유실', first: '조회', alert: undefined },
    { failure: '429', first: '실패', alert: labels.rateLimited },
  ])(
    '해결 확인 $failure 뒤 종료를 확인하면 재시도 안내만 지운다 ($first 먼저)',
    async ({ failure, first, alert }) => {
      const socket = await openAutomated(reply);
      const resolution = pendingResponse();
      const lose = () =>
        act(async () => resolution.resolve(envelope(null, failure === '429' ? 429 : 503)));
      const read = async () => {
        request
          .mockResolvedValueOnce(envelope(conversation('RESOLVED')))
          .mockResolvedValueOnce(page(2));
        act(() => socket.frame('conversation.status.changed'));
        await advance(100);
      };
      request.mockReturnValueOnce(resolution.promise);
      await click(labels.resolve);
      if (first === '실패') {
        await lose();
        expect(container.querySelector('[role="alert"]')?.textContent).toBe(
          alert ?? labels.tryAgain,
        );
        await read();
      } else {
        await read();
        await lose();
      }
      expect(container.querySelector('[role="status"]')?.textContent).toBe(labels.ended);
      expect(container.querySelector('[role="alert"]')?.textContent).toBe(alert);
    },
  );

  it('탭 복귀의 일시 실패와 자동·수동 재시도 진행을 같은 상태 영역에 알린다', async () => {
    const socket = await open();
    container.querySelector('textarea')?.focus();
    act(() => window.dispatchEvent(new Event('blur')));
    const status = [...container.querySelectorAll('[role="status"]')].find(
      (node) => node.textContent === labels.resume.paused,
    );
    expect(status).toBeDefined();
    expect(document.activeElement).toBe(button(labels.close));

    const firstRead = pendingResponse();
    request.mockReturnValueOnce(firstRead.promise).mockResolvedValueOnce(page(1));
    act(() => window.dispatchEvent(new Event('focus')));
    await advance(0);
    act(() => socket.frame('snapshot'));
    expect(status?.textContent).toBe(labels.resume.checking);
    expect(container.textContent).not.toContain(labels.reconnecting);
    expect(container.querySelector('textarea')).toBeNull();
    expect(textInOrder()).toEqual([]);
    expect(ticketUrls()).toHaveLength(1);

    await act(async () => firstRead.resolve(envelope(null, 503)));
    expect(status?.textContent).toBe(labels.resume.failed);
    expect(button(labels.retry).disabled).toBe(false);

    const automaticRead = pendingResponse();
    const limited = envelope(null, 429, 'TOO_MANY_REQUESTS');
    limited.headers.set('Retry-After', '5');
    request.mockReturnValueOnce(automaticRead.promise).mockResolvedValueOnce(page(1));
    await advance(2000);
    expect(status?.textContent).toBe(labels.resume.checking);
    await act(async () => automaticRead.resolve(limited));
    expect(status?.textContent).toBe(labels.resume.failed);

    const retry = button(labels.retry);
    retry.focus();
    await act(async () => {
      retry.click();
      retry.click();
    });
    await advance(4999);
    expect(request).toHaveBeenCalledTimes(7);
    expect(textInOrder()).toEqual([]);
    expect(ticketUrls()).toHaveLength(1);

    const retryRead = pendingResponse();
    request
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockReturnValueOnce(retryRead.promise)
      .mockResolvedValueOnce(envelope(streamTicket));
    await advance(1);
    expect(status?.textContent).toBe(labels.resume.checking);
    expect(document.activeElement).toBe(button(labels.close));
    expect(retry.isConnected).toBe(false);
    expect(textInOrder()).toEqual([]);

    await act(async () => retryRead.resolve(page(2, [message(2, 'AGENT', 'Restored reply')])));
    expect(status?.textContent).toBe(labels.resume.restored);
    expect(textInOrder()).toEqual(['YouOld', 'Support agentRestored reply']);
    expect(document.activeElement).toBe(button(labels.close));
    expect(container.textContent).toContain(labels.reconnecting);
    expect(ticketUrls()).toHaveLength(2);
    await advance(1000);
    expect(request).toHaveBeenCalledTimes(10);

    const snapshotRead = pendingResponse();
    request
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockReturnValueOnce(snapshotRead.promise);
    act(() => sockets[1]?.frame('snapshot'));
    await advance(100);
    expect(container.textContent).toContain(labels.reconnecting);
    await act(async () => snapshotRead.resolve(page(2)));
    expect(container.textContent).not.toContain(labels.reconnecting);
    expect(status?.textContent).toBe(labels.resume.restored);
  });

  it('일반 새로고침은 진행 중 클릭을 후속 조회 한 번으로 합치고 새 소켓의 스냅숏을 확인한다', async () => {
    vi.spyOn(Math, 'random').mockReturnValue(0);
    const socket = await open();
    const inFlight = pendingResponse();
    request
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockReturnValueOnce(inFlight.promise);
    await click(labels.refresh);
    await advance(0);
    await click(labels.refresh);
    await click(labels.refresh);
    request
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(page(2, [message(2, 'AGENT', 'Reply after the first refresh')]));
    await act(async () => inFlight.resolve(page(1)));
    await advance(100);
    expect(request).toHaveBeenCalledTimes(7);
    expect(textInOrder().at(-1)).toBe('Support agentReply after the first refresh');

    const oldRead = pendingResponse();
    const newRead = pendingResponse();
    request
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockReturnValueOnce(oldRead.promise)
      .mockResolvedValueOnce(envelope(streamTicket))
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockReturnValueOnce(newRead.promise);
    act(() => socket.frame('snapshot'));
    await advance(100);
    act(() => socket.onclose?.({ code: 1006 }));
    await advance(1000);
    act(() => sockets[1]?.frame('snapshot'));
    await act(async () => oldRead.resolve(page(2)));
    expect(container.textContent).toContain(labels.reconnecting);
    await advance(100);
    expect(request).toHaveBeenCalledTimes(12);
    expect(container.textContent).toContain(labels.reconnecting);
    await act(async () => newRead.resolve(page(2)));
    expect(container.textContent).not.toContain(labels.reconnecting);
  });

  it('자동 재시도가 끝난 뒤 다시 시도로 소유권 검증을 시작할 수 있다', async () => {
    await open();
    act(() => window.dispatchEvent(new Event('blur')));
    act(() => window.dispatchEvent(new Event('focus')));
    for (const delay of [0, 2000, 4000, 8000, 16_000]) {
      request.mockResolvedValueOnce(envelope(null, 503)).mockResolvedValueOnce(page(1));
      await advance(delay);
    }
    await advance(32_000);
    expect(request).toHaveBeenCalledTimes(13);
    expect(textInOrder()).toEqual([]);

    const read = pendingResponse();
    request
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockReturnValueOnce(read.promise)
      .mockResolvedValueOnce(envelope(streamTicket));
    const retry = button(labels.retry);
    await act(async () => {
      retry.click();
      await vi.advanceTimersByTimeAsync(0);
      expect(request).toHaveBeenCalledTimes(15);
      expect(retry.isConnected).toBe(true);
      retry.click();
    });
    expect(container.textContent).toContain(labels.resume.checking);
    await act(async () => read.resolve(page(1)));
    expect(container.textContent).toContain(labels.resume.restored);
    expect(textInOrder()).toEqual(['YouOld']);
    await advance(100);
    expect(request).toHaveBeenCalledTimes(16);
  });

  it.each(['ko', 'en'] as const)(
    '%s 티켓 장애에는 커서로 폴링하고 소켓 재구독 뒤 순서와 중복 방지를 유지한다',
    async (locale) => {
      vi.spyOn(Math, 'random').mockReturnValue(0);
      const copy = getDictionary(locale).support;
      const cursors: number[] = [];
      const history = [message(1, 'CUSTOMER', 'Question')];
      let ticketAvailable = false;
      let status = 'WAITING_AGENT';
      request.mockImplementation(async (input) => {
        const url = new URL(String(input), 'https://store.example.test');
        if (url.pathname.endsWith('/stream-tickets')) {
          if (ticketAvailable) return envelope(streamTicket);
          return locale === 'ko'
            ? envelope(null, 503)
            : new Response('Gateway unavailable', { status: 502 });
        }
        if (url.pathname.endsWith('/messages')) {
          const cursor = Number(url.searchParams.get('cursor'));
          cursors.push(cursor);
          return page(
            history.length,
            history.filter(({ seq }) => seq > cursor),
          );
        }
        return envelope(conversation(status));
      });

      render(true, locale, true);
      await click(copy.title);
      const handoffNotice = container.querySelector('[role="status"]');
      expect(handoffNotice?.textContent).toBe(copy.waiting);
      status = 'HUMAN_ACTIVE';
      history.push(message(2, 'AGENT', 'Reply during ticket outage'));
      await advance(4999);
      expect(cursors).toEqual([0]);
      await advance(2);
      expect(cursors).toEqual([0, 1]);
      expect(container.textContent).toContain(copy.realtimePolling);
      expect(handoffNotice?.textContent).toBe(copy.connected);
      expect(textInOrder()).toEqual([
        copy.customer + 'Question',
        copy.agent + 'Reply during ticket outage',
      ]);

      ticketAvailable = true;
      history.push(message(3, 'AGENT', 'Reply before reconnect'));
      await advance(1999);
      const socket = sockets[0]!;
      act(() => socket.onopen?.());
      expect(socket.sent).toEqual([{ type: 'subscribe', afterSeq: 2 }]);
      act(() => {
        socket.frame('snapshot', { messages: history.slice(1) });
        socket.frame('message.created', { message: history[2] });
      });
      await advance(100);
      expect(cursors).toEqual([0, 1, 2]);
      expect(handoffNotice?.textContent).toBe(copy.connected);
      expect(textInOrder()).toEqual([
        copy.customer + 'Question',
        copy.agent + 'Reply during ticket outage',
        copy.agent + 'Reply before reconnect',
      ]);
      expect(container.textContent).not.toContain(copy.realtimePolling);
      await advance(5000);
      expect(cursors).toEqual([0, 1, 2]);
    },
  );

  it('폴링 중에는 티켓 재시도 한도를 지키고 상담 소유권을 잃으면 폴링을 중단한다', async () => {
    vi.spyOn(Math, 'random').mockReturnValue(0);
    let loseAccess = false;
    request.mockImplementation(async (input) => {
      const url = String(input);
      if (url.endsWith('/stream-tickets')) return envelope(null, 503);
      if (url.includes('/messages?')) return page(0);
      return loseAccess
        ? envelope(null, 404, 'SUPPORT_010')
        : envelope(conversation('WAITING_AGENT'));
    });

    render(true, 'en', true);
    await click(labels.title);
    await advance(25_001);
    expect(ticketUrls()).toHaveLength(5);
    expect(container.textContent).toContain(labels.realtimePolling);
    loseAccess = true;
    await advance(5000);
    expect(container.textContent).toContain(labels.noAccess);
    const calls = request.mock.calls.length;
    await advance(10_000);
    expect(request).toHaveBeenCalledTimes(calls);
  });

  it('티켓 제한 중에도 읽기는 폴링하고 정책이 반복 거절하면 수동 조회만 남긴다', async () => {
    vi.spyOn(Math, 'random').mockReturnValue(0);
    const limited = envelope(null, 429, 'TOO_MANY_REQUESTS');
    limited.headers.set('Retry-After', '9');
    request
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(page(0))
      .mockResolvedValueOnce(limited)
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockResolvedValueOnce(page(1, [message(1, 'AGENT', 'Reply while ticket is limited')]))
      .mockResolvedValueOnce(envelope(streamTicket))
      .mockResolvedValueOnce(envelope({ ...streamTicket, ticket: 'C'.repeat(43) }));
    render(true, 'en', true);
    await click(labels.title);
    await advance(5001);
    expect(textInOrder()).toEqual(['Support agentReply while ticket is limited']);
    await advance(3998);
    expect(ticketUrls()).toHaveLength(1);
    await advance(1);
    expect(ticketUrls()).toHaveLength(2);
    act(() => sockets[0]?.onclose?.({ code: 1008 }));
    await advance(2000);
    expect(ticketUrls()).toHaveLength(3);
    act(() => sockets[1]?.onclose?.({ code: 1008 }));
    const calls = request.mock.calls.length;
    await advance(60_000);
    expect(request).toHaveBeenCalledTimes(calls);
    expect(container.textContent).toContain(labels.realtimeUnavailable);

    request
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockResolvedValueOnce(page(2, [message(2, 'AGENT', 'Manual reply')]));
    await click(labels.refresh);
    await advance(0);
    expect(textInOrder()).toEqual([
      'Support agentReply while ticket is limited',
      'Support agentManual reply',
    ]);
  });

  it('티켓 요청 응답이 오지 않으면 중단하고 새 티켓을 요청한다', async () => {
    vi.spyOn(Math, 'random').mockReturnValue(0);
    request
      .mockResolvedValueOnce(envelope(conversation('WAITING_AGENT')))
      .mockResolvedValueOnce(page(0))
      .mockImplementationOnce(
        (_url, init) =>
          new Promise((_resolve, reject) => {
            init?.signal?.addEventListener('abort', () => reject(init.signal?.reason), {
              once: true,
            });
          }),
      )
      .mockResolvedValueOnce(envelope(streamTicket));
    render(true, 'en', true);
    await click(labels.title);
    const first = ticketUrls()[0]?.[1]?.signal;
    await advance(15_000);
    expect(first?.aborted).toBe(true);
    expect(sockets).toHaveLength(0);
    await advance(1000);
    expect(ticketUrls()).toHaveLength(2);
    expect(sockets).toHaveLength(1);
  });

  it('재접속 한도를 넘겼어도 온라인으로 돌아오면 현 세션 확인 후 새 티켓으로 연결한다', async () => {
    vi.spyOn(Math, 'random').mockReturnValue(0);
    let socket = await open();
    for (const delay of [1000, 2000, 4000, 8000]) {
      request.mockResolvedValueOnce(envelope(streamTicket));
      act(() => socket.onclose?.({ code: 1006 }));
      await advance(delay);
      socket = sockets.at(-1)!;
    }
    act(() => socket.onclose?.({ code: 1006 }));
    expect(ticketUrls()).toHaveLength(5);
    expect(container.textContent).toContain(labels.realtimeUnavailable);

    request
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockResolvedValueOnce(page(2, [message(2, 'AGENT', 'Recovered reply')]))
      .mockResolvedValueOnce(envelope({ ...streamTicket, ticket: 'D'.repeat(43) }));
    act(() => window.dispatchEvent(new Event('online')));
    await advance(0);
    expect(ticketUrls()).toHaveLength(6);
    const recovered = sockets.at(-1)!;
    act(() => recovered.onopen?.());
    expect(recovered.sent).toEqual([{ type: 'subscribe', afterSeq: 2 }]);
    expect(textInOrder()).toEqual(['YouOld', 'Support agentRecovered reply']);
  });

  it('조회 중 한 요청이 제한되면 나머지를 중단하고 알림 폭주에도 Retry-After를 지킨다', async () => {
    vi.spyOn(Math, 'random').mockReturnValue(0);
    const socket = await open();
    const limited = envelope(null, 429, 'TOO_MANY_REQUESTS');
    limited.headers.set('Retry-After', '5');
    request.mockResolvedValueOnce(limited).mockImplementationOnce(
      (_url, init) =>
        new Promise((_resolve, reject) => {
          init?.signal?.addEventListener('abort', () => reject(init.signal?.reason), {
            once: true,
          });
        }),
    );
    button(labels.refresh).focus();
    act(() => socket.frame('snapshot'));
    await advance(100);
    expect(button(labels.refresh).disabled).toBe(true);
    expect(document.activeElement).toBe(button(labels.close));
    const sibling = request.mock.calls.at(-1)?.[1]?.signal;
    expect(sibling?.aborted).toBe(true);
    expect(container.textContent).toContain(labels.realtimeUnavailable);
    request.mockResolvedValueOnce(envelope(streamTicket));
    act(() => socket.onclose?.({ code: 1006 }));
    expect(container.textContent).toContain(labels.realtimeUnavailable);
    await advance(1000);
    act(() => {
      sockets[1]?.frame('snapshot');
      sockets[1]?.frame('message.created');
      sockets[1]?.frame('conversation.status.changed');
    });
    await advance(3999);
    expect(request).toHaveBeenCalledTimes(6);
    expect(container.textContent).toContain(labels.realtimeUnavailable);
    request
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockResolvedValueOnce(page(1));
    await advance(1);
    expect(request).toHaveBeenCalledTimes(8);
    expect(container.textContent).not.toContain(labels.realtimeUnavailable);
  });

  it('조회 재시도 소진 뒤 소켓이 돌아와도 수동 조회 성공까지 실패를 표시한다', async () => {
    vi.spyOn(Math, 'random').mockReturnValue(0);
    const socket = await open();
    act(() => socket.frame('snapshot'));
    for (const delay of [100, 2000, 4000, 8000, 16_000]) {
      request.mockResolvedValueOnce(envelope(null, 503)).mockResolvedValueOnce(page(1));
      await advance(delay);
    }
    expect(request).toHaveBeenCalledTimes(13);
    expect(container.textContent).toContain(labels.realtimeUnavailable);

    request.mockResolvedValueOnce(envelope(streamTicket));
    act(() => socket.onclose?.({ code: 1006 }));
    await advance(1000);
    act(() => sockets[1]?.frame('snapshot'));
    await advance(31_000);
    expect(request).toHaveBeenCalledTimes(14);
    expect(container.textContent).toContain(labels.realtimeUnavailable);

    const read = pendingResponse();
    request
      .mockResolvedValueOnce(envelope(conversation('HUMAN_ACTIVE')))
      .mockReturnValueOnce(read.promise);
    await click(labels.refresh);
    await advance(0);
    expect(request).toHaveBeenCalledTimes(16);
    expect(container.textContent).toContain(labels.realtimeUnavailable);
    await act(async () => read.resolve(page(2, [message(2, 'AGENT', 'Manual recovery')])));
    expect(container.textContent).not.toContain(labels.realtimeUnavailable);
    expect(textInOrder()).toEqual(['YouOld', 'Support agentManual recovery']);
  });

  it('다른 창의 계정 변경 시작으로 이전 상담을 닫고 완료 신호가 유실돼도 새 진입을 허용한다', async () => {
    const channels: EventTarget[] = [];
    vi.stubGlobal(
      'BroadcastChannel',
      class extends EventTarget {
        constructor() {
          super();
          channels.push(this);
        }
        close() {}
        postMessage() {}
      },
    );
    const socket = await open();
    act(() => channels[0]?.dispatchEvent(new MessageEvent('message', { data: 'changing' })));
    expect(socket.close).toHaveBeenCalledTimes(1);
    expect(textInOrder()).toEqual([]);
    expect(container.querySelector('dialog')).toBeNull();
    await advance(29_999);
    expect(container.querySelector('dialog')).toBeNull();
    expect(ticketUrls()).toHaveLength(1);
    expect(router.refresh).not.toHaveBeenCalled();
    await advance(1);
    expect(router.refresh).toHaveBeenCalledTimes(1);
    expect(container.querySelector('dialog')?.open).toBe(false);
    request
      .mockResolvedValueOnce(envelope({ ...conversation('HUMAN_ACTIVE'), id: '456' }))
      .mockResolvedValueOnce(page(0))
      .mockResolvedValueOnce(envelope(streamTicket));
    render(true, 'en', true);
    await click(labels.title);
    expect(String(ticketUrls().at(-1)?.[0])).toContain('/456/stream-tickets');
    expect(textInOrder()).toEqual([]);
  });

  it('로그인 상태가 유지된 계정 교체와 로그아웃에서 늦은 티켓·소켓을 폐기한다', async () => {
    const socket = await open();
    act(() => announceSessionChange());
    expect(router.refresh).toHaveBeenCalledTimes(1);
    expect(socket.close).toHaveBeenCalledTimes(1);
    expect(textInOrder()).toEqual([]);

    let resolveTicket: (response: Response) => void = () => {};
    request
      .mockResolvedValueOnce(envelope({ ...conversation('HUMAN_ACTIVE'), id: '456' }))
      .mockResolvedValueOnce(page(1, [message(1, 'CUSTOMER', 'New account')]))
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveTicket = resolve;
          }),
      );
    render(true, 'en', true);
    await click(labels.title);
    expect(textInOrder()).toEqual(['YouNew account']);
    const pending = ticketUrls().at(-1)?.[1]?.signal;
    act(() => announceSessionChange('changing'));
    expect(container.querySelector('dialog')).toBeNull();
    expect(textInOrder()).toEqual([]);
    expect(pending?.aborted).toBe(true);
    await act(async () => resolveTicket(envelope(streamTicket)));
    expect(sockets).toHaveLength(1);
    act(() => announceSessionChange());
    expect(container.querySelector('dialog')?.open).toBe(false);
    render(false, 'en', true);
    act(() => announceSessionChange());
    expect(container.querySelector('dialog')).toBeNull();
  });
});

describe('supportStreamUrl', () => {
  it('현재 출처의 고정 WSS 경로와 계약상 티켓 쿼리만 사용한다', () => {
    const url = new URL(supportStreamUrl('https://shop.example', streamTicket));
    expect(url.origin).toBe('wss://shop.example');
    expect(url.pathname).toBe('/ws/v1/support');
    expect([...url.searchParams]).toEqual([['ticket', streamTicket.ticket]]);
    expect(() =>
      supportStreamUrl('https://shop.example', { ...streamTicket, path: '//external.example' }),
    ).toThrow();
    expect(() =>
      supportStreamUrl('https://shop.example', { ...streamTicket, ticket: 'exposed#extra' }),
    ).toThrow();
    expect(() =>
      supportStreamUrl('https://shop.example', { ...streamTicket, expiresInSeconds: 0 }),
    ).toThrow();
    expect(() => supportStreamUrl('http://shop.example', streamTicket)).toThrow();
  });
});
