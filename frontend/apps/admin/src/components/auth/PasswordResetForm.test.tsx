// @vitest-environment jsdom
// 운영자 비밀번호 재설정 화면(#237 · #1914)의 연결부 — 토큰이 주소 · 저장소에 남지 않는지, 열린 탭의 다른 링크를 읽는지.
import { act, StrictMode, useEffect, type ComponentProps, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { RESET_LINK_SPENT } from '@/lib/admin-account/password-reset';
import { PASSWORD_RESET_LOGIN } from '@/lib/auth/login-notice';
import { PasswordResetForm } from './PasswordResetForm';

const router = vi.hoisted(() => ({ replace: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => router }));
vi.mock('next/link', () => ({
  default: ({ children, ...props }: ComponentProps<'a'>) => <a {...props}>{children}</a>,
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const TOKEN = 'A'.repeat(43);
const OTHER = 'B'.repeat(43);
const PASSWORD = 'FixturePassword1914';
const LIMITED = '요청이 너무 많습니다.';

const fetchSpy = vi.fn<typeof fetch>();
/** 라우터가 아는 주소를 바꾼 호출 — 감싸진 `replaceState` 를 null 로 부른 것만 */
const onSync = vi.fn<(url: string) => void>();
let container: HTMLDivElement;
let root: Root;

const envelope = (status: number, code: string | null = null, message: string | null = null) =>
  Response.json(
    {
      dataHeader: {
        success: status < 400,
        resultCode: code,
        resultMessage: message,
        fieldErrors: null,
      },
      dataBody: null,
    },
    { status },
  );

/** Next 라우터처럼 폼보다 늦은 부모 effect 에서 `replaceState` 를 감싼다. 라우터 상태가 아닌 값(null)일 때만 내부 주소를 바꾼다 */
function FakeRouter({ children }: { children: ReactNode }) {
  useEffect(() => {
    const original = window.history.replaceState;
    window.history.replaceState = function (state, unused, url) {
      if (state === null) onSync(String(url));
      original.call(window.history, state ?? { __NA: true }, unused, url);
    };
    return () => {
      window.history.replaceState = original;
    };
  }, []);
  return children;
}

const arrive = (hash: string) =>
  History.prototype.replaceState.call(
    window.history,
    { __NA: true },
    '',
    `/password-reset?a=1${hash}`,
  );
const mount = (hash = `#token=${TOKEN}`) => {
  arrive(hash);
  return act(async () =>
    root.render(
      <StrictMode>
        <FakeRouter>
          <PasswordResetForm />
        </FakeRouter>
      </StrictMode>,
    ),
  );
};
/** 열린 탭에서 다른 메일 링크를 연다 — 문서 이동 없이 hash 만 바뀐다 */
const openLink = (token: string) =>
  act(async () => {
    arrive(`#token=${token}`);
    window.dispatchEvent(new HashChangeEvent('hashchange'));
  });

const form = () => container.querySelector('form');
const submitPassword = () =>
  act(async () => {
    for (const name of ['newPassword', 'newPasswordConfirm']) {
      container.querySelector<HTMLInputElement>(`input[name="${name}"]`)!.value = PASSWORD;
    }
    form()!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
  });
const sentBodies = () =>
  fetchSpy.mock.calls.map(([, init]) => JSON.parse(init?.body as string) as unknown);

function expectNoTrace() {
  const seen = JSON.stringify([
    window.location.href,
    window.history.state,
    { ...window.localStorage },
    { ...window.sessionStorage },
    document.cookie,
    onSync.mock.calls,
    container.innerHTML,
  ]);
  for (const secret of [TOKEN, OTHER, PASSWORD]) expect(seen).not.toContain(secret);
  expect(window.location.hash).toBe('');
}
function expectSpent() {
  expect(form()).toBeNull();
  expect(container.querySelector('[role="alert"]')?.textContent).toBe(RESET_LINK_SPENT);
  expect(container.querySelector('a')?.getAttribute('href')).toBe('/login');
}

beforeEach(() => {
  fetchSpy.mockReset();
  onSync.mockReset();
  router.replace.mockReset();
  vi.stubGlobal('fetch', fetchSpy);
  container = document.body.appendChild(document.createElement('div'));
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.unstubAllGlobals();
});

describe('메일 링크로 열기', () => {
  it('토큰을 읽고 주소에서 지운 뒤 라우터가 아는 주소까지 맞춘다', async () => {
    await mount();
    expect(form()).not.toBeNull();
    expectNoTrace();
    expect(onSync).toHaveBeenCalled();
    expect(new Set(onSync.mock.calls.flat())).toEqual(new Set(['/password-reset?a=1']));
    expect(fetchSpy).not.toHaveBeenCalled();
  });

  it('토큰은 본문으로만 보내고, 성공하면 로그인 화면으로 간다', async () => {
    await mount();
    fetchSpy.mockResolvedValue(envelope(200));
    await submitPassword();
    expect(fetchSpy.mock.calls.map(([url]) => url)).toEqual(['/api/v1/auth/admin/password-reset']);
    expect(sentBodies()).toEqual([{ token: TOKEN, newPassword: PASSWORD }]);
    expect(router.replace).toHaveBeenCalledExactlyOnceWith(PASSWORD_RESET_LOGIN);
    expectNoTrace();
  });

  it.each(['', '#main', '#token=cut-off', `#token%3D${TOKEN}`])(
    '토큰이 없거나 모양이 다르면(%s) 쓸 수 없는 링크로 안내한다',
    async (hash) => {
      await mount(hash);
      expectSpent();
      expect(window.location.href).not.toContain(TOKEN);
    },
  );

  it('만료된 링크(AUTH_061)는 폼을 거두고 안내한다', async () => {
    await mount();
    fetchSpy.mockResolvedValue(envelope(400, 'AUTH_061', '서버 문구'));
    await submitPassword();
    expectSpent();
    expect(router.replace).not.toHaveBeenCalled();
    expectNoTrace();
  });
});

describe('열린 탭의 다른 메일 링크', () => {
  it('hash 만 바뀌어도 읽고 지우며, 쓸 수 없던 화면도 폼으로 돌아온다', async () => {
    await mount();
    fetchSpy.mockResolvedValueOnce(envelope(400, 'AUTH_061'));
    await submitPassword();
    expectSpent();

    onSync.mockClear();
    await openLink(OTHER);
    expect(onSync.mock.calls).toEqual([['/password-reset?a=1']]);
    expectNoTrace();
    fetchSpy.mockResolvedValueOnce(envelope(200));
    await submitPassword();
    expect(sentBodies()[1]).toEqual({ token: OTHER, newPassword: PASSWORD });
  });

  it('앞 링크의 오류를 지운다. 잘린 링크면 앞 토큰도 버리고 안내한다', async () => {
    await mount();
    fetchSpy.mockResolvedValueOnce(envelope(429, 'AUTH_062', LIMITED));
    await submitPassword();
    expect(container.textContent).toContain(LIMITED);

    await openLink(OTHER);
    expect(form()).not.toBeNull();
    expect(container.textContent).not.toContain(LIMITED);

    await openLink('cut-off');
    expectSpent();
    expectNoTrace();
  });

  it.each([
    ['쓸 수 없는 링크', envelope(400, 'AUTH_061')],
    ['요청 제한', envelope(429, 'AUTH_062', LIMITED)],
  ])(
    '기다리는 사이 새 링크가 열리면 앞 링크의 실패(%s)가 새 폼을 건드리지 않는다',
    async (_, answer) => {
      await mount();
      let respond!: (response: Response) => void;
      fetchSpy.mockReturnValueOnce(new Promise((resolve) => (respond = resolve)));
      await submitPassword();
      await openLink(OTHER);
      await act(async () => respond(answer));
      expect(form()).not.toBeNull();
      expect(container.textContent).not.toContain(LIMITED);

      fetchSpy.mockResolvedValueOnce(envelope(200));
      await submitPassword();
      expect(sentBodies()[1]).toEqual({ token: OTHER, newPassword: PASSWORD });
    },
  );

  it('새 링크가 열리면 앞 링크에서 치던 비밀번호를 비운다', async () => {
    await mount();
    const input = container.querySelector<HTMLInputElement>('input[name="newPassword"]')!;
    input.value = PASSWORD;
    await openLink(OTHER);
    expect(container.querySelector<HTMLInputElement>('input[name="newPassword"]')!.value).toBe('');
  });

  it('기다리는 사이 새 링크가 열려도 앞 링크가 성공하면 로그인 화면으로 간다', async () => {
    await mount();
    let respond!: (response: Response) => void;
    fetchSpy.mockReturnValueOnce(new Promise((resolve) => (respond = resolve)));
    await submitPassword();
    await openLink(OTHER);
    await act(async () => respond(envelope(200)));
    expect(router.replace).toHaveBeenCalledExactlyOnceWith(PASSWORD_RESET_LOGIN);
    expect(fetchSpy).toHaveBeenCalledOnce();
    expectNoTrace();
  });

  it('기다리는 사이 잘린 링크가 열리면 앞 링크가 실패해도 안내를 유지한다', async () => {
    await mount();
    let respond!: (response: Response) => void;
    fetchSpy.mockReturnValueOnce(new Promise((resolve) => (respond = resolve)));
    await submitPassword();
    await openLink('cut-off');
    await act(async () => respond(envelope(429, 'AUTH_062', LIMITED)));
    expectSpent();
    expectNoTrace();
  });

  it('화면을 떠나면 더 듣지 않는다', async () => {
    await mount();
    act(() => root.unmount());
    onSync.mockClear();
    await openLink(OTHER);
    expect(window.location.hash).toBe(`#token=${OTHER}`);
    root = createRoot(container);
  });
});
