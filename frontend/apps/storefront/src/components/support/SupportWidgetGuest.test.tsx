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

/** 요청 순서대로 응답한다. 더 오면 실패시켜 자동 반복을 드러낸다. fetch 처럼 취소하면 바로 끝난다 */
function respond(...responses: (Response | Promise<Response>)[]) {
  for (const response of responses) {
    request.mockImplementationOnce(
      (_url, init) =>
        new Promise((resolve, reject) => {
          init?.signal?.addEventListener('abort', () => reject(init.signal?.reason));
          void Promise.resolve(response).then(resolve);
        }),
    );
  }
}

/** 응답을 고르는 때를 정하는 요청 */
function pending() {
  let finish!: (response: Response) => void;
  const response = new Promise<Response>((resolve) => {
    finish = resolve;
  });
  return { response, finish: (value: Response) => act(async () => finish(value)) };
}

const lastSignal = () => request.mock.calls.at(-1)?.[1]?.signal;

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

  it.each([
    ['AI_ACTIVE', 'guestSignIn'],
    ['WAITING_AGENT', 'guestSignInOrders'],
    ['HUMAN_ACTIVE', 'guestSignInOrders'],
  ] as const)('%s 상담의 로그인 안내는 %s 다', async (status, expected) => {
    await openGuest(status);
    const other = expected === 'guestSignIn' ? 'guestSignInOrders' : 'guestSignIn';
    expect(container.textContent).toContain(labels[expected]);
    expect(container.textContent).not.toContain(labels[other]);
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

  it('발급이 403 이면 화면을 다시 읽고, 로그인한 것이면 회원 상담으로 바꾼다', async () => {
    let finishRefresh!: () => void;
    router.refresh.mockReturnValueOnce(new Promise<void>((resolve) => (finishRefresh = resolve)));
    respond(envelope(null, 403, 'BFF_003'));
    render();
    await click(labels.title);
    expect(calls()).toEqual([ensure]);
    expect(router.refresh).toHaveBeenCalledTimes(1);
    // 결과를 알기 전에는 오류도 다시 시도도 보이지 않는다
    expect(alertText()).toBeUndefined();
    expect(container.textContent).toContain(labels.loading);

    render({ signedIn: true });
    await act(async () => finishRefresh());
    respond(conversation('AI_ACTIVE'), page('Member'));
    expect(container.querySelector('dialog')?.open).toBe(false);
    expect(container.textContent).not.toContain(labels.guestUnavailable);
    await click(labels.title);
    expect(calls().slice(1)).toEqual([open, readMessages(0)]);
    expect(buttons()).toContain(labels.requestAgent);
  });

  it('다시 읽어도 비회원이면 창에 이유를 남기고 새로고침을 되풀이하지 않는다', async () => {
    respond(envelope(null, 403, 'BFF_003'));
    render();
    await click(labels.title);
    render();
    expect(container.querySelector('dialog')?.open).toBe(true);
    expect(alertText()).toBe(labels.guestUnavailable);
    expect(container.querySelector('dialog a')?.textContent).toBe(labels.signIn);
    expect(buttons()).not.toContain(labels.retry);

    await click(labels.close);
    respond(envelope(null, 403, 'BFF_003'));
    await click(labels.title);
    expect(calls()).toEqual([ensure, ensure]);
    expect(alertText()).toBe(labels.guestUnavailable);
    expect(router.refresh).toHaveBeenCalledTimes(1);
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

  /** 이름이 같은 잠금을 하나씩 준다. 기다리다 취소되면 줄에서 빠진다 */
  function stubLocks(tail: Promise<unknown> = Promise.resolve()) {
    const lock = vi.fn(
      (_name: string, { signal }: LockOptions, work: () => Promise<unknown>) =>
        new Promise((resolve, reject) => {
          let waiting = true;
          signal?.addEventListener('abort', () => {
            if (waiting) reject(signal.reason);
          });
          tail = tail.then(async () => {
            if (signal?.aborted) return;
            waiting = false;
            await work().then(resolve, reject);
          });
        }),
    );
    vi.stubGlobal('navigator', { locks: { request: lock } });
    return lock;
  }

  it('잠금이 있는 브라우저에서는 탭들의 발급을 한 번에 하나씩 한다', async () => {
    const lock = stubLocks();
    const first = pending();
    respond(first.response, envelope(null));
    const { signal } = new AbortController();
    const both = [ensureSupportGuestSession(signal), ensureSupportGuestSession(signal)];
    await vi.waitFor(() => expect(lock).toHaveBeenCalledTimes(2));
    expect(calls()).toEqual([ensure]);
    await first.finish(envelope(null));
    await Promise.all(both);
    expect(calls()).toEqual([ensure, ensure]);
    expect(new Set(lock.mock.calls.map(([name]) => name)).size).toBe(1);
  });

  it('응답 없는 발급은 15초 뒤 잠금을 놓고 다시 시도하게 한다', async () => {
    vi.useFakeTimers();
    stubLocks();
    respond(pending().response);
    render();
    await click(labels.title);
    await advance(14_999);
    expect(container.textContent).toContain(labels.loading);
    await advance(1);
    expect(alertText()).toBe(labels.tryAgain);

    respond(envelope(null), conversation('AI_ACTIVE'), page());
    await click(labels.retry);
    expect(calls()).toEqual([ensure, ensure, open, readMessages(0)]);
    expect(alertText()).toBeUndefined();
  });

  it('다른 탭이 잠금을 놓지 않으면 15초 뒤 다시 시도하게 한다', async () => {
    vi.useFakeTimers();
    stubLocks(new Promise(() => {}));
    render();
    await click(labels.title);
    await advance(14_999);
    expect(alertText()).toBeUndefined();
    await advance(1);
    expect(alertText()).toBe(labels.tryAgain);
    expect(button(labels.retry).disabled).toBe(false);
    expect(request).not.toHaveBeenCalled();
  });

  it('잠금을 기다린 시간은 발급 요청의 시간 제한에 넣지 않는다', async () => {
    vi.useFakeTimers();
    let grant!: () => void;
    stubLocks(new Promise<void>((resolve) => (grant = resolve)));
    const slow = pending();
    respond(slow.response, conversation('AI_ACTIVE'), page());
    render();
    await click(labels.title);
    await advance(10_000);
    await act(async () => grant());
    await advance(10_000);
    await slow.finish(envelope(null));
    expect(calls()).toEqual([ensure, open, readMessages(0)]);
    expect(alertText()).toBeUndefined();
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

  it('여러 탭이 함께 열어 거절된 상담 열기는 한 번만 다시 보낸다', async () => {
    vi.useFakeTimers();
    respond(envelope(null), busy(), conversation('AI_ACTIVE'), page());
    render();
    await click(labels.title);
    expect(calls()).toEqual([ensure, open]);
    await advance(250);
    expect(calls()).toEqual([ensure, open, open, readMessages(0)]);
    expect(alertText()).toBeUndefined();

    await click(labels.close);
    respond(envelope(null), busy(), busy());
    await click(labels.title);
    await advance(10_000);
    expect(calls().slice(4)).toEqual([ensure, open, open]);
    expect(alertText()).toBe(labels.tryAgain);
  });

  it('회원의 상담 열기는 같은 409 라도 다시 보내지 않는다', async () => {
    vi.useFakeTimers();
    respond(busy());
    render({ signedIn: true });
    await click(labels.title);
    await advance(10_000);
    expect(calls()).toEqual([open]);
  });
});

describe('비회원 대화 비우기', () => {
  /** 창 밖의 완료 안내 */
  const clearedStatus = () =>
    [...container.querySelectorAll('[role="status"]')].find((node) => !node.closest('dialog'))
      ?.textContent;

  async function closeWhileClearing() {
    await openGuest('AI_ACTIVE', 'Private');
    setDraft('Unsent');
    await click(labels.clearGuest);
    const deletion = pending();
    respond(deletion.response);
    await click(labels.clearGuestConfirm);
    await click(labels.close);
    expect(container.querySelector('dialog')?.open).toBe(false);
    return deletion;
  }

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
    expect(clearedStatus()).toBe(labels.guestCleared);

    // 이어서 열면 새 자격의 새 대화다
    respond(envelope(null), conversation('AI_ACTIVE'), page());
    await click(labels.title);
    expect(calls().slice(4)).toEqual([ensure, open, readMessages(0)]);
    expect(container.querySelector('textarea')?.value).toBe('');
    expect(clearedStatus()).toBe('');
  });

  it('지우는 중에 창을 닫아도 끝까지 지우고 초안을 비우고 다른 탭에 알린다', async () => {
    const deletion = await closeWhileClearing();
    expect(calls().slice(3)).toEqual([clear]);
    expect(lastSignal()?.aborted).toBe(false);
    expect(request.mock.calls.at(-1)?.[1]?.keepalive).toBe(true);
    expect(channels[0]?.postMessage).not.toHaveBeenCalled();
    await deletion.finish(envelope(null));
    expect(channels[0]?.postMessage.mock.calls).toEqual([['changed']]);
    expect(clearedStatus()).toBe(labels.guestCleared);

    respond(envelope(null), conversation('AI_ACTIVE'), page());
    await click(labels.title);
    expect(container.querySelector('textarea')?.value).toBe('');
  });

  it('지우는 중에 다시 열면 지우기가 끝난 뒤에 발급하고 새 상담을 연다', async () => {
    const deletion = await closeWhileClearing();
    await click(labels.title);
    expect(calls().slice(3)).toEqual([clear]);
    expect(container.textContent).toContain(labels.loading);

    respond(envelope(null), conversation('AI_ACTIVE', '456'), page());
    await deletion.finish(envelope(null));
    expect(calls().slice(4)).toEqual([ensure, open, `GET ${conversations}/456/messages?cursor=0`]);
    expect(container.querySelector('dialog')?.open).toBe(true);
    expect(history()).toEqual([]);
    expect(container.querySelector('textarea')?.value).toBe('');
    expect(clearedStatus()).toBe('');
  });

  it('창을 닫은 뒤 지우기에 실패하면 다음에 열 때 알린다', async () => {
    vi.useFakeTimers();
    await closeWhileClearing();
    // 응답이 없으면 시간 제한으로 실패한다
    await advance(15_000);
    expect(channels[0]?.postMessage).not.toHaveBeenCalled();
    expect(clearedStatus()).toBe('');

    respond(envelope(null), conversation('AI_ACTIVE'), page('Private'));
    await click(labels.title);
    expect(alertText()).toBe(labels.clearGuestFailed);
    expect(history()).toEqual(['YouPrivate']);
    expect(container.querySelector('textarea')?.value).toBe('Unsent');

    await click(labels.close);
    respond(envelope(null), conversation('AI_ACTIVE'), page('Private'));
    await click(labels.title);
    expect(alertText()).toBeUndefined();
  });

  it.each(['대화 중', '다시 열 때'])(
    '지우기에 실패한 자격이 끝나면 지우지 못했다는 안내도 거둔다: %s',
    async (when) => {
      await openGuest('AI_ACTIVE', 'Private');
      await click(labels.clearGuest);
      if (when === '대화 중') {
        respond(envelope(null, 503, 'BFF_002'));
        await click(labels.clearGuestConfirm);
        expect(alertText()).toBe(labels.clearGuestFailed);
        respond(expired());
        await click(labels.refresh);
        expect(alertText()).toBe(labels.guestEnded);
        expect(container.textContent).not.toContain(labels.clearGuestFailed);
        return;
      }
      const clearing = pending();
      respond(clearing.response);
      await click(labels.clearGuestConfirm);
      await click(labels.close);
      await clearing.finish(envelope(null, 503, 'BFF_002'));
      respond(envelope(null), expired(), envelope(null), conversation('AI_ACTIVE', '456'), page());
      await click(labels.title);
      expect(history()).toEqual([]);
      expect(alertText()).toBeUndefined();
    },
  );

  it('다른 탭에서 지우거나 로그아웃하면 이 탭의 이력과 초안도 비운다', async () => {
    await openGuest('AI_ACTIVE', 'Private');
    setDraft('Unsent');
    act(() => {
      channels[0]?.dispatchEvent(new MessageEvent('message', { data: 'changed' }));
    });
    expect(container.textContent).not.toContain('Private');
    expect(container.querySelector('dialog')?.open).toBe(false);
    expect(router.refresh).toHaveBeenCalledTimes(1);

    render();
    respond(envelope(null), conversation('AI_ACTIVE', '456'), page());
    await click(labels.title);
    expect(history()).toEqual([]);
    expect(container.querySelector('textarea')?.value).toBe('');
  });

  it.each(['AI_ACTIVE', 'RESOLVED'])(
    '%s 대화를 지우지 못하면 화면을 남기고 실패를 알린다',
    async (status) => {
      await openGuest(status, 'Private');
      await click(labels.clearGuest);
      respond(envelope(null, 503, 'BFF_002'));
      await click(labels.clearGuestConfirm);
      expect(alertText()).toBe(labels.clearGuestFailed);
      expect(clearedStatus()).toBe('');
      expect(history()).toEqual(['YouPrivate']);
      expect(container.querySelector('dialog')?.open).toBe(true);
      expect(channels[0]?.postMessage).not.toHaveBeenCalled();
    },
  );
});

describe('비회원 실시간 연결', () => {
  const issued = () =>
    envelope({ ticket: 'A'.repeat(43), path: '/ws/v1/support', expiresInSeconds: 60 });
  type Socket = {
    onopen?: () => void;
    onmessage?: (event: { data: string }) => void;
    onclose?: (event: { code: number }) => void;
    send: ReturnType<typeof vi.fn>;
  };
  const sockets: Socket[] = [];
  const receive = (type: string) =>
    act(() => sockets.at(-1)?.onmessage?.({ data: JSON.stringify({ type }) }));
  const accepted = () => envelope({ seq: 2, authorType: 'CUSTOMER', content: 'Hello' });

  /** 실시간 연결까지 끝난 비회원 대화 */
  async function openLive() {
    respond(envelope(null), conversation('AI_ACTIVE'), page('First'), issued());
    render({ realtime: true });
    await click(labels.title);
    respond(conversation('AI_ACTIVE'), caughtUp(1));
    receive('snapshot');
    await advance(100);
    expect(calls()).toEqual([ensure, open, readMessages(0), ticket, readDetail, readMessages(1)]);
    request.mockClear();
  }

  async function sendMessage() {
    setDraft('Hello');
    const sending = pending();
    respond(sending.response);
    await click(labels.send);
    return sending;
  }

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

  it('보내는 동안 알림이 와도 조회를 미뤘다가 끝난 뒤 한 번만 읽는다', async () => {
    await openLive();
    const sending = await sendMessage();
    receive('message.created');
    await advance(3_000);
    receive('message.created');
    await advance(3_000);
    expect(calls()).toEqual([send]);

    respond(conversation('AI_ACTIVE'), page('First', 'Hello'));
    await sending.finish(accepted());
    await advance(4_000);
    expect(calls()).toEqual([send, readDetail, readMessages(1)]);
    expect(history()).toEqual(['YouFirst', 'YouHello']);
  });

  it('보내는 동안 폴링과 티켓 재발급도 미룬다', async () => {
    vi.spyOn(Math, 'random').mockReturnValue(0);
    respond(envelope(null), conversation('AI_ACTIVE'), page('First'), busy());
    render({ realtime: true });
    await click(labels.title);
    request.mockClear();
    const sending = await sendMessage();
    await advance(11_000);
    expect(calls()).toEqual([send]);

    respond(issued(), conversation('AI_ACTIVE'), page('First', 'Hello'));
    await sending.finish(accepted());
    expect(calls()).toEqual([send, ticket, readDetail, readMessages(1)]);
  });

  it('조회 중에 보내면 조회를 끊지 않고 응답을 받은 뒤에 보낸다', async () => {
    await openLive();
    const reading = pending();
    respond(reading.response, caughtUp(1));
    receive('message.created');
    await advance(100);
    const readSignal = lastSignal();
    await sendMessage();
    expect(calls()).toEqual([readDetail]);
    expect(readSignal?.aborted).toBe(false);
    expect(container.textContent).toContain(labels.sendingForAnswer);
    await reading.finish(conversation('AI_ACTIVE'));
    expect(calls()).toEqual([readDetail, readMessages(1), send]);
  });

  it('보내는 요청이 오래 걸리면 15초까지만 기다렸다가 읽는다', async () => {
    await openLive();
    await sendMessage();
    receive('message.created');
    await advance(100 + 14_999);
    expect(calls()).toEqual([send]);
    respond(conversation('AI_ACTIVE'), caughtUp(1));
    await advance(1);
    expect(calls()).toEqual([send, readDetail, readMessages(1)]);
  });

  it('구독의 첫 스냅숏도 보내는 요청과 겹치지 않는다', async () => {
    respond(envelope(null), conversation('AI_ACTIVE'), page('First'), issued());
    render({ realtime: true });
    await click(labels.title);
    request.mockClear();
    const sending = await sendMessage();
    await act(async () => sockets[0]?.onopen?.());
    expect(sockets[0]?.send).not.toHaveBeenCalled();
    await sending.finish(accepted());
    await advance(1_000);
    expect(sockets[0]?.send).toHaveBeenCalledTimes(1);

    // 구독을 보낸 뒤에는 스냅숏이 올 때까지 조회와 쓰기가 기다린다
    expect(calls()).toEqual([send]);
    respond(conversation('AI_ACTIVE'), page('First', 'Hello'));
    await act(async () => receive('snapshot'));
    expect(calls()).toEqual([send, readDetail, readMessages(1)]);
  });

  it('차례를 기다리다 창을 벗어나면 보내지 않고 다시 보내기를 안내한다', async () => {
    await openLive();
    respond(pending().response);
    receive('message.created');
    await advance(100);
    setDraft('Hello');
    await click(labels.send);
    await act(async () => window.dispatchEvent(new Event('blur')));
    respond(conversation('AI_ACTIVE'), caughtUp(1));
    await act(async () => window.dispatchEvent(new Event('focus')));
    await advance(100);
    expect(calls()).toEqual([readDetail, readDetail, readMessages(1), ticket]);
    expect(container.textContent).toContain(labels.sendInterrupted);
    expect(container.querySelector('textarea')?.value).toBe('Hello');
  });

  it('보내다가 창을 벗어났다 돌아오면 서버가 끝낸 뒤에 다시 읽는다', async () => {
    await openLive();
    const sending = await sendMessage();
    const sendSignal = lastSignal();
    await act(async () => window.dispatchEvent(new Event('blur')));
    await act(async () => window.dispatchEvent(new Event('focus')));
    await advance(5_000);
    expect(sendSignal?.aborted).toBe(false);
    expect(calls()).toEqual([send]);

    respond(conversation('AI_ACTIVE'), page('First', 'Hello'), issued());
    await sending.finish(accepted());
    await advance(0);
    expect(calls()).toEqual([send, readDetail, readMessages(1), ticket]);
    expect(history()).toEqual(['YouFirst', 'YouHello']);
  });

  it('보내다가 닫고 다시 열면 서버가 끝낸 뒤에 연다', async () => {
    await openLive();
    const sending = await sendMessage();
    await click(labels.close);
    await click(labels.title);
    await advance(5_000);
    expect(calls()).toEqual([send]);
    respond(envelope(null), conversation('AI_ACTIVE'), page('First', 'Hello'), issued());
    await sending.finish(accepted());
    expect(calls()).toEqual([send, ensure, open, readMessages(0), ticket]);
    expect(history()).toEqual(['YouFirst', 'YouHello']);
  });

  it.each(['다시 열기', '지우기', '로그인'])(
    '앞 자격으로 보낸 메시지가 끝나지 않으면 끊는다: %s',
    async (next) => {
      await openLive();
      await sendMessage();
      const sendSignal = lastSignal();
      if (next === '로그인') {
        render({ signedIn: true, realtime: true });
        expect(sendSignal?.aborted).toBe(true);
        return;
      }
      if (next === '지우기') {
        await act(async () => window.dispatchEvent(new Event('blur')));
        await act(async () => window.dispatchEvent(new Event('focus')));
        respond(conversation('AI_ACTIVE'), caughtUp(1), issued());
        await advance(15_000);
        expect(sendSignal?.aborted).toBe(false);
        respond(envelope(null));
        await click(labels.clearGuest);
        await click(labels.clearGuestConfirm);
        expect(calls().at(-1)).toBe(clear);
      } else {
        await click(labels.close);
        await click(labels.title);
        await advance(14_999);
        expect(calls()).toEqual([send]);
        respond(envelope(null), conversation('AI_ACTIVE'), page('First'), issued());
        await advance(1);
        expect(calls()).toEqual([send, ensure, open, readMessages(0), ticket]);
      }
      expect(sendSignal?.aborted).toBe(true);
    },
  );

  it('회원은 보내는 동안에도 상태와 이력을 바로 함께 읽는다', async () => {
    respond(conversation('AI_ACTIVE'), page('First'), issued());
    render({ signedIn: true, realtime: true });
    await click(labels.title);
    respond(conversation('AI_ACTIVE'), caughtUp(1));
    receive('snapshot');
    await advance(100);
    request.mockClear();
    await sendMessage();
    respond(pending().response, pending().response);
    receive('message.created');
    await advance(100);
    expect(calls()).toEqual([send, readDetail, readMessages(1)]);
  });

  it('지우지 못하고 창에 남으면 끊었던 실시간 연결을 다시 잇는다', async () => {
    await openLive();
    await click(labels.clearGuest);
    respond(envelope(null, 503, 'BFF_002'), issued());
    await click(labels.clearGuestConfirm);
    expect(calls()).toEqual([clear, ticket]);
    expect(sockets).toHaveLength(2);
    respond(conversation('AI_ACTIVE'), caughtUp(1));
    receive('snapshot');
    await advance(100);
    expect(container.textContent).not.toContain(labels.reconnecting);
    expect(alertText()).toBe(labels.clearGuestFailed);
  });

  // 앞 자격으로 보낸 요청의 늦은 401 은 BFF 가 새로 심은 쿠키까지 지운다
  it.each(['티켓 요청', '이력 조회', '폴링 조회'])(
    '새 자격을 발급하기 전에 진행 중인 요청을 취소한다: %s',
    async (inFlightRequest) => {
      respond(envelope(null), conversation('RESOLVED'), page('Old'));
      const failed = () => envelope(null, 503, 'BFF_002');
      if (inFlightRequest === '티켓 요청') respond(pending().response);
      else if (inFlightRequest === '이력 조회')
        respond(issued(), conversation('RESOLVED'), pending().response);
      else respond(failed(), failed(), failed(), conversation('RESOLVED'), pending().response);
      vi.spyOn(Math, 'random').mockReturnValue(0);
      render({ realtime: true });
      await click(labels.title);
      if (inFlightRequest === '이력 조회') {
        act(() => sockets[0]?.onmessage?.({ data: '{"type":"snapshot"}' }));
        await advance(100);
      }
      if (inFlightRequest === '폴링 조회') await advance(5_100);
      expect(calls().at(-1)).toBe(inFlightRequest === '티켓 요청' ? ticket : readMessages(1));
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
