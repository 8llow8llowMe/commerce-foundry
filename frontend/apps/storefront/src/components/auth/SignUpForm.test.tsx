// @vitest-environment jsdom
import { ApiError } from '@cf/api-client';
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { en } from '@/lib/i18n/dictionaries/en';
import { ko } from '@/lib/i18n/dictionaries/ko';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { SignUpForm, signUpErrors, signedUpLoginPath } from './SignUpForm';

vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn(), refresh: vi.fn() }) }));

const t = ko.auth;

describe('SignUpForm', () => {
  it('새 비밀번호 자동 완성 · 필수 칸 · 약관 체크를 두고, 휴대폰과 마케팅은 선택이다', () => {
    const html = renderToStaticMarkup(<SignUpForm emailVerificationEnabled returnPath="/" />);
    expect(html).toMatch(/<input[^>]*type="email" autoComplete="email"[^>]*name="email"/);
    expect(html.match(/autoComplete="new-password"/g)).toHaveLength(2);
    const input = (name: string) => html.match(new RegExp(`<input[^>]*name="${name}"[^>]*>`))?.[0];
    expect(input('phone')).not.toContain('required');
    for (const name of ['termsOfService', 'privacyPolicy']) {
      expect(input(name)).toContain('type="checkbox"');
      expect(input(name)).toContain('required');
    }
    expect(input('marketing')).not.toContain('required');
    // 이메일 · 비밀번호 · 확인 · 이름 · 필수 동의 두 칸
    expect(html.match(/ required=""/g)).toHaveLength(6);
    expect(html).toContain('href="/login"');
  });

  it('돌아갈 경로가 있으면 로그인 링크에도 실어 보낸다', () => {
    const html = renderToStaticMarkup(
      <SignUpForm emailVerificationEnabled returnPath="/shop?category=1" />,
    );
    expect(html).toContain('href="/login?next=%2Fshop%3Fcategory%3D1"');
  });

  it('간편 가입 버튼은 가입 폼 밖의 일반 버튼이다(필수 입력에 막히지 않고 약관 동의만 먼저 본다)', () => {
    const html = renderToStaticMarkup(<SignUpForm emailVerificationEnabled returnPath="/" />);
    expect(html).toContain(t.social.signUpHeading);
    const formEnd = html.indexOf('</form>');
    expect(html.indexOf(t.social.providers.kakao)).toBeGreaterThan(formEnd);
    expect(html.slice(formEnd).match(/<button type="button"/g)).toHaveLength(2);
  });

  // 가입 화면의 간편 가입은 동의를 담아 가서 동의 화면(AUTH_056)을 거치지 않는다
  it.each([
    ['ko', '', ko],
    ['en', '/en', en],
  ] as const)(
    '간편 가입 버튼 앞에 비밀번호로 먼저 로그인하라는 안내를 누구에게나 둔다 (#1880, %s)',
    (locale, prefix, dict) => {
      const html = renderToStaticMarkup(
        <LocaleProvider locale={locale} prefix={prefix} dict={dict}>
          <SignUpForm emailVerificationEnabled returnPath="/cart" />
        </LocaleProvider>,
      );
      expect(html).toContain(dict.auth.signUp.verification.send);
      expect(html).toContain(dict.auth.signUp.verification.required);
      expect(html).toMatch(/<button type="submit"[^>]*disabled=""/);
      const { social } = dict.auth;
      const notice = html.indexOf(social.signUpMemberNotice);
      const login = html.indexOf(`>${social.consentMemberLogin}</a>`);
      expect(notice).toBeGreaterThan(html.indexOf('</form>'));
      expect(login).toBeGreaterThan(notice);
      expect(html).toMatch(
        new RegExp(
          `<a[^>]*href="${prefix}/login\\?next=%2Fmypage%2Fsocial"[^>]*>${social.consentMemberLogin}</a>`,
        ),
      );
      for (const label of Object.values(social.providers)) {
        expect(html.indexOf(label)).toBeGreaterThan(login);
      }
    },
  );
});

describe('signUpErrors', () => {
  it('검증 오류는 칸마다, 동의 칸은 중첩 경로로 붙인다', () => {
    const cause = new ApiError('validation', 400, 'AUTH_100', null, [
      { code: 'AUTH_103', field: 'email', message: '서버 문구' },
      { code: 'AUTH_111', field: 'agreements.termsOfService', message: '서버 문구' },
      { code: 'AUTH_199', field: 'phone', message: '서버 휴대폰 문구' },
    ]);
    const errors = signUpErrors(cause, t, 'ko');
    expect(errors.email).toEqual(['이메일 형식이 올바르지 않습니다.']);
    expect(errors.termsOfService).toEqual(['이용약관에 동의해야 가입할 수 있습니다.']);
    // 사전에 없는 코드는 서버 문구
    expect(errors.phone).toEqual(['서버 휴대폰 문구']);
    expect(errors.form).toEqual([]);
  });

  it('영문 스토어는 사전에 없는 코드에 서버 국문 문구 대신 범용 영문 문구를 쓴다', () => {
    const field = new ApiError('validation', 400, 'AUTH_100', null, [
      { code: 'AUTH_199', field: 'phone', message: '서버 국문 문구' },
    ]);
    expect(signUpErrors(field, en.auth, 'en').phone).toEqual([en.auth.fieldInvalid]);
    expect(signUpErrors(field, t, 'ko').phone).toEqual(['서버 국문 문구']);

    // AUTH_002 문구가 사전에 없어도 이메일 칸에 서버 국문이 새지 않는다
    const missing = { ...en.auth, errors: {} as Record<string, string> };
    const duplicate = new ApiError('conflict', 409, 'AUTH_002', '서버 국문 문구');
    expect(signUpErrors(duplicate, missing, 'en').email).toEqual([en.auth.fieldInvalid]);
    expect(signUpErrors(duplicate, { ...t, errors: {} }, 'ko').email).toEqual(['서버 국문 문구']);
  });

  it('모르는 칸의 검증 오류는 폼 위 다시 시도 안내를 함께 낸다', () => {
    const cause = new ApiError('validation', 400, 'AUTH_100', null, [
      { code: 'AUTH_100', field: 'role', message: '서버 문구' },
    ]);
    expect(signUpErrors(cause, t, 'ko').form).toEqual([t.signUp.failed]);
  });

  it('이메일 중복(409 AUTH_002)은 이메일 칸에 붙인다 — 영문 스토어는 영문 문구', () => {
    const cause = new ApiError('conflict', 409, 'AUTH_002', '이미 가입된 이메일입니다.');
    expect(signUpErrors(cause, t, 'ko')).toMatchObject({
      email: ['이미 가입된 이메일입니다.'],
      form: [],
    });
    expect(signUpErrors(cause, en.auth, 'en').email).toEqual(['This email is already registered.']);
  });

  it('가입 시도 제한(429 AUTH_041)은 남은 시간을 담은 전용 안내다', () => {
    const cause = new ApiError('rateLimited', 429, 'AUTH_041', null, [], 120);
    expect(signUpErrors(cause, t, 'ko')).toMatchObject({
      form: ['가입 시도가 너무 많습니다. 2분 뒤에 다시 시도해 주세요.'],
      email: [],
    });
  });

  it('연결 실패 · 일시 장애 · 예상 밖 오류는 다시 시도 안내 한 문구', () => {
    for (const cause of [
      new ApiError('network', null, null, null),
      new ApiError('unavailable', 503, 'BFF_002', null),
      new Error('boom'),
    ]) {
      expect(signUpErrors(cause, t, 'ko')).toMatchObject({ form: [t.signUp.failed], email: [] });
    }
  });
});

describe('signedUpLoginPath', () => {
  const result = { signedIn: false, loginRateLimit: null };

  it('자동 로그인을 못 했으면 가입 완료 안내와 돌아갈 경로를 싣는다', () => {
    expect(signedUpLoginPath(result, '/')).toBe('/login?signedUp=1');
    expect(signedUpLoginPath(result, '/cart')).toBe('/login?signedUp=1&next=%2Fcart');
  });

  it('자동 로그인이 요청 제한이면 Retry-After 초(모르면 빈 값)와 코드를 싣는다', () => {
    expect(
      signedUpLoginPath(
        { ...result, loginRateLimit: { code: 'AUTH_040', retryAfterSec: 840 } },
        '/',
      ),
    ).toBe('/login?signedUp=1&limited=840&reason=AUTH_040');
    expect(
      signedUpLoginPath({ ...result, loginRateLimit: { code: null, retryAfterSec: null } }, '/'),
    ).toBe('/login?signedUp=1&limited=');
  });
});

describe('email verification interaction', () => {
  const fetchMock = vi.fn<typeof fetch>();
  let host: HTMLDivElement;
  let root: Root;
  const lookup = (name: string) => host.querySelector<HTMLInputElement>(`input[name="${name}"]`)!;
  const submit = () => host.querySelector<HTMLButtonElement>('button[type=submit]')!;
  const button = (label: string) =>
    [...host.querySelectorAll('button')].find((item) => item.textContent === label)!;
  const type = (name: string, value: string) =>
    act(() => {
      const input = lookup(name);
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, value);
      input.dispatchEvent(new Event('input', { bubbles: true }));
    });
  const reply = (status: number, body: unknown, code?: string) =>
    Response.json(
      {
        dataHeader: { success: code === undefined, resultCode: code ?? null, resultMessage: null },
        dataBody: body,
      },
      { status },
    );

  beforeEach(() => {
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    vi.stubGlobal('fetch', fetchMock.mockReset());
    host = document.createElement('div');
    document.body.append(host);
    root = createRoot(host);
  });

  afterEach(() => {
    act(() => root.unmount());
    host.remove();
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it.each([
    ['ko', '', ko],
    ['en', '/en', en],
  ] as const)('submits the legacy form without a proof (%s)', async (locale, prefix, dict) => {
    await act(() =>
      root.render(
        <LocaleProvider locale={locale} prefix={prefix} dict={dict}>
          <SignUpForm emailVerificationEnabled={false} returnPath="/" />
        </LocaleProvider>,
      ),
    );
    expect(host.textContent).not.toContain(dict.auth.signUp.verification.send);
    expect(host.textContent).toContain(dict.auth.social.signUpHeading);
    expect(submit().disabled).toBe(false);
    await type('email', 'legacy@example.test');
    await type('password', 'fixture-pass123');
    await type('passwordConfirm', 'fixture-pass123');
    await type('name', 'Sample shopper');
    await act(() => {
      lookup('termsOfService').click();
      lookup('privacyPolicy').click();
    });
    fetchMock.mockResolvedValueOnce(reply(201, { signedIn: true }));
    await act(async () => submit().click());
    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [path, options] = fetchMock.mock.calls[0]!;
    expect(path).toBe('/api/v1/auth/sign-up');
    const body = JSON.parse(String(options?.body));
    expect(body).not.toHaveProperty('emailVerificationToken');
    expect(body.agreements).toEqual({
      termsOfService: true,
      privacyPolicy: true,
      marketing: false,
    });
  });

  it('ignores a delayed proof after the email changes, prevents duplicates and preserves entered fields', async () => {
    const copy = en.auth.signUp.verification;
    await act(() =>
      root.render(
        <LocaleProvider locale="en" prefix="/en" dict={en}>
          <SignUpForm emailVerificationEnabled returnPath="/" />
        </LocaleProvider>,
      ),
    );
    await type('email', 'first@example.test');
    await type('name', 'Sample shopper');
    await act(() => lookup('termsOfService').click());
    expect(submit().disabled).toBe(true);
    fetchMock.mockResolvedValueOnce(reply(202, null));
    await act(async () => {
      const send = button(copy.send);
      send.click();
      send.click();
    });
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(document.activeElement).toBe(lookup('emailVerificationCode'));
    await type('emailVerificationCode', '123456');

    let resolveProof!: (result: Response) => void;
    fetchMock.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          resolveProof = resolve;
        }),
    );
    await act(() => button(copy.verify).click());
    await type('email', 'second@example.test');
    await act(async () => {
      resolveProof(reply(200, { emailVerificationToken: 'old-proof', expiresIn: 300 }));
    });

    expect(submit().disabled).toBe(true);
    expect(host.textContent).not.toContain(copy.verified);
    expect(lookup('name').value).toBe('Sample shopper');
    expect(lookup('termsOfService').checked).toBe(true);
  });

  it('honors resend Retry-After while keeping confirmation of the current code available', async () => {
    vi.useFakeTimers();
    const copy = ko.auth.signUp.verification;
    await act(() => root.render(<SignUpForm emailVerificationEnabled returnPath="/" />));
    await type('email', 'sample@example.test');
    const limited = reply(429, null, 'AUTH_041');
    limited.headers.set('Retry-After', '90');
    fetchMock
      .mockResolvedValueOnce(reply(202, null))
      .mockResolvedValueOnce(limited)
      .mockResolvedValueOnce(reply(200, { emailVerificationToken: 'valid-proof', expiresIn: 300 }));
    await act(async () => {
      button(copy.send).click();
    });
    await act(async () => {
      button(copy.resend).click();
    });
    expect(button(copy.resend).disabled).toBe(true);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(61_000);
    });
    expect(button(copy.resend).disabled).toBe(true);
    await type('emailVerificationCode', '123456');
    expect(button(copy.verify).disabled).toBe(false);
    await act(async () => {
      button(copy.verify).click();
    });
    expect(submit().disabled).toBe(false);
  });

  it('reports a rejected code and expires a verified email without clearing the rest of the form', async () => {
    vi.useFakeTimers();
    const copy = ko.auth.signUp.verification;
    await act(() => root.render(<SignUpForm emailVerificationEnabled returnPath="/" />));
    await type('email', 'sample@example.test');
    await type('name', '테스트 고객');
    fetchMock
      .mockResolvedValueOnce(reply(202, null))
      .mockResolvedValueOnce(reply(400, null, 'AUTH_079'))
      .mockResolvedValueOnce(reply(202, null))
      .mockResolvedValueOnce(reply(200, { emailVerificationToken: 'valid-proof', expiresIn: 1 }));
    await act(async () => {
      button(copy.send).click();
    });
    await type('emailVerificationCode', '000000');
    await act(async () => {
      button(copy.verify).click();
    });
    const code = lookup('emailVerificationCode');
    expect(code.getAttribute('aria-invalid')).toBe('true');
    expect(document.getElementById(code.getAttribute('aria-describedby')!)?.textContent).toBe(
      copy.invalidCode,
    );
    await act(async () => {
      button(copy.resend).click();
    });
    expect(lookup('emailVerificationCode').value).toBe('');
    await type('emailVerificationCode', '123456');
    await act(async () => {
      button(copy.verify).click();
    });
    expect(submit().disabled).toBe(false);
    expect(document.activeElement).toBe(lookup('password'));
    await act(async () => {
      await vi.advanceTimersByTimeAsync(1000);
    });
    expect(submit().disabled).toBe(true);
    expect(host.textContent).toContain(copy.expired);
    expect(lookup('name').value).toBe('테스트 고객');
  });
});
