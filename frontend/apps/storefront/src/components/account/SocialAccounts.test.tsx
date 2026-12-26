// @vitest-environment jsdom
// 간편 로그인 연결 · 해제 화면(#356 · #1896) — 계정 종류별 화면, 해제 결과마다의 다음 화면, 비밀번호가 남지 않는지.
import type { Locale } from '@cf/ui';
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, beforeEach, describe, expect, it, onTestFinished, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { watchSessionChanges } from '@/lib/auth/session-change';
import { getDictionary } from '@/lib/i18n/dictionaries';
import { ko } from '@/lib/i18n/dictionaries/ko';
import { fill } from '@/lib/i18n/format';
import { LOGOUT_TIMEOUT_MS, SocialAccounts } from './SocialAccounts';

const router = vi.hoisted(() => ({ replace: vi.fn(), refresh: vi.fn() }));
const navigateToProvider = vi.hoisted(() => vi.fn());
vi.mock('next/navigation', () => ({ useRouter: () => router }));
vi.mock('@/components/auth/SocialLoginButtons', () => ({ navigateToProvider }));
vi.mock('@/components/i18n/Link', () => ({
  Link: ({ href, children }: { href: string; children: ReactNode }) => (
    <a href={href}>{children}</a>
  ),
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const PASSWORD = 'FixturePassword1896';
const SERVER_TEXT = '서버 국문 문구';
const LIST = '/api/v1/members/me/social-accounts';
const UNLINK = `${LIST}/kakao/disconnection`;
const LINK = `${LIST}/naver/authorize-url`;
const LOGOUT = '/api/v1/auth/logout';

type Reply = Response | Error | Promise<Response>;
const envelope = (
  status: number,
  code: string | null = null,
  dataBody: unknown = null,
  headers: Record<string, string> = {},
) =>
  new Response(
    JSON.stringify({
      dataHeader: {
        success: status < 400,
        resultCode: code,
        resultMessage: code && SERVER_TEXT,
        fieldErrors: null,
      },
      dataBody,
    }),
    { status, headers: { 'content-type': 'application/json', ...headers } },
  );
const list = (passwordEnabled: boolean, ...providers: string[]) =>
  envelope(200, null, { passwordEnabled, providers });
const unlinked = (sessionsRevoked: unknown, ...providers: string[]) =>
  envelope(200, null, { passwordEnabled: true, providers, sessionsRevoked });

/** 경로별로 순서대로 답한다. 남은 답이 없는 요청은 시험을 실패시킨다 */
let replies: Record<string, Reply[]>;
let requests: { path: string; body: string | null }[];
const paths = () => requests.map(({ path }) => path);
const logged: unknown[][] = [];
let container: HTMLDivElement;
let root: Root;

const mount = (locale: Locale) =>
  act(async () =>
    root.render(
      <LocaleProvider
        locale={locale}
        prefix={locale === 'en' ? '/en' : ''}
        dict={getDictionary(locale)}
      >
        <SocialAccounts linked={null} />
      </LocaleProvider>,
    ),
  );

const buttons = () => [...container.querySelectorAll('button')];
const buttonNames = () => buttons().map((item) => item.ariaLabel ?? item.textContent);
const press = (name: string) =>
  act(async () => {
    const found = buttons().find((item) => (item.ariaLabel ?? item.textContent) === name);
    if (!found) throw new Error(`버튼이 없다: ${name} (${buttonNames().join(', ')})`);
    found.click();
  });
const passwordInput = () => container.querySelector<HTMLInputElement>('input[type="password"]')!;
const type = (value: string) =>
  act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(
      passwordInput(),
      value,
    );
    passwordInput().dispatchEvent(new Event('input', { bubbles: true }));
  });
const submit = () =>
  act(async () => {
    container.querySelector('form')!.requestSubmit();
  });

function expectNoPassword() {
  const seen = JSON.stringify([
    window.location.href,
    window.history.state,
    { ...window.localStorage },
    { ...window.sessionStorage },
    document.cookie,
    logged,
    container.innerHTML,
    router.replace.mock.calls,
    requests.filter(({ path }) => path !== UNLINK && path !== LINK),
    paths(),
  ]);
  expect(seen).not.toContain(PASSWORD);
}

beforeEach(() => {
  replies = {};
  requests = [];
  logged.length = 0;
  for (const method of ['log', 'info', 'warn', 'error', 'debug'] as const) {
    vi.spyOn(console, method).mockImplementation((...args) => void logged.push(args));
  }
  for (const spy of [router.replace, router.refresh, navigateToProvider]) spy.mockReset();
  vi.stubGlobal('fetch', async (input: RequestInfo | URL, init?: RequestInit) => {
    const path = String(input);
    requests.push({ path, body: typeof init?.body === 'string' ? init.body : null });
    const reply = replies[path]?.shift();
    if (!reply) throw new Error(`답이 없는 요청: ${path}`);
    if (reply instanceof Error) throw reply;
    const signal = init?.signal;
    if (!signal) return reply;
    return Promise.race([
      reply,
      new Promise<never>((_, reject) => {
        signal.addEventListener('abort', () => reject(signal.reason));
      }),
    ]);
  });
  container = document.body.appendChild(document.createElement('div'));
  root = createRoot(container);
});

afterEach(async () => {
  await act(async () => root.unmount());
  container.remove();
  vi.useRealTimers();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  window.sessionStorage.clear();
  expect(logged).toEqual([]);
});

it('서버에서는 목록을 읽기 전 불러오는 중 안내만 그린다', () => {
  const html = renderToStaticMarkup(<SocialAccounts linked={null} />);
  expect(html).toContain('role="status"');
  expect(html).toContain(ko.account.loading);
});

describe.each(['ko', 'en'] as const)('SocialAccounts (%s)', (locale) => {
  const dict = getDictionary(locale);
  const texts = dict.auth.socialLink;
  const kakao = { provider: texts.providers.kakao };
  const naver = { provider: texts.providers.naver };
  const prefix = locale === 'en' ? '/en' : '';
  const openUnlink = () => press(fill(texts.unlink.openItem, kakao));
  const relink = `${prefix}/login?next=${encodeURIComponent('/mypage/social')}`;
  const unlinkedNotice = fill(texts.unlink.loginNotice, kakao);

  /** 카카오가 연결된 일반 계정에서 해제를 보낸다 */
  async function unlinkWith(reply: Reply, ...lists: Response[]) {
    replies = {
      [LIST]: [list(true, 'kakao'), ...lists],
      [UNLINK]: [reply],
      [LOGOUT]: [envelope(200)],
    };
    await mount(locale);
    await openUnlink();
    await type(PASSWORD);
    await submit();
  }

  it('간편 로그인 전용 계정은 가입에 쓴 소셜만 보이고 버튼 · 폼이 없다', async () => {
    replies[LIST] = [list(false, 'naver')];
    await mount(locale);
    expect(container.textContent).toContain(texts.socialOnly);
    expect([...container.querySelectorAll('li')].map((item) => item.textContent)).toEqual([
      naver.provider + texts.socialOnlyLinked,
    ]);
    expect(buttons()).toEqual([]);
    expect(container.querySelector('form')).toBeNull();
    expect(document.activeElement).toBe(document.body);
  });

  it('일반 계정은 연결 안 된 것은 연결, 연결된 것은 해제 버튼이고 전용 계정 안내가 없다', async () => {
    replies[LIST] = [list(true, 'kakao')];
    await mount(locale);
    expect(buttonNames()).toEqual([
      fill(texts.unlink.openItem, kakao),
      fill(texts.linkItem, naver),
    ]);
    expect(container.textContent).not.toContain(texts.socialOnly);
  });

  it('해제하기 전에 안내 세 가지가 제출 버튼의 설명으로 보이고, 폼은 하나만 열린다', async () => {
    replies[LIST] = [list(true, 'kakao')];
    await mount(locale);
    await openUnlink();
    expect(document.activeElement?.textContent).toBe(fill(texts.unlink.title, kakao));
    const submitButton = container.querySelector('button[type="submit"]')!;
    const notes = document.getElementById(submitButton.getAttribute('aria-describedby')!)!;
    expect([...notes.querySelectorAll('li')].map((item) => item.textContent)).toEqual(
      texts.unlink.warnings.map((warning) => fill(warning, kakao)),
    );
    expect(texts.unlink.warnings).toHaveLength(3);
    // 두 안내는 문구를 다듬어도 빠지면 안 된다
    const required =
      locale === 'ko' ? ['모든 기기', '연결된 서비스'] : ['every device', 'connected services'];
    for (const phrase of required) expect(notes.textContent).toContain(phrase);
    const form = container.querySelector('form')!;
    expect(form.getAttribute('method')).toBe('post');
    expect(passwordInput().hasAttribute('name')).toBe(false);

    await type(PASSWORD);
    await press(fill(texts.linkItem, naver));
    expect(container.querySelectorAll('form')).toHaveLength(1);
    expect(container.querySelector('h2')!.textContent).toBe(fill(texts.passwordTitle, naver));
    expect(passwordInput().value).toBe('');

    await press(texts.cancel);
    expect(container.querySelector('form')).toBeNull();
    expect(document.activeElement).toBe(
      buttons().find((item) => item.ariaLabel === fill(texts.linkItem, naver)),
    );
    expect(paths()).toEqual([LIST]);
  });

  /** 세션 알림 · 이동 · 다시 그리기를 일어난 순서대로 적는다 */
  function recordOrder() {
    const order: string[] = [];
    const stop = watchSessionChanges((change) => order.push(change));
    router.replace.mockImplementation((path: string) => void order.push(`replace ${path}`));
    router.refresh.mockImplementation(() => void order.push('refresh'));
    onTestFinished(stop);
    return order;
  }

  it('해제되면 바로 로그아웃하고, 로그인 화면으로 바꾼 뒤에 세션 변경을 알린다', async () => {
    const order = recordOrder();
    await unlinkWith(unlinked(true));
    expect(requests).toEqual([
      { path: LIST, body: null },
      { path: UNLINK, body: JSON.stringify({ currentPassword: PASSWORD }) },
      { path: LOGOUT, body: null },
    ]);
    expect(order).toEqual(['changing', `replace ${relink}&unlinked=kakao`, 'changed', 'refresh']);
    expect(container.textContent).toBe(fill(texts.unlink.revoked, kakao));
    expectNoPassword();
  });

  const hangs = () => new Promise<Response>(() => {});
  it.each([
    ['실패', () => new TypeError('offline')],
    ['시간 초과', hangs],
  ])('해제 뒤 로그아웃이 %s 면 옮기지 않고 다시 로그아웃하게 한다', async (_, logout) => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'Date'] });
    const order = recordOrder();
    replies = {
      [LIST]: [list(true, 'kakao')],
      [UNLINK]: [unlinked(true)],
      [LOGOUT]: [logout(), envelope(200)],
    };
    await mount(locale);
    await openUnlink();
    await type(PASSWORD);
    await submit();
    await act(async () => vi.advanceTimersByTime(LOGOUT_TIMEOUT_MS));
    expect(order).toEqual(['changing', 'changed']);
    expect(container.querySelector('[role="alert"]')!.textContent).toBe(
      fill(texts.unlink.logoutFailed, kakao),
    );
    expect(document.activeElement?.textContent).toBe(texts.unlink.logoutFailedTitle);
    expect(container.textContent).not.toContain(unlinkedNotice);
    expectNoPassword();

    order.length = 0;
    await act(async () => {
      const [retry] = buttons();
      expect(retry!.textContent).toBe(texts.unlink.logoutRetry);
      retry!.click();
      retry!.click();
    });
    expect(paths()).toEqual([LIST, UNLINK, LOGOUT, LOGOUT]);
    expect(order).toEqual(['changing', `replace ${relink}&unlinked=kakao`, 'changed', 'refresh']);
  });

  it.each([
    ['실패', () => new TypeError('offline')],
    ['시간 초과', hangs],
  ])("'결과를 모름' 의 버튼은 로그아웃이 %s 여도 로그인 화면으로 간다", async (_, logout) => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'Date'] });
    await unlinkWith(envelope(503, 'AUTH_013'));
    replies[LOGOUT] = [logout()];
    const order = recordOrder();
    await press(texts.unlink.checkAgain);
    await act(async () => vi.advanceTimersByTime(LOGOUT_TIMEOUT_MS));
    expect(order).toEqual(['changing', `replace ${relink}`, 'changed', 'refresh']);
  });

  it('이미 연결돼 있지 않았으면 로그아웃하지 않고 목록만 바꾼다', async () => {
    await unlinkWith(unlinked(false));
    expect(paths()).toEqual([LIST, UNLINK]);
    expect(router.replace).not.toHaveBeenCalled();
    expect(document.activeElement?.textContent).toBe(fill(texts.unlink.notLinked, kakao));
    expect(buttonNames()).toEqual([fill(texts.linkItem, kakao), fill(texts.linkItem, naver)]);
    expectNoPassword();
  });

  it.each([
    ['401 AUTH_011', () => envelope(401, 'AUTH_011')],
    ['503 AUTH_013', () => envelope(503, 'AUTH_013')],
    ['503 BFF_002', () => envelope(503, 'BFF_002')],
    ['500', () => envelope(500, 'COMMON_999')],
    ['504', () => new Response('timeout', { status: 504 })],
    ['연결 끊김', () => new TypeError('offline')],
    ['모양이 다른 200', () => envelope(200, null, { providers: [] })],
  ])('%s 는 해제됐다고 하지 않고 다시 로그인해 확인하게 한다', async (_, reply) => {
    await unlinkWith(reply());
    expect(paths()).toEqual([LIST, UNLINK]);
    expect(router.replace).not.toHaveBeenCalled();
    expect(container.querySelector('[role="alert"]')!.textContent).toBe(texts.unlink.unknown);
    expect(document.activeElement?.textContent).toBe(texts.unlink.unknownTitle);
    for (const wrong of [fill(texts.unlink.revoked, kakao), unlinkedNotice, SERVER_TEXT]) {
      expect(container.textContent).not.toContain(wrong);
    }
    expect(container.querySelector('li')).toBeNull();
    expectNoPassword();

    await press(texts.unlink.checkAgain);
    expect(paths()).toEqual([LIST, UNLINK, LOGOUT]);
    expect(router.replace.mock.calls).toEqual([[relink]]);
  });

  it.each([
    [400, 'AUTH_058'],
    [503, 'AUTH_060'],
    [409, 'AUTH_004'],
  ])('%s %s 는 해제용 문구로 폼에 남고 비밀번호를 비운다', async (status, code) => {
    await unlinkWith(envelope(status, code));
    expect(container.querySelector('[role="alert"]')!.textContent).toBe(texts.unlink.errors[code]);
    expect(passwordInput().value).toBe('');
    expect(container.querySelector<HTMLButtonElement>('button[type="submit"]')!.disabled).toBe(
      false,
    );
    expect(paths()).toEqual([LIST, UNLINK]);
    expectNoPassword();
  });

  it('429 는 남은 시간을 알리고 연결 · 해제 버튼을 잠시 막는다', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'Date'] });
    await unlinkWith(envelope(429, 'AUTH_059', null, { 'retry-after': '30' }));
    const submitButton = () => container.querySelector<HTMLButtonElement>('button[type="submit"]')!;
    expect(container.querySelector('[role="alert"]')!.textContent).toContain(
      dict.auth.rateLimit.reasons.AUTH_059,
    );
    expect(submitButton().disabled).toBe(true);
    await type(PASSWORD);
    await submit();
    expect(paths()).toEqual([LIST, UNLINK]);
    await act(async () => vi.advanceTimersByTime(30_000));
    expect(submitButton().disabled).toBe(false);
  });

  it('보내는 동안 다시 제출해도 한 번만 보낸다', async () => {
    let answer!: (reply: Response) => void;
    const waiting = new Promise<Response>((resolve) => (answer = resolve));
    replies = { [LIST]: [list(true, 'kakao')], [UNLINK]: [waiting] };
    await mount(locale);
    await openUnlink();
    await type(PASSWORD);
    await act(async () => {
      container.querySelector('form')!.requestSubmit();
      container.querySelector('form')!.requestSubmit();
    });
    await submit();
    expect(paths()).toEqual([LIST, UNLINK]);
    expect(passwordInput().value).toBe('');
    await act(async () => answer(envelope(400, 'AUTH_058')));
    expect(paths()).toEqual([LIST, UNLINK]);
  });

  it('해제가 AUTH_070 이면 목록을 다시 읽어 전용 계정 화면으로 바꾼다', async () => {
    await unlinkWith(envelope(409, 'AUTH_070'), list(false, 'kakao'));
    expect(paths()).toEqual([LIST, UNLINK, LIST]);
    expect(document.activeElement?.textContent).toBe(texts.socialOnly);
    expect(buttons()).toEqual([]);
  });

  it('AUTH_070 뒤 다시 읽기에 실패하면 기존 실패 화면이다', async () => {
    await unlinkWith(envelope(409, 'AUTH_070'), envelope(500, 'COMMON_999'));
    expect(container.textContent).toContain(dict.account.loadFailed);
  });

  it('연결 시작이 AUTH_070 이어도 전용 계정 화면으로 바꾼다', async () => {
    replies = {
      [LIST]: [list(true, 'kakao'), list(false, 'kakao')],
      [LINK]: [envelope(409, 'AUTH_070')],
    };
    await mount(locale);
    await press(fill(texts.linkItem, naver));
    await type(PASSWORD);
    await submit();
    expect(requests[1]).toEqual({
      path: LINK,
      body: JSON.stringify({ currentPassword: PASSWORD }),
    });
    expect(navigateToProvider).not.toHaveBeenCalled();
    expect(container.textContent).toContain(texts.socialOnly);
    expect(buttons()).toEqual([]);
    expectNoPassword();
  });
});
