// @vitest-environment jsdom
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { SessionProvider } from '@/components/auth/SessionProvider';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { getDictionary } from '@/lib/i18n/dictionaries';
import { ensureSupportGuestSession } from '@/lib/support';
import { SupportEntry } from './SupportEntry';
import { SupportWidget } from './SupportWidget';

// 비회원 상담 화면(#223). 회원과 같은 동작은 SupportWidget.test.tsx 가 본다

const router = vi.hoisted(() => ({ refresh: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => router }));
vi.mock('next/link', () => ({
  default: ({
    href,
    children,
    onNavigate,
  }: {
    href: string;
    children: ReactNode;
    onNavigate?: () => void;
  }) => (
    <a
      href={href}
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

const conversations = '/api/v1/support/conversations';
const detail = `${conversations}/123`;
const ensure = 'POST /api/v1/support/guest-sessions';
const clear = 'DELETE /api/v1/support/guest-sessions';
const open = `POST ${conversations}`;
const readDetail = `GET ${detail}`;
const readMessages = (cursor: number) => `GET ${detail}/messages?cursor=${cursor}`;
const send = `POST ${detail}/messages`;
const ticket = `POST ${detail}/stream-tickets`;

const labels = getDictionary('en').support;
const request = vi.fn<typeof fetch>();
const channels: FakeChannel[] = [];
let container: HTMLDivElement;
let root: Root;

class FakeChannel extends EventTarget {
  close = vi.fn();
  postMessage = vi.fn();
  constructor() {
    super();
    channels.push(this);
  }
}

function envelope(body: unknown, status = 200, code: string | null = null, retryAfter?: string) {
  return Response.json(
    {
      dataHeader: {
        success: status === 200,
        resultCode: code,
        resultMessage: null,
        fieldErrors: null,
      },
      dataBody: body,
    },
    { status, ...(retryAfter && { headers: { 'retry-after': retryAfter } }) },
  );
}

const conversation = (status: string, id = '123') => envelope({ id, status });
const page = (...contents: string[]) =>
  envelope({
    messages: contents.map((content, index) => ({
      seq: index + 1,
      authorType: 'CUSTOMER',
      content,
    })),
    hasNext: false,
    nextCursor: contents.length,
    lastSeq: contents.length,
  });
const caughtUp = (cursor: number) =>
  envelope({ messages: [], hasNext: false, nextCursor: cursor, lastSeq: cursor });
const expired = () => envelope(null, 401, 'GUEST_SESSION_001');
const busy = () => envelope(null, 409, 'GUEST_SESSION_004');

/** 요청 순서대로 응답한다. 더 오면 실패시켜 자동 반복을 드러낸다 */
function respond(...responses: (Response | Promise<Response>)[]) {
  for (const response of responses) request.mockImplementationOnce(async () => response);
}

function calls() {
  return request.mock.calls.map(([url, init]) => `${init?.method ?? 'GET'} ${String(url)}`);
}

function render({
  signedIn = false,
  supportGuest = true,
  locale = 'en' as 'ko' | 'en',
  realtime = false,
} = {}) {
  act(() =>
    root.render(
      <LocaleProvider
        locale={locale}
        prefix={locale === 'en' ? '/en' : ''}
        dict={getDictionary(locale)}
      >
        <SessionProvider signedIn={signedIn} supportGuest={supportGuest}>
          <SupportWidget realtime={realtime} />
          <SupportEntry returnPath="/customer-care" contactId="contact" />
        </SessionProvider>
      </LocaleProvider>,
    ),
  );
  const dialog = container.querySelector('dialog');
  if (dialog) {
    dialog.showModal = () => {
      dialog.open = true;
    };
    dialog.close = () => {
      dialog.open = false;
      dialog.dispatchEvent(new Event('close'));
    };
  }
}

const buttons = () => [...container.querySelectorAll('button')].map((node) => node.textContent);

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

async function advance(ms: number) {
  await act(async () => vi.advanceTimersByTimeAsync(ms));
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

const alertText = () => container.querySelector('[role="alert"]')?.textContent;
const history = () => [...container.querySelectorAll('li')].map((node) => node.textContent);

async function openGuest(status = 'AI_ACTIVE', ...contents: string[]) {
  respond(envelope(null), conversation(status), page(...contents));
  render();
  await click(labels.title);
}

beforeEach(() => {
  router.refresh.mockReset();
  request.mockReset();
  request.mockImplementation(async (url) => {
    throw new Error(`Unexpected request: ${String(url)}`);
  });
  channels.length = 0;
  vi.stubGlobal('fetch', request);
  vi.stubGlobal('BroadcastChannel', FakeChannel);
  window.history.replaceState(null, '', '/en/products/linen?color=navy');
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

describe('비회원 상담 진입', () => {
  it('플래그가 꺼져 있으면 비로그인에 위젯이 없고 로그인 링크만 있다', () => {
    render({ supportGuest: false });
    expect(container.querySelector('dialog')).toBeNull();
    expect(buttons()).toEqual([]);
    expect(container.querySelector('a')?.textContent).toBe(
      getDictionary('en').customerCare.signInForSupport,
    );
    expect(request).not.toHaveBeenCalled();
  });

  it.each(['ko', 'en'] as const)(
    '%s 자격을 준비한 뒤 상담을 열고 로그인이 필요한 것은 숨긴다',
    async (locale) => {
      const copy = getDictionary(locale);
      const { support } = copy;
      if (locale === 'ko') window.history.replaceState(null, '', '/products/linen');
      respond(envelope(null), conversation('AI_ACTIVE'), page('First'));
      render({ locale });
      expect(request).not.toHaveBeenCalled();
      await click(copy.customerCare.openSupport);

      expect(calls()).toEqual([ensure, open, readMessages(0)]);
      expect(request.mock.calls[0]?.[1]?.body).toBeUndefined();
      expect(history()).toEqual([`${support.customer}First`]);
      for (const hidden of [
        support.requestAgent,
        support.delivery,
        support.order.label,
        support.signInAgain,
      ]) {
        expect(buttons()).not.toContain(hidden);
      }
      expect(container.innerHTML).not.toContain('/mypage/orders');
      expect(container.textContent).not.toContain(support.deliveryGuide);
      expect(buttons()).toEqual(
        expect.arrayContaining([support.size.label, support.exchange.label, support.clearGuest]),
      );

      expect(container.textContent).toContain(support.guestSignIn);
      const signIn = container.querySelector('dialog a');
      expect(signIn?.textContent).toBe(support.signIn);
      expect(signIn?.getAttribute('href')).toBe(
        `${locale === 'en' ? '/en' : ''}/login?next=%2Fproducts%2Flinen`,
      );
      const input = container.querySelector('textarea');
      expect(document.getElementById(input?.getAttribute('aria-describedby') ?? '')).toHaveProperty(
        'textContent',
        support.guestPrivacy,
      );

      // 로그인 화면 위에 상담 창이 남지 않는다
      await act(async () => (signIn as HTMLAnchorElement).click());
      expect(container.querySelector('dialog')?.open).toBe(false);
    },
  );

  it('대기 상태면 연결 요청 취소는 비회원에게도 보인다', async () => {
    await openGuest('WAITING_AGENT');
    expect(buttons()).toContain(labels.cancelRequest);
  });

  it('회원은 비회원 플래그가 켜져 있어도 자격을 발급하지 않고 401 이면 다시 로그인한다', async () => {
    respond(envelope(null, 401, 'AUTH_001'));
    render({ signedIn: true });
    await click(labels.title);
    expect(calls()).toEqual([open]);
    expect(alertText()).toBe(labels.signInAgain);
    expect(buttons()).not.toContain(labels.retry);
    expect(container.querySelector('dialog a')?.getAttribute('href')).toBe('/en/login');
  });
});

describe('비회원 자격', () => {
  it('만료된 자격은 한 번 다시 발급해 연다', async () => {
    respond(envelope(null), expired(), envelope(null), conversation('AI_ACTIVE'), page('New'));
    render();
    await click(labels.title);
    expect(calls()).toEqual([ensure, open, ensure, open, readMessages(0)]);
    expect(alertText()).toBeUndefined();
    expect(history()).toEqual(['YouNew']);
  });

  it('다시 발급해도 거절되면 멈추고 고객이 다시 시도할 때만 이어 간다', async () => {
    respond(envelope(null), expired(), envelope(null), expired());
    render();
    await click(labels.title);
    expect(calls()).toEqual([ensure, open, ensure, open]);
    expect(alertText()).toBe(labels.guestEnded);
    expect(container.textContent).not.toContain(labels.signInAgain);

    respond(envelope(null), conversation('AI_ACTIVE'), page());
    await click(labels.retry);
    expect(calls().slice(4)).toEqual([ensure, open, readMessages(0)]);
    expect(alertText()).toBeUndefined();
    expect(document.activeElement).toBe(button(labels.close));
  });

  it('대화 중 401 은 이력과 초안을 지우고 자동으로 다시 열지 않는다', async () => {
    await openGuest('AI_ACTIVE', 'Private');
    setDraft('Unsent');
    respond(expired());
    await click(labels.refresh);
    expect(calls().slice(3)).toEqual([readDetail]);
    expect(alertText()).toBe(labels.guestEnded);
    expect(history()).toEqual([]);

    respond(envelope(null), conversation('AI_ACTIVE', '456'), page());
    await click(labels.retry);
    expect(container.querySelector('textarea')?.value).toBe('');
  });

  it('발급이 403 이면 권한 오류 대신 세션을 다시 읽어 회원 상담으로 바꾼다', async () => {
    respond(envelope(null, 403, 'BFF_003'));
    render();
    await click(labels.title);
    expect(calls()).toEqual([ensure]);
    expect(router.refresh).toHaveBeenCalledTimes(1);
    expect(container.textContent).not.toContain(labels.noAccess);
    expect(container.querySelector('dialog')?.open).toBe(false);

    respond(conversation('AI_ACTIVE'), page('Member'));
    render({ signedIn: true });
    await click(labels.title);
    expect(calls().slice(1)).toEqual([open, readMessages(0)]);
    expect(buttons()).toContain(labels.requestAgent);
  });

  it('발급이 404 면 다시 시도 없이 로그인을 안내한다', async () => {
    respond(envelope(null, 404, 'BFF_001'));
    render();
    await click(labels.title);
    expect(calls()).toEqual([ensure]);
    expect(alertText()).toBe(labels.guestUnavailable);
    expect(buttons()).not.toContain(labels.retry);
    expect(container.querySelector('dialog a')?.getAttribute('href')).toBe(
      '/en/login?next=%2Fproducts%2Flinen',
    );
  });

  it('발급이 429 면 Retry-After 동안 다시 시도를 막는다', async () => {
    vi.useFakeTimers();
    respond(envelope(null, 429, 'GATEWAY_006', '5'));
    render();
    await click(labels.title);
    expect(alertText()).toBe(labels.rateLimited);
    await advance(4_999);
    expect(button(labels.retry).disabled).toBe(true);
    await advance(1);
    expect(button(labels.retry).disabled).toBe(false);
    expect(calls()).toEqual([ensure]);
  });

  it('발급이 503 이면 상담을 열지 않고 다시 시도할 수 있다', async () => {
    respond(envelope(null, 503, 'BFF_002'));
    render();
    await click(labels.title);
    expect(calls()).toEqual([ensure]);
    expect(alertText()).toBe(labels.tryAgain);
    expect(button(labels.retry).disabled).toBe(false);
  });

  it('잠금이 있는 브라우저에서는 탭들의 발급을 한 번에 하나씩 한다', async () => {
    let tail: Promise<unknown> = Promise.resolve();
    const lock = vi.fn((_name: string, _options: LockOptions, work: () => Promise<unknown>) => {
      const result = tail.then(work);
      tail = result.catch(() => {});
      return result;
    });
    vi.stubGlobal('navigator', { locks: { request: lock } });
    let finishFirst!: (response: Response) => void;
    respond(new Promise<Response>((resolve) => (finishFirst = resolve)), envelope(null));
    const { signal } = new AbortController();
    const first = ensureSupportGuestSession(signal);
    const second = ensureSupportGuestSession(signal);
    await Promise.resolve();
    expect(calls()).toEqual([ensure]);
    finishFirst(envelope(null));
    await Promise.all([first, second]);
    expect(calls()).toEqual([ensure, ensure]);
    expect(lock.mock.calls.map(([name, options]) => [name, options.signal])).toEqual([
      ['cf-support-guest-session', signal],
      ['cf-support-guest-session', signal],
    ]);
  });
});

describe('비회원 요청의 순서와 재시도', () => {
  it('상태를 읽은 뒤에 이력을 읽는다', async () => {
    await openGuest('AI_ACTIVE', 'First');
    let finishDetail!: (response: Response) => void;
    respond(new Promise<Response>((resolve) => (finishDetail = resolve)), caughtUp(1));
    await click(labels.refresh);
    expect(calls().slice(3)).toEqual([readDetail]);
    await act(async () => finishDetail(conversation('AI_ACTIVE')));
    expect(calls().slice(3)).toEqual([readDetail, readMessages(1)]);
    expect(alertText()).toBeUndefined();
  });

  it('겹친 요청으로 거절된 읽기는 잠시 뒤 한 번만 다시 읽는다', async () => {
    await openGuest('AI_ACTIVE', 'First');
    vi.useFakeTimers();
    respond(busy(), conversation('WAITING_AGENT'), caughtUp(1));
    await click(labels.refresh);
    await advance(249);
    expect(calls().slice(3)).toEqual([readDetail]);
    await advance(1);
    expect(calls().slice(3)).toEqual([readDetail, readDetail, readMessages(1)]);
    expect(container.textContent).toContain(labels.waiting);

    respond(busy(), busy());
    await click(labels.refresh);
    await advance(10_000);
    expect(calls().slice(6)).toEqual([readDetail, readDetail]);
    expect(alertText()).toBe(labels.tryAgain);
  });

  it('겹친 요청으로 거절된 메시지는 자동으로 다시 보내지 않고 같은 키를 남긴다', async () => {
    await openGuest('HUMAN_ACTIVE');
    vi.useFakeTimers();
    setDraft('Hello');
    respond(busy());
    await click(labels.send);
    await advance(10_000);
    expect(calls().slice(3)).toEqual([send]);
    expect(alertText()).toBe(labels.tryAgain);
    expect(container.querySelector('textarea')?.value).toBe('Hello');

    respond(
      envelope({ seq: 1, authorType: 'CUSTOMER', content: 'Hello' }),
      conversation('HUMAN_ACTIVE'),
      page('Hello'),
    );
    await click(labels.send);
    expect(calls().slice(3)).toEqual([send, send, readDetail, readMessages(0)]);
    const [first, second] = request.mock.calls.slice(3, 5).map(([, init]) => init);
    expect(new Headers(second?.headers).get('idempotency-key')).toBe(
      new Headers(first?.headers).get('idempotency-key'),
    );
    expect(second?.body).toBe(first?.body);
  });

  it('상담원 연결이 꺼졌다는 409 는 로그인 안내로 바꾸고 재시도 · 쿨다운을 걸지 않는다', async () => {
    await openGuest('WAITING_AGENT');
    respond(envelope(null, 409, 'SUPPORT_022'));
    await click(labels.cancelRequest);
    expect(alertText()).toBe(labels.agentSignIn);
    expect(calls()).toHaveLength(4);
    expect(buttons()).not.toContain(labels.retry);
    expect(button(labels.cancelRequest).disabled).toBe(false);
  });
});

describe('비회원 대화 비우기', () => {
  it('로그인 · 로그아웃하면 이력과 초안을 버린다', async () => {
    await openGuest('AI_ACTIVE', 'Guest message');
    setDraft('Guest draft');
    render({ signedIn: true });
    expect(container.textContent).not.toContain('Guest message');
    expect(container.querySelector('dialog')?.open).toBe(false);

    respond(conversation('AI_ACTIVE', '456'), page('Member message'));
    await click(labels.title);
    expect(calls().slice(3)).toEqual([open, `GET ${conversations}/456/messages?cursor=0`]);
    expect(history()).toEqual(['YouMember message']);
    expect(container.querySelector('textarea')?.value).toBe('');
    expect(buttons()).not.toContain(labels.clearGuest);

    render();
    expect(container.textContent).not.toContain('Member message');
    respond(envelope(null), conversation('AI_ACTIVE', '789'), page());
    await click(labels.title);
    expect(calls().at(-3)).toBe(ensure);
    expect(history()).toEqual([]);
  });

  it('이 기기에서 대화 지우기는 확인한 뒤 자격과 화면을 비우고 다른 탭에도 알린다', async () => {
    await openGuest('AI_ACTIVE', 'Private');
    setDraft('Unsent');
    const notice = [...container.querySelectorAll('p')].find(
      (node) => node.textContent === labels.clearGuestNotice,
    );
    expect(notice?.closest('[hidden]')).not.toBeNull();
    await click(labels.clearGuest);
    expect(button(labels.clearGuest).getAttribute('aria-expanded')).toBe('true');
    expect(notice?.closest('[hidden]')).toBeNull();
    expect(calls()).toHaveLength(3);

    respond(envelope(null));
    await click(labels.clearGuestConfirm);
    expect(calls().slice(3)).toEqual([clear]);
    expect(container.querySelector('dialog')?.open).toBe(false);
    expect(history()).toEqual([]);
    expect(channels[0]?.postMessage.mock.calls).toEqual([['changed']]);
    expect(router.refresh).not.toHaveBeenCalled();

    // 이어서 열면 새 자격의 새 대화다
    respond(envelope(null), conversation('AI_ACTIVE'), page());
    await click(labels.title);
    expect(calls().slice(4)).toEqual([ensure, open, readMessages(0)]);
    expect(container.querySelector('textarea')?.value).toBe('');
  });

  it.each(['AI_ACTIVE', 'RESOLVED'])(
    '%s 대화를 지우지 못하면 화면을 남기고 실패를 알린다',
    async (status) => {
      await openGuest(status, 'Private');
      await click(labels.clearGuest);
      respond(envelope(null, 503, 'BFF_002'));
      await click(labels.clearGuestConfirm);
      expect(alertText()).toBe(labels.tryAgain);
      expect(history()).toEqual(['YouPrivate']);
      expect(container.querySelector('dialog')?.open).toBe(true);
      expect(channels[0]?.postMessage).not.toHaveBeenCalled();
    },
  );
});

describe('비회원 실시간 연결', () => {
  const issued = () =>
    envelope({ ticket: 'A'.repeat(43), path: '/ws/v1/support', expiresInSeconds: 60 });
  const sockets: { onmessage?: (event: { data: string }) => void; close: () => void }[] = [];

  beforeEach(() => {
    sockets.length = 0;
    vi.useFakeTimers();
    vi.stubGlobal(
      'WebSocket',
      class {
        close = vi.fn();
        send = vi.fn();
        constructor() {
          sockets.push(this);
        }
      },
    );
    vi.spyOn(document, 'visibilityState', 'get').mockReturnValue('visible');
    vi.spyOn(document, 'hasFocus').mockReturnValue(true);
  });

  const never = () => new Promise<Response>(() => {});

  // 앞 자격으로 보낸 요청의 늦은 401 은 BFF 가 새로 심은 쿠키까지 지운다
  it.each(['티켓 요청', '이력 조회', '폴링 조회'])(
    '새 자격을 발급하기 전에 진행 중인 요청을 취소한다: %s',
    async (pending) => {
      respond(envelope(null), conversation('RESOLVED'), page('Old'));
      const failed = () => envelope(null, 503, 'BFF_002');
      if (pending === '티켓 요청') respond(never());
      else if (pending === '이력 조회') respond(issued(), conversation('RESOLVED'), never());
      else respond(failed(), failed(), failed(), conversation('RESOLVED'), never());
      vi.spyOn(Math, 'random').mockReturnValue(0);
      render({ realtime: true });
      await click(labels.title);
      if (pending === '이력 조회') {
        act(() => sockets[0]?.onmessage?.({ data: '{"type":"snapshot"}' }));
        await advance(100);
      }
      if (pending === '폴링 조회') await advance(5_100);
      expect(calls().at(-1)).toBe(pending === '티켓 요청' ? ticket : readMessages(1));
      const inFlight = request.mock.calls.at(-1)?.[1]?.signal;
      expect(inFlight?.aborted).toBe(false);

      let abortedBeforeIssue: boolean | undefined;
      request.mockImplementationOnce(async () => {
        abortedBeforeIssue = inFlight?.aborted;
        return envelope(null, 503, 'BFF_002');
      });
      await click(labels.startNew);
      expect(calls().at(-1)).toBe(ensure);
      expect(abortedBeforeIssue).toBe(true);

      // 끊은 연결은 폴링 · 재접속으로 되살아나지 않고, 남은 대화는 새로고침으로 확인한다
      const count = calls().length;
      await advance(60_000);
      expect(calls()).toHaveLength(count);
      expect(history()).toEqual(['YouOld']);
      expect(container.textContent).toContain(labels.realtimeUnavailable);
      respond(conversation('RESOLVED'), caughtUp(1));
      await click(labels.refresh);
      expect(calls().slice(count)).toEqual([readDetail, readMessages(1)]);
      expect(alertText()).toBeUndefined();
    },
  );

  it('겹친 요청으로 거절된 티켓은 기다렸다 다시 받고 그동안 조회로 확인한다', async () => {
    respond(envelope(null), conversation('AI_ACTIVE'), page(), busy(), issued());
    render({ realtime: true });
    await click(labels.title);
    expect(calls().slice(3)).toEqual([ticket]);
    expect(container.textContent).toContain(labels.realtimePolling);
    await advance(1_500);
    expect(calls().slice(3)).toEqual([ticket, ticket]);
    expect(sockets).toHaveLength(1);
  });

  it('티켓이 401 이면 연결을 끝내고 자동으로 다시 발급하지 않는다', async () => {
    respond(envelope(null), conversation('AI_ACTIVE'), page('Private'), expired());
    render({ realtime: true });
    await click(labels.title);
    await advance(60_000);
    expect(calls()).toEqual([ensure, open, readMessages(0), ticket]);
    expect(alertText()).toBe(labels.guestEnded);
    expect(history()).toEqual([]);
  });
});
