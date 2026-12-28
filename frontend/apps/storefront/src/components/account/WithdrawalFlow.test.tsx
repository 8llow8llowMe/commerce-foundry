// @vitest-environment jsdom
// 회원 탈퇴 실행(#1935) — 켜졌을 때만 보이는지, 계정 종류별 본인 확인, 결과마다의 다음 화면, 비밀번호가 남지 않는지.
import { WITHDRAWAL_MEMBER_HEADER } from '@cf/api-client';
import type { Locale } from '@cf/ui';
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, onTestFinished, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { announceSessionChange, watchSessionChanges } from '@/lib/auth/session-change';
import {
  markWithdrawalResult,
  recentWithdrawalResult,
  WITHDRAWAL_TIMEOUT_MS,
} from '@/lib/auth/withdrawal';
import { getDictionary } from '@/lib/i18n/dictionaries';
import { fill } from '@/lib/i18n/format';
import { WithdrawalComplete } from './WithdrawalComplete';
import { CONFIRM_GUARD_MS } from './WithdrawalConfirm';
import { WithdrawalPreview } from './WithdrawalPreview';

const router = vi.hoisted(() => ({ replace: vi.fn(), refresh: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => router }));
vi.mock('@/components/i18n/Link', () => ({
  Link: ({ href, children }: { href: string; children: ReactNode }) => (
    <a href={href}>{children}</a>
  ),
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const PASSWORD = 'FixturePassword1935';
const SERVER_TEXT = '서버 국문 문구';
const WITHDRAWAL = '/api/v1/members/me/withdrawal';
const LIST = '/api/v1/members/me/social-accounts';
const MEMBER = '/api/v1/members/me';
const EMAIL = 'member@example.test';
const LOGOUT = '/api/v1/auth/logout';
const PREVIEW = `GET ${WITHDRAWAL}`;
const RUN = `POST ${WITHDRAWAL}`;

type Reply = Response | Error | Promise<Response>;
const envelope = (
  status: number,
  code: string | null = null,
  dataBody: unknown = null,
  headers: Record<string, string> = {},
) =>
  Response.json(
    {
      dataHeader: {
        success: status < 400,
        resultCode: code,
        resultMessage: code && SERVER_TEXT,
        fieldErrors: null,
      },
      dataBody,
    },
    { status, headers },
  );
const eligible = (extra: object = { enabled: true }) =>
  envelope(200, null, { withdrawable: true, blockers: [], socialProviders: [], ...extra });
const list = (passwordEnabled: boolean, ...providers: string[]) =>
  envelope(200, null, { passwordEnabled, providers });
const member = (memberId = '1935', email = EMAIL) =>
  envelope(200, null, { memberId, email, name: '시험 회원', phone: null, marketingAgreed: false });
const withdrawn = () => envelope(200, null, { withdrawnAt: '2026-12-28T00:00:00Z' });

/** `메서드 경로` 별로 순서대로 답한다. 남은 답이 없는 요청은 시험을 실패시킨다 */
let replies: Record<string, Reply[]>;
let requests: { key: string; body: string | null }[];
/** 탈퇴 요청이 실은 회원 아이디 */
let sentMembers: (string | null)[];
const count = (key: string) => requests.filter((request) => request.key === key).length;
const logged: unknown[][] = [];
let container: HTMLDivElement;
let root: Root;

const mount = (locale: Locale, node: ReactNode = <WithdrawalPreview />) =>
  act(async () =>
    root.render(
      <LocaleProvider
        locale={locale}
        prefix={locale === 'en' ? '/en' : ''}
        dict={getDictionary(locale)}
      >
        {node}
      </LocaleProvider>,
    ),
  );

const buttons = (scope: ParentNode = container) => [...scope.querySelectorAll('button')];
const findButton = (name: string, scope?: ParentNode) => {
  const found = buttons(scope).find((item) => item.textContent === name);
  if (!found) throw new Error(`버튼이 없다: ${name}`);
  return found;
};
/** 실제 누름처럼 초점을 옮기고 누른다 */
const press = (name: string, scope?: ParentNode) =>
  act(async () => {
    findButton(name, scope).focus();
    findButton(name, scope).click();
  });
const dialog = () => container.querySelector('dialog');
const passwordInput = () => container.querySelector<HTMLInputElement>('input[type="password"]');
const type = (value: string) =>
  act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(
      passwordInput(),
      value,
    );
    passwordInput()!.dispatchEvent(new Event('input', { bubbles: true }));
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
    passwordInput()?.value,
    router.replace.mock.calls,
    requests.filter(({ key }) => key !== RUN),
  ]);
  expect(seen).not.toContain(PASSWORD);
}

beforeEach(() => {
  replies = {};
  requests = [];
  sentMembers = [];
  logged.length = 0;
  markWithdrawalResult(null);
  for (const method of ['log', 'info', 'warn', 'error', 'debug'] as const) {
    vi.spyOn(console, method).mockImplementation((...args) => void logged.push(args));
  }
  router.replace.mockReset();
  router.refresh.mockReset();
  // jsdom 에 없는 네이티브 모달 열기 · 닫기만 대신한다
  Object.assign(HTMLDialogElement.prototype, {
    showModal(this: HTMLDialogElement) {
      this.open = true;
    },
    close(this: HTMLDialogElement) {
      this.open = false;
      this.dispatchEvent(new Event('close'));
    },
  });
  vi.stubGlobal('fetch', async (input: RequestInfo | URL, init?: RequestInit) => {
    const key = `${init?.method ?? 'GET'} ${String(input)}`;
    requests.push({ key, body: typeof init?.body === 'string' ? init.body : null });
    if (key === RUN) sentMembers.push(new Headers(init?.headers).get(WITHDRAWAL_MEMBER_HEADER));
    const reply = replies[key]?.shift();
    if (!reply) throw new Error(`답이 없는 요청: ${key}`);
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
  expect(logged).toEqual([]);
});

describe.each(['ko', 'en'] as const)('회원 탈퇴 실행 (%s)', (locale) => {
  const dict = getDictionary(locale);
  const t = dict.account.withdrawal;
  const { run } = t;
  const prefix = locale === 'en' ? '/en' : '';
  const loginPath = `${prefix}/login?next=${encodeURIComponent('/mypage/profile')}`;
  const providers = dict.auth.socialLink.providers;

  /** 가능 여부를 확인하고 탈퇴 단계를 연다 */
  async function open(...accounts: Response[]) {
    replies[PREVIEW] ??= [eligible()];
    replies[`GET ${MEMBER}`] ??= accounts.map(() => member());
    replies[`GET ${LIST}`] = accounts;
    await mount(locale);
    await press(t.check);
    await press(run.start);
  }
  /** 본인 확인을 적고 마지막 확인을 연다 */
  async function ask() {
    if (passwordInput()) await type(PASSWORD);
    await press(run.submit);
  }
  /** 비밀번호 계정으로 끝까지 보낸다 */
  async function withdrawWith(reply: Reply, ...accounts: Response[]) {
    replies[RUN] = [reply];
    await open(...(accounts.length ? accounts : [list(true)]));
    await ask();
    await press(run.confirmSubmit);
  }

  it.each([
    ['없음', {}],
    ['false', { enabled: false }],
    ['문자열', { enabled: 'true' }],
  ])('enabled 가 정확히 true 가 아니면 지금 화면 그대로다 (%s)', async (_case, extra) => {
    replies[PREVIEW] = [eligible(extra)];
    await mount(locale);
    await press(t.check);
    expect(container.querySelector('section')!.textContent).toBe(
      t.title + t.description + t.check + t.eligible,
    );
    expect(buttons().map((item) => item.textContent)).toEqual([t.check]);
  });

  it('비밀번호 계정: 안내 → 비밀번호 → 한 번 더 확인 → 완료 화면', async () => {
    const changes: string[] = [];
    onTestFinished(
      watchSessionChanges((change) => {
        changes.push(`${change}:${router.replace.mock.calls.length}`);
      }),
    );
    replies[RUN] = [withdrawn()];
    await open(list(true, 'kakao', 'naver'));

    expect(document.activeElement?.textContent).toBe(run.title);
    const submitButton = findButton(run.submit);
    const notes = document.getElementById(submitButton.getAttribute('aria-describedby')!)!;
    expect(notes.textContent).toContain(run.intro);
    expect([...notes.querySelectorAll('li')].map((item) => item.textContent)).toEqual([
      ...run.warnings,
      fill(run.providerWarning, { provider: providers.kakao }),
      fill(run.providerWarning, { provider: providers.naver }),
    ]);
    expect(notes.textContent).toContain(run.passwordNote);
    // 탈퇴할 계정을 폼과 마지막 확인에 보인다
    expect(notes.textContent).toContain(`${run.target}: ${EMAIL}`);
    const reset = [...container.querySelectorAll('a')].find(
      (item) => item.textContent === dict.auth.passwordReset.forgot,
    )!;
    expect(reset.getAttribute('href')).toBe('/password-reset/request');
    expect(container.textContent).toContain(run.resetNote);
    expect(container.querySelector('form')!.getAttribute('method')).toBe('post');
    expect(passwordInput()!.hasAttribute('name')).toBe(false);
    expect(passwordInput()!.autocomplete).toBe('current-password');

    await ask();
    // 아직 보내지 않는다
    expect(count(RUN)).toBe(0);
    expect(dialog()!.open).toBe(true);
    expect(dialog()!.textContent).toContain(run.confirmTitle);
    expect(document.getElementById(dialog()!.getAttribute('aria-describedby')!)!.textContent).toBe(
      `${run.confirmText}${run.target}: ${EMAIL}`,
    );
    expect(document.activeElement).toBe(findButton(run.cancel, dialog()!));

    await press(run.confirmSubmit);
    expect(requests.at(-1)).toEqual({
      key: RUN,
      body: JSON.stringify({ currentPassword: PASSWORD }),
    });
    expect(count(`POST ${LOGOUT}`)).toBe(0);
    expect(router.replace.mock.calls).toEqual([[`${prefix}/withdrawal/complete`]]);
    // 다른 화면에는 주소를 바꾼 뒤에 알린다
    expect(changes).toEqual(['changing:0', 'changed:1']);
    expect(router.refresh).toHaveBeenCalledOnce();
    expect(recentWithdrawalResult()).toBe('withdrawn');
    expect(sentMembers).toEqual(['1935']);
    expectNoPassword();
  });

  it.each([
    [['naver'], fill(run.signUpLogin, { provider: providers.naver })],
    [[], run.anyLogin],
  ])(
    '간편 로그인 전용 계정: 비밀번호 칸 없이 방금 로그인해야 한다고 알린다 (%j)',
    async (linked, login) => {
      replies[RUN] = [withdrawn()];
      await open(list(false, ...linked));
      expect(passwordInput()).toBeNull();
      expect(container.textContent).toContain(fill(run.recentLogin, { login }));
      expect(container.textContent).not.toContain(run.passwordNote);
      expect(container.textContent).not.toContain(run.resetNote);
      expect(container.textContent).toContain(`${run.target}: ${EMAIL}`);
      await ask();
      await press(run.confirmSubmit);
      expect(requests.at(-1)).toEqual({ key: RUN, body: '{}' });
      expect(router.replace).toHaveBeenCalledWith(`${prefix}/withdrawal/complete`);
    },
  );

  it('두 번 눌러도 한 번만 보내고, 보내는 동안 닫히지 않는다', async () => {
    let complete!: (response: Response) => void;
    replies[RUN] = [new Promise((resolve) => (complete = resolve)), withdrawn()];
    await open(list(true));
    await ask();
    const confirmButton = findButton(run.confirmSubmit);
    await act(async () => {
      // 다시 그려지기 전의 연속 누름
      confirmButton.click();
      confirmButton.click();
    });
    await press(run.confirmSubmit);
    expect(count(RUN)).toBe(1);
    expect(dialog()!.querySelector('[role="status"]')!.textContent).toBe(run.submitting);
    expect(passwordInput()!.value).toBe('');

    await press(run.cancel, dialog()!);
    const cancelEvent = new Event('cancel', { cancelable: true });
    const escape = new KeyboardEvent('keydown', { key: 'Escape', cancelable: true, bubbles: true });
    await act(async () => {
      dialog()!.dispatchEvent(cancelEvent);
      confirmButton.dispatchEvent(escape);
      // 브라우저가 그래도 닫으면 다시 연다
      dialog()!.close();
    });
    expect([cancelEvent.defaultPrevented, escape.defaultPrevented]).toEqual([true, true]);
    expect(dialog()!.open).toBe(true);
    await act(async () => container.querySelector('form')!.requestSubmit());
    expect(count(RUN)).toBe(1);

    await act(async () => complete(withdrawn()));
    expect(router.replace).toHaveBeenCalledOnce();
  });

  it('확인을 취소하면 보내지 않고 비밀번호를 비우며 초점이 돌아간다', async () => {
    await open(list(true));
    await ask();
    await press(run.cancel, dialog()!);
    expect(dialog()).toBeNull();
    expect(count(RUN)).toBe(0);
    expect(passwordInput()!.value).toBe('');
    expect(document.activeElement).toBe(findButton(run.submit));

    // 칸에서 바로 제출했으면 그 칸으로
    await type(PASSWORD);
    await act(async () => {
      passwordInput()!.focus();
      container.querySelector('form')!.requestSubmit();
    });
    await press(run.cancel, dialog()!);
    expect(document.activeElement).toBe(passwordInput());

    // 화면을 떠나면 비우고, 단계를 취소하면 연 버튼으로 돌아간다
    await type(PASSWORD);
    await act(async () => window.dispatchEvent(new Event('pagehide')));
    expect(passwordInput()!.value).toBe('');
    await press(run.cancel);
    expect(container.querySelector('form')).toBeNull();
    expect(document.activeElement).toBe(findButton(run.start));
    expectNoPassword();
  });

  it.each([
    ['AUTH_058', () => envelope(400, 'AUTH_058')],
    [
      'AUTH_105',
      () =>
        Response.json(
          {
            dataHeader: {
              success: false,
              resultCode: 'AUTH_105',
              resultMessage: SERVER_TEXT,
              fieldErrors: [{ code: 'AUTH_105', field: 'currentPassword', message: SERVER_TEXT }],
            },
            dataBody: null,
          },
          { status: 400 },
        ),
    ],
  ])('%s 는 비밀번호 칸의 오류이고 다시 보낼 수 있다', async (code, reply) => {
    await withdrawWith(reply());
    expect(dialog()).toBeNull();
    const input = passwordInput()!;
    expect(input.getAttribute('aria-invalid')).toBe('true');
    expect(document.getElementById(input.getAttribute('aria-describedby')!)!.textContent).toBe(
      run.errors[code],
    );
    expect(document.activeElement).toBe(input);
    expect(container.textContent).not.toContain(SERVER_TEXT);
    expectNoPassword();

    replies[RUN] = [withdrawn()];
    await ask();
    await press(run.confirmSubmit);
    expect(count(RUN)).toBe(2);
    expect(router.replace).toHaveBeenCalledOnce();
  });

  it('AUTH_073 은 가입한 간편 로그인으로 다시 로그인하게 한다', async () => {
    replies[`POST ${LOGOUT}`] = [envelope(200)];
    await withdrawWith(envelope(400, 'AUTH_073'), list(false, 'kakao'));
    expect(document.activeElement?.textContent).toBe(run.reloginTitle);
    expect(container.querySelector('[role="alert"]')!.textContent).toBe(
      fill(run.relogin, { login: fill(run.signUpLogin, { provider: providers.kakao }) }),
    );
    expect(count(`POST ${LOGOUT}`)).toBe(0);
    await press(run.reloginSubmit);
    expect(count(`POST ${LOGOUT}`)).toBe(1);
    expect(router.replace.mock.calls).toEqual([[loginPath]]);
  });

  it('AUTH_072 는 미리보기를 다시 읽어 막는 사유를 보인다', async () => {
    replies[PREVIEW] = [
      eligible(),
      envelope(200, null, {
        withdrawable: false,
        blockers: [{ reason: { code: 'ORDER_IN_PROGRESS' }, count: 2 }],
        enabled: true,
      }),
    ];
    await withdrawWith(envelope(409, 'AUTH_072'));
    expect(count(PREVIEW)).toBe(2);
    expect(document.activeElement?.textContent).toBe(run.blocked);
    expect(container.querySelector('[role="status"]')!.textContent).toContain(
      t.blockers.ORDER_IN_PROGRESS.name,
    );
    expect(container.querySelector('form')).toBeNull();
    expect(buttons().map((item) => item.textContent)).toEqual([t.check]);
  });

  it('AUTH_072 뒤에 다시 읽지 못하면 확인할 수 없다고 한다', async () => {
    replies[PREVIEW] = [eligible(), envelope(503, 'AUTH_065')];
    await withdrawWith(envelope(409, 'AUTH_072'));
    expect(container.textContent).toContain(run.blocked);
    expect(container.textContent).toContain(t.unavailable);
    expect(buttons().map((item) => item.textContent)).toEqual([t.retry]);
  });

  it('AUTH_071 은 기능이 꺼졌다고 알리고 탈퇴 단계를 닫는다', async () => {
    await withdrawWith(envelope(503, 'AUTH_071'));
    expect(document.activeElement?.textContent).toBe(run.disabled);
    expect(container.textContent).not.toContain(t.eligible);
    expect(buttons().map((item) => item.textContent)).toEqual([t.check]);
    // 안내가 다음 확인까지 남지 않는다
    replies[PREVIEW] = [eligible({})];
    await press(t.check);
    expect(container.textContent).not.toContain(run.disabled);
  });

  it('AUTH_004 는 계정 종류를 다시 읽고 처음부터 시작한다', async () => {
    await withdrawWith(envelope(409, 'AUTH_004'), list(true), list(false, 'kakao'));
    expect(count(`GET ${LIST}`)).toBe(2);
    expect(container.querySelector('[role="alert"]')!.textContent).toBe(run.accountChanged);
    expect(document.activeElement?.textContent).toBe(run.title);
    expect(dialog()).toBeNull();
    expect(passwordInput()).toBeNull();
    // 새로 읽은 계정 종류로 보낼 수 있다
    replies[RUN] = [withdrawn()];
    await ask();
    await press(run.confirmSubmit);
    expect(requests.at(-1)?.body).toBe('{}');
  });

  it.each([
    [409, 'AUTH_074', run.errors.AUTH_074],
    [503, 'AUTH_060', run.errors.AUTH_060],
    [503, 'AUTH_065', run.errors.AUTH_065],
    [403, 'SECURITY_005', run.failed],
  ])('%i %s 는 단계에 남아 알린다', async (status, code, message) => {
    await withdrawWith(envelope(status, code));
    const alert = container.querySelector('[role="alert"]')!;
    expect(alert.textContent).toBe(message);
    expect(document.activeElement).toBe(alert.parentElement);
    expect(findButton(run.submit).disabled).toBe(false);
    expect(container.textContent).not.toContain(SERVER_TEXT);
    expectNoPassword();
  });

  it.each(['AUTH_059', 'GATEWAY_006'])('요청 제한 %s 은 버튼을 잠시 막는다', async (code) => {
    await withdrawWith(envelope(429, code, null, { 'retry-after': '20' }));
    expect(container.querySelector('[role="alert"]')!.textContent).toContain(
      dict.auth.rateLimit.reasons[code] ?? dict.auth.rateLimit.other,
    );
    expect(findButton(run.submit).disabled).toBe(true);
  });

  it.each([
    ['연결 끊김', () => new TypeError('down')],
    ['401', () => envelope(401, 'AUTH_011')],
    ['404', () => envelope(404, 'AUTH_003')],
    ['AUTH_075', () => envelope(500, 'AUTH_075')],
    ['AUTH_013', () => envelope(503, 'AUTH_013')],
    ['BFF_002', () => envelope(503, 'BFF_002')],
    ['모양이 다른 200', () => envelope(200, null, {})],
    ['봉투 아님', () => new Response('ok')],
  ])('결과를 모르면 다시 보내지 않고 다시 로그인해 확인하게 한다 (%s)', async (_case, reply) => {
    // 로그아웃이 실패해도 보낸다
    replies[`POST ${LOGOUT}`] = [new TypeError('down')];
    await withdrawWith(reply());
    expect(document.activeElement?.textContent).toBe(run.unknownTitle);
    expect(container.querySelector('[role="alert"]')!.textContent).toBe(run.unknown.join(''));
    expect(buttons().map((item) => item.textContent)).toEqual([run.checkAgain]);
    expect(router.replace).not.toHaveBeenCalled();
    expect(recentWithdrawalResult()).toBeNull();
    expectNoPassword();

    await press(run.checkAgain);
    expect(count(RUN)).toBe(1);
    expect(router.replace.mock.calls).toEqual([[loginPath]]);
  });

  it('30초 안에 응답이 없으면 결과를 모른다', async () => {
    replies[RUN] = [new Promise(() => {})];
    await open(list(true));
    await ask();
    vi.useFakeTimers();
    await press(run.confirmSubmit);
    await act(async () => vi.advanceTimersByTimeAsync(WITHDRAWAL_TIMEOUT_MS - 1));
    expect(container.textContent).not.toContain(run.unknownTitle);
    await act(async () => vi.advanceTimersByTimeAsync(1));
    expect(container.textContent).toContain(run.unknownTitle);
    expect(count(RUN)).toBe(1);
  });

  it('계정 종류를 읽지 못하면 추측하지 않고 다시 읽게 한다', async () => {
    await open(envelope(503, 'BFF_002'), list(false, 'kakao'));
    expect(container.querySelector('form')).toBeNull();
    expect(container.querySelector('[role="alert"]')!.textContent).toBe(dict.account.loadFailed);
    await press(dict.account.reload);
    expect(document.activeElement?.textContent).toBe(run.title);
    expect(container.querySelector('form')).not.toBeNull();
    expect(passwordInput()).toBeNull();
  });

  it('계정 종류를 읽다가 401 이면 다시 로그인하게 한다', async () => {
    await open(envelope(401, 'AUTH_011'));
    expect(container.querySelector('a')!.getAttribute('href')).toBe(
      `/login?next=${encodeURIComponent('/mypage/profile')}`,
    );
  });

  it.each([
    ['회원', () => ({ [`GET ${MEMBER}`]: [envelope(503, 'BFF_002')] })],
    [
      '이메일 없는 회원',
      () => ({ [`GET ${MEMBER}`]: [envelope(200, null, { memberId: '1935' })] }),
    ],
  ])('탈퇴할 계정을 모르면 폼을 열지 않는다 (%s)', async (_case, answers) => {
    Object.assign(replies, answers());
    await open(list(true));
    expect(container.querySelector('form')).toBeNull();
    expect(container.querySelector('[role="alert"]')!.textContent).toBe(dict.account.loadFailed);
    expect(count(`GET ${LIST}`)).toBe(0);
  });

  it('passwordEnabled 가 없으면 비밀번호 계정으로 추측하지 않는다', async () => {
    await open(envelope(200, null, { providers: ['kakao'] }));
    expect(container.querySelector('form')).toBeNull();
    expect(container.querySelector('[role="alert"]')!.textContent).toBe(dict.account.loadFailed);
  });

  it('회원을 읽다가 401 이면 다시 로그인하게 한다', async () => {
    replies[`GET ${MEMBER}`] = [envelope(401, 'AUTH_011')];
    await open(list(true));
    expect(container.querySelector('a')!.textContent).toBe(dict.account.login);
  });

  describe('로그인한 계정이 바뀌었을 수 있으면', () => {
    const show = (persisted: boolean) =>
      act(async () => {
        window.dispatchEvent(Object.assign(new Event('pageshow'), { persisted }));
      });
    /** 다른 탭의 알림 */
    const otherTab = (change: 'changing' | 'changed') =>
      act(async () => {
        const channel = new BroadcastChannel('cf-storefront-session');
        channel.postMessage(change);
        await vi.waitFor(() => expect(heard).toContain(change));
        channel.close();
      });
    let heard: string[];
    beforeEach(() => {
      heard = [];
      onTestFinished(watchSessionChanges((change) => heard.push(change)));
    });
    const expectStopped = () => {
      expect(count(RUN)).toBe(0);
      expect(dialog()).toBeNull();
      expect(container.querySelector('form')).toBeNull();
      expect(document.activeElement?.textContent).toBe(run.sessionChanged);
      expect(container.textContent).not.toContain(t.eligible);
      expect(buttons().map((item) => item.textContent)).toEqual([t.check]);
      expectNoPassword();
    };

    it.each([
      ['다른 탭의 changing', () => otherTab('changing')],
      ['다른 탭의 changed', () => otherTab('changed')],
      ['이 탭의 변경', () => act(async () => announceSessionChange())],
      ['bfcache 복원', () => show(true)],
    ])('폼과 확인 창 모두 보내지 않고 단계를 닫는다 (%s)', async (_case, change) => {
      await open(list(true));
      await type(PASSWORD);
      await change();
      expectStopped();

      heard.length = 0;
      delete replies[`GET ${MEMBER}`];
      replies[PREVIEW] = [eligible()];
      replies[`GET ${LIST}`] = [list(false, 'kakao')];
      replies[`GET ${MEMBER}`] = [member()];
      await press(t.check);
      expect(container.textContent).not.toContain(run.sessionChanged);
      await press(run.start);
      await ask();
      expect(dialog()!.open).toBe(true);
      await change();
      expectStopped();
    });

    it('새로 연 화면(persisted 아님)은 그대로 둔다', async () => {
      await open(list(true));
      await show(false);
      expect(container.querySelector('form')).not.toBeNull();
    });

    it('알림을 받지 못했어도 BFF_008 이면 같은 안내로 간다', async () => {
      await withdrawWith(envelope(409, 'BFF_008'));
      expect(count(RUN)).toBe(1);
      expect(document.activeElement?.textContent).toBe(run.sessionChanged);
      expect(buttons().map((item) => item.textContent)).toEqual([t.check]);
      expectNoPassword();
    });

    it.each([
      ['탈퇴됨', withdrawn, 'withdrawn'],
      ['결과를 모름', () => envelope(500, 'AUTH_075'), 'unknown'],
      ['비밀번호가 다름', () => envelope(400, 'AUTH_058'), 'stopped'],
    ])('보내는 중이면 그 결과를 끝까지 처리한다 (%s)', async (_case, reply, expected) => {
      let answer!: (response: Response) => void;
      await withdrawWith(new Promise((resolve) => (answer = resolve)));
      await otherTab('changed');
      expect(dialog()!.open).toBe(true);
      await act(async () => answer(reply()));
      expect(container.textContent!.includes(run.unknownTitle)).toBe(expected === 'unknown');
      expect(container.textContent!.includes(run.sessionChanged)).toBe(expected === 'stopped');
      expect(router.replace).toHaveBeenCalledTimes(expected === 'withdrawn' ? 1 : 0);
    });

    it('다시 로그인하러 떠나며 스스로 낸 알림에는 멈추지 않는다', async () => {
      replies[`POST ${LOGOUT}`] = [envelope(200)];
      await withdrawWith(envelope(400, 'AUTH_073'), list(false, 'kakao'));
      await press(run.reloginSubmit);
      expect(heard).toEqual(['changing', 'changed']);
      expect(container.textContent).not.toContain(run.sessionChanged);
      expect(router.replace.mock.calls).toEqual([[loginPath]]);
    });
  });

  describe('보내는 중에 화면을 떠나면', () => {
    it.each([
      ['탈퇴됨', withdrawn, 'withdrawn'],
      ['결과를 모름', () => envelope(503, 'BFF_002'), 'unknown'],
      ['비밀번호가 다름', () => envelope(400, 'AUTH_058'), null],
      ['막는 사유', () => envelope(409, 'AUTH_072'), null],
      ['다른 계정', () => envelope(409, 'BFF_008'), null],
    ])('%s', async (_case, reply, expected) => {
      let answer!: (response: Response) => void;
      await withdrawWith(new Promise((resolve) => (answer = resolve)));
      await mount(locale, <p />);
      const before = requests.length;
      await act(async () => answer(reply()));
      expect(recentWithdrawalResult()).toBe(expected);
      expect(router.replace.mock.calls).toEqual(
        expected ? [[`${prefix}/withdrawal/complete`]] : [],
      );
      expect(requests).toHaveLength(before);
    });

    it('이미 확인된 탈퇴를 결과 모름으로 덮지 않는다', async () => {
      let answer!: (response: Response) => void;
      await withdrawWith(new Promise((resolve) => (answer = resolve)));
      await mount(locale, <p />);
      markWithdrawalResult('withdrawn');
      await act(async () => answer(envelope(401, 'AUTH_011')));
      expect(recentWithdrawalResult()).toBe('withdrawn');
      expect(router.replace).not.toHaveBeenCalled();
    });
  });

  it('확인 창이 열린 직후의 포인터 누름은 무시하고 키보드는 바로 받는다', async () => {
    const click = (detail: number) =>
      act(async () => {
        findButton(run.confirmSubmit).dispatchEvent(
          new MouseEvent('click', { bubbles: true, detail }),
        );
      });
    replies[RUN] = [envelope(409, 'AUTH_074'), envelope(409, 'AUTH_074')];
    await open(list(false, 'kakao'));
    vi.useFakeTimers();
    await ask();
    await click(2);
    vi.advanceTimersByTime(CONFIRM_GUARD_MS - 1);
    await click(1);
    expect(count(RUN)).toBe(0);
    expect(dialog()!.open).toBe(true);
    vi.advanceTimersByTime(1);
    await click(1);
    expect(count(RUN)).toBe(1);

    await ask();
    await click(0);
    expect(count(RUN)).toBe(2);
  });

  describe('완료 화면', () => {
    const { complete } = t;
    const title = () => container.querySelector('h1')!.textContent;

    it('주소만 열면 완료라고 하지 않는다', async () => {
      await mount(locale, <WithdrawalComplete signedIn={false} />);
      expect(title()).toBe(complete.neutralTitle);
      expect(container.textContent).toContain(complete.neutral);
      expect(container.textContent).not.toContain(complete.doneTitle);
      expect(container.querySelector('a')!.getAttribute('href')).toBe('/');
    });

    it('방금 탈퇴했을 때만 완료를 알리고, 그 뒤 로그인했으면 로그아웃해도 중립 안내다', async () => {
      markWithdrawalResult('withdrawn');
      await mount(locale, <WithdrawalComplete signedIn={false} />);
      expect(title()).toBe(complete.doneTitle);
      expect(document.activeElement).toBe(container.querySelector('h1'));
      expect(container.textContent).toContain(complete.done);
      await mount(locale, <WithdrawalComplete signedIn />);
      expect(title()).toBe(complete.neutralTitle);
      await mount(locale, <WithdrawalComplete signedIn={false} />);
      expect(title()).toBe(complete.neutralTitle);
    });

    it.each(['withdrawn', 'unknown'] as const)(
      '떠났다가 돌아오면 앞의 결과(%s)를 다시 말하지 않는다',
      async (result) => {
        markWithdrawalResult(result);
        await mount(locale, <WithdrawalComplete signedIn={false} />);
        const shown = container.textContent;
        // 보고 있는 동안에는 다시 그려도 바뀌지 않는다
        await mount(locale, <WithdrawalComplete signedIn={false} />);
        expect(container.textContent).toBe(shown);
        await mount(locale, <p />);
        expect(recentWithdrawalResult()).toBeNull();
        await mount(locale, <WithdrawalComplete signedIn={false} />);
        expect(container.textContent).toBe(
          complete.neutralTitle + complete.neutral + complete.home,
        );
      },
    );

    it.each([true, false])(
      '결과를 모르면 로그인 여부와 상관없이 같은 안내를 보인다 (%s)',
      async (signedIn) => {
        replies[`POST ${LOGOUT}`] = [envelope(200)];
        markWithdrawalResult('unknown');
        await mount(locale, <WithdrawalComplete signedIn={signedIn} />);
        expect(title()).toBe(complete.neutralTitle);
        expect(document.activeElement?.textContent).toBe(run.unknownTitle);
        expect(container.querySelector('[role="alert"]')!.textContent).toBe(run.unknown.join(''));
        expect(container.textContent).not.toContain(complete.neutral);
        await press(run.checkAgain);
        expect(router.replace.mock.calls).toEqual([[loginPath]]);
      },
    );
  });
});
