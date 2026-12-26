// @vitest-environment jsdom
// 비밀번호 재설정 두 화면(#1880)의 연결부 — 주소 · 기록 · 저장소 · 요청에 토큰과 이메일이 남지 않는지, 상태마다 무엇이 보이는지.
import type { Locale } from '@cf/ui';
import { act, StrictMode, useEffect, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { getDictionary } from '@/lib/i18n/dictionaries';
import { PasswordResetForm } from './PasswordResetForm';
import { PasswordResetRequestForm } from './PasswordResetRequestForm';

const router = vi.hoisted(() => ({ replace: vi.fn(), refresh: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => router }));
vi.mock('@/components/i18n/Link', async () => {
  const { useLocalizedHref } = await import('@/components/i18n/LocaleProvider');
  return {
    Link: function MockLink({ href, children, ...rest }: { href: string; children: ReactNode }) {
      return (
        <a href={useLocalizedHref()(href)} {...rest}>
          {children}
        </a>
      );
    },
  };
});

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const TOKEN = 'fixture-token_'.padEnd(43, 'A');
const PASSWORD = 'FixturePassword1880';
const EMAIL = 'reset-fixture@example.com';
const SERVER_TEXT = '서버 국문 문구';
const LOCALES = ['ko', 'en'] as const;

const fetchSpy = vi.fn<typeof fetch>();
const logged: unknown[][] = [];
let container: HTMLDivElement;
let root: Root;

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

const mount = (locale: Locale, node: ReactNode) =>
  act(async () =>
    root.render(
      <StrictMode>
        <LocaleProvider
          locale={locale}
          prefix={locale === 'en' ? '/en' : ''}
          dict={getDictionary(locale)}
        >
          {node}
        </LocaleProvider>
      </StrictMode>,
    ),
  );

const mountReset = (locale: Locale, hash = `#token=${TOKEN}`, careHref?: string) => {
  window.history.replaceState(null, '', `${locale === 'en' ? '/en' : ''}/password-reset${hash}`);
  const other = locale === 'en' ? 'ko' : 'en';
  return mount(
    locale,
    <PasswordResetForm
      languages={[
        {
          locale: other,
          label: getDictionary(other).auth.passwordReset.viewInThisLanguage,
          target: { origin: '', prefix: other === 'en' ? '/en' : '' },
        },
      ]}
      customerCareHref={careHref}
    />,
  );
};

const input = (name: string) => container.querySelector<HTMLInputElement>(`input[name="${name}"]`)!;
const submit = () =>
  act(async () => {
    container
      .querySelector('form')!
      .dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
  });
const submitPassword = (confirm = PASSWORD) => {
  input('newPassword').value = PASSWORD;
  input('newPasswordConfirm').value = confirm;
  return submit();
};
const links = () =>
  [...container.querySelectorAll('a')].map((a) => [a.getAttribute('href'), a.textContent]);

/** 주소 · 기록 · 저장소 · 콘솔 · 화면에 비밀 값이 없다 */
function expectNoTrace(...secrets: string[]) {
  const seen = JSON.stringify([
    window.location.href,
    window.history.state,
    { ...window.localStorage },
    { ...window.sessionStorage },
    document.cookie,
    logged,
    container.innerHTML,
  ]);
  for (const secret of secrets) expect(seen).not.toContain(secret);
}

beforeEach(() => {
  logged.length = 0;
  for (const method of ['log', 'info', 'warn', 'error', 'debug'] as const) {
    vi.spyOn(console, method).mockImplementation((...args) => void logged.push(args));
  }
  fetchSpy.mockReset();
  router.refresh.mockReset();
  vi.stubGlobal('fetch', fetchSpy);
  container = document.body.appendChild(document.createElement('div'));
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe.each(LOCALES)('새 비밀번호 화면 (%s)', (locale) => {
  const t = getDictionary(locale).auth;
  const text = t.passwordReset;
  const prefix = locale === 'en' ? '/en' : '';

  it('토큰을 읽고 바로 주소에서 지운다. 소셜 해제 안내는 보내기 전부터 버튼에 이어져 있다', async () => {
    await mountReset(locale);
    expect(window.location.hash).toBe('');
    expectNoTrace(TOKEN);
    expect(fetchSpy).not.toHaveBeenCalled();
    const button = container.querySelector('button[type="submit"]')!;
    const notice = document.getElementById(button.getAttribute('aria-describedby')!)!;
    expect(notice.textContent).toBe(text.socialUnlinkNotice);
    expect(button.previousElementSibling).toBe(notice);
    expect(container.textContent).toContain(t.signUp.passwordHint);
  });

  it('토큰은 JSON 본문으로만 나가고, 확인 칸이 다르면 보내지 않는다', async () => {
    await mountReset(locale);
    await submitPassword('different');
    expect(fetchSpy).not.toHaveBeenCalled();
    expect(container.textContent).toContain(t.signUp.passwordMismatch);

    fetchSpy.mockResolvedValue(envelope(200));
    await submitPassword();
    expect(fetchSpy).toHaveBeenCalledTimes(1);
    const [url, init] = fetchSpy.mock.calls[0]!;
    expect(url).toBe('/api/v1/auth/password-reset');
    expect(JSON.parse(init?.body as string)).toEqual({ token: TOKEN, newPassword: PASSWORD });
    expect(JSON.stringify([...new Headers(init?.headers)])).not.toContain(TOKEN);
    expect(router.refresh).toHaveBeenCalledTimes(1);
    expectNoTrace(TOKEN, PASSWORD);
  });

  it.each([null, {}, { socialAccountsUnlinked: false }, { socialAccountsUnlinked: 'true' }])(
    '완료(%j) — 일반 로그인 버튼 하나만 있다',
    async (dataBody) => {
      await mountReset(locale);
      fetchSpy.mockResolvedValue(envelope(200, null, dataBody));
      await submitPassword();
      expect(document.activeElement?.textContent).toBe(text.doneTitle);
      expect(container.querySelector('[role="status"]')?.textContent).toBe(text.done);
      expect(links()).toEqual([[`${prefix}/login`, text.login]]);
      expect(container.querySelectorAll('button, li')).toHaveLength(0);
      expect(container.textContent).not.toContain(text.relinkIntro);
    },
  );

  it('완료(소셜 해제) — 비밀번호 로그인을 먼저 하는 순서와 그 로그인만 주 버튼으로 둔다', async () => {
    await mountReset(locale);
    fetchSpy.mockResolvedValue(envelope(200, null, { socialAccountsUnlinked: true }));
    await submitPassword();
    const status = container.querySelector('[role="status"]')!;
    // 필수 문구 — 새 비밀번호 로그인이 먼저, 제공자 이름을 든 재연결이 그다음이다
    const required =
      locale === 'ko'
        ? '새 비밀번호로 먼저 로그인한 뒤 카카오 · 네이버를 다시 연결해 주세요.'
        : 'Please sign in with your new password first, then link Kakao or Naver again.';
    expect(status.querySelector('p')!.textContent).toContain(required);
    const [first, second] = [...status.querySelectorAll('ol li')].map((li) => li.textContent);
    expect(first).toMatch(locale === 'ko' ? /새 비밀번호로 먼저 로그인/ : /First, sign in with/);
    expect(second).toMatch(locale === 'ko' ? /카카오 · 네이버를 다시 연결/ : /link Kakao or Naver/);
    expect(status.textContent).toContain(text.relinkWarning);
    expect([...status.querySelectorAll('ol li')].map((li) => li.textContent)).toEqual(
      text.relinkSteps,
    );
    expect(links()).toEqual([[`${prefix}/login?next=%2Fmypage%2Fsocial`, text.login]]);
    expect(container.querySelector('a')!.className).toContain('bg-primary');
    expect(container.querySelectorAll('button')).toHaveLength(0);
    for (const social of Object.values(t.social.providers)) {
      expect(container.textContent).not.toContain(social);
    }
  });

  const request = [`${prefix}/password-reset/request`, text.requestNew];
  it.each([
    ['AUTH_066', 400, 'spentTitle', [request]],
    ['AUTH_069', 409, 'spentTitle', [request]],
    ['AUTH_166', 400, 'spentTitle', [request]],
    ['BFF_002', 503, 'unknownTitle', [[`${prefix}/login`, text.login], request]],
    ['X', 504, 'unknownTitle', [[`${prefix}/login`, text.login], request]],
    ['AUTH_068', 503, 'disabledTitle', [[`${prefix}/login`, text.backToLogin]]],
  ] as const)('%s 는 폼을 거두고 다음 길을 보인다', async (code, status, title, expected) => {
    await mountReset(locale);
    fetchSpy.mockResolvedValue(envelope(status, code));
    await submitPassword();
    expect(container.querySelector('form')).toBeNull();
    expect(document.activeElement?.textContent).toBe(text[title]);
    const alert = container.querySelector('[role="alert"]')!;
    // 초점이 간 제목에서 본문까지 이어 읽힌다
    expect(document.activeElement?.getAttribute('aria-describedby')).toBe(alert.id);
    expect(alert.id).not.toBe('');
    expect(links()).toEqual(expected);
    expect(container.textContent).not.toContain(SERVER_TEXT);
    expect(router.refresh).not.toHaveBeenCalled();
    expectNoTrace(TOKEN, PASSWORD);
  });

  it('연결이 끊기면 결과를 모른다고 알린다', async () => {
    await mountReset(locale);
    fetchSpy.mockRejectedValue(new TypeError('fetch failed'));
    await submitPassword();
    expect(container.textContent).toContain(text.unknown);
    // 소셜 해제도 확정하지 않는다
    expect(container.textContent).toContain(text.unknownSocial);
    expect(text.unknownSocial).toMatch(locale === 'ko' ? /해제됐을 수 있으니/ : /may also/);
  });

  it('꺼짐은 고객센터를 열 수 있을 때만 그리로 안내한다', async () => {
    await mountReset(locale, undefined, '/customer-care');
    fetchSpy.mockResolvedValue(envelope(503, 'AUTH_068'));
    await submitPassword();
    expect(container.textContent).toContain(text.disabledCare);
    expect(links()[0]).toEqual([`${prefix}/customer-care`, text.customerCare]);
  });

  it('429 는 폼에 남아 버튼만 막고, 저장소 장애 뒤에는 같은 링크로 다시 보낸다', async () => {
    await mountReset(locale);
    fetchSpy.mockResolvedValueOnce(envelope(503, 'AUTH_013'));
    await submitPassword();
    expect(container.querySelector('[role="alert"]')?.textContent).toBe(text.storeUnavailable);
    fetchSpy.mockResolvedValueOnce(envelope(429, 'AUTH_067', null, { 'retry-after': '30' }));
    await submitPassword();
    expect(container.querySelector('[role="alert"]')?.textContent).toContain(
      t.rateLimit.reasons.AUTH_067,
    );
    expect(container.querySelector<HTMLButtonElement>('button[type="submit"]')!.disabled).toBe(
      true,
    );
    expect(fetchSpy.mock.calls.map(([, init]) => JSON.parse(init?.body as string).token)).toEqual([
      TOKEN,
      TOKEN,
    ]);
  });

  it('토큰이 없거나 잘렸으면 폼 대신 다시 요청하는 길을 보인다', async () => {
    for (const hash of ['', '#token=cut-off', `?token=${TOKEN}`]) {
      await mountReset(locale, hash);
      expect(container.textContent).toContain(text.missing);
      expect(links()).toEqual([request]);
      expect(window.location.hash).toBe('');
      act(() => root.unmount());
      root = createRoot(container);
    }
  });
});

describe('라우터 주소 맞추기', () => {
  /** Next 라우터처럼 폼보다 늦은 부모 effect 에서 `replaceState` 를 감싼다. 라우터 상태가 아닌 값(null)일 때만 내부 주소를 바꾼다 */
  function FakeRouter({
    onSync,
    children,
  }: {
    onSync: (url: string) => void;
    children: ReactNode;
  }) {
    useEffect(() => {
      const original = window.history.replaceState;
      window.history.replaceState = function (state, unused, url) {
        if (state === null) onSync(String(url));
        original.call(window.history, state ?? { __NA: true }, unused, url);
      };
      return () => {
        window.history.replaceState = original;
      };
    }, [onSync]);
    return children;
  }

  it('마운트와 hashchange 뒤에 감싸진 replaceState 를 null 로 불러 지운 주소로 맞춘다', async () => {
    const onSync = vi.fn<(url: string) => void>();
    const arrive = (token: string) =>
      History.prototype.replaceState.call(
        window.history,
        { __NA: true },
        '',
        `/password-reset?a=1#token=${token}`,
      );
    arrive(TOKEN);
    await mount(
      'ko',
      <FakeRouter onSync={onSync}>
        <PasswordResetForm languages={[]} />
      </FakeRouter>,
    );
    expect(onSync).toHaveBeenCalled();
    expect(new Set(onSync.mock.calls.flat())).toEqual(new Set(['/password-reset?a=1']));

    onSync.mockClear();
    await act(async () => {
      arrive('other-token_'.padEnd(43, 'B'));
      window.dispatchEvent(new HashChangeEvent('hashchange'));
    });
    expect(onSync.mock.calls).toEqual([['/password-reset?a=1']]);
  });
});

describe('열린 탭의 다른 메일 링크', () => {
  const OTHER = 'other-token_'.padEnd(43, 'B');
  const openLink = (token: string) =>
    act(async () => {
      window.history.replaceState(null, '', `/password-reset#token=${token}`);
      window.dispatchEvent(new HashChangeEvent('hashchange'));
    });

  it('hash 만 바뀌어도 읽고 지우며, 쓸 수 없던 화면도 폼으로 돌아온다', async () => {
    await mountReset('ko');
    fetchSpy.mockResolvedValueOnce(envelope(400, 'AUTH_066'));
    await submitPassword();
    expect(container.querySelector('form')).toBeNull();

    await openLink(OTHER);
    expect(window.location.hash).toBe('');
    expectNoTrace(TOKEN, OTHER);
    fetchSpy.mockResolvedValueOnce(envelope(200));
    await submitPassword();
    expect(JSON.parse(fetchSpy.mock.calls[1]![1]?.body as string).token).toBe(OTHER);
  });

  it('기다리는 사이 새 링크가 열리면 앞 링크의 실패가 새 폼을 거두지 않는다', async () => {
    await mountReset('ko');
    let answer!: (response: Response) => void;
    fetchSpy.mockReturnValueOnce(new Promise((resolve) => (answer = resolve)));
    await submitPassword();
    await openLink(OTHER);
    await act(async () => answer(envelope(400, 'AUTH_066')));
    expect(container.querySelector('form')).not.toBeNull();
    fetchSpy.mockResolvedValueOnce(envelope(200));
    await submitPassword();
    expect(JSON.parse(fetchSpy.mock.calls[1]![1]?.body as string).token).toBe(OTHER);
  });

  it('언어 버튼은 href 없는 버튼이고 그 언어로 쓴다. 토큰은 화면에 없다', async () => {
    await mountReset('ko');
    const button = container.querySelector('button[lang="en"]')!;
    expect(button.textContent).toBe('View this page in English');
    expect(button.getAttribute('type')).toBe('button');
    expect(container.innerHTML).not.toContain(TOKEN);
  });
});

describe.each(LOCALES)('이메일 요청 화면 (%s)', (locale) => {
  const t = getDictionary(locale).auth;
  const text = t.passwordReset;
  const send = async () => {
    input('email').value = EMAIL;
    await submit();
  };

  it('응답 내용과 상관없이 같은 안내를 보이고 이메일을 남기지 않는다', async () => {
    const seen = new Set<string>();
    for (const dataBody of [null, {}, { registered: true }, { registered: false, social: 'x' }]) {
      await mount(locale, <PasswordResetRequestForm />);
      fetchSpy.mockResolvedValueOnce(envelope(200, null, dataBody));
      await send();
      expect(document.activeElement?.textContent).toBe(text.sentTitle);
      expect(container.querySelector('[role="status"]')?.textContent).toBe(
        text.sent + text.sentRetry,
      );
      expectNoTrace(EMAIL);
      // useId 값만 그릴 때마다 다르다
      const { id } = container.querySelector('[role="status"]')!;
      seen.add(container.innerHTML.replaceAll(id, 'id'));
      act(() => root.unmount());
      root = createRoot(container);
    }
    expect(seen.size).toBe(1);
    const [url, init] = fetchSpy.mock.calls[0]!;
    expect(url).toBe('/api/v1/auth/password-reset-requests');
    expect(JSON.parse(init?.body as string)).toEqual({ email: EMAIL });
  });

  it('다시 요청하기는 빈 폼으로 돌아간다. 스크립트 전에 제출돼도 이메일이 주소에 실리지 않는다', async () => {
    await mount(locale, <PasswordResetRequestForm />);
    fetchSpy.mockResolvedValue(envelope(200));
    await send();
    act(() => container.querySelector('button')!.click());
    expect(input('email').value).toBe('');
    expect(document.activeElement).toBe(input('email'));
    expect(container.querySelector('form')!.getAttribute('method')).toBe('post');
  });

  it('요청 제한은 남은 시간과 함께 버튼을 막고, 그 밖의 실패는 다시 시도를 권한다', async () => {
    await mount(locale, <PasswordResetRequestForm />);
    fetchSpy.mockResolvedValueOnce(envelope(503, 'AUTH_013'));
    await send();
    expect(container.querySelector('[role="alert"]')?.textContent).toBe(text.requestFailed);
    fetchSpy.mockResolvedValueOnce(envelope(429, 'AUTH_067', null, { 'retry-after': '30' }));
    await send();
    expect(container.querySelector('[role="alert"]')?.textContent).toContain(
      t.rateLimit.reasons.AUTH_067,
    );
    expect(container.querySelector<HTMLButtonElement>('button')!.disabled).toBe(true);
    expect(container.textContent).not.toContain(SERVER_TEXT);
  });
});
