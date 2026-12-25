import { ApiError } from '@cf/api-client';
import { describe, expect, it, vi } from 'vitest';
import { en } from '@/lib/i18n/dictionaries/en';
import { ko } from '@/lib/i18n/dictionaries/ko';
import {
  openResetInLocale,
  readResetHash,
  RESET_HASH_SCRIPT,
  resetFailure,
  resetRequestFailure,
  socialAccountsUnlinked,
  syncRouterAddress,
  takeResetToken,
} from './password-reset';

const TOKEN = 'A'.repeat(43);
const SERVER_TEXT = '서버 국문 문구';

describe('토큰 읽기', () => {
  it('base64url 43자만 토큰으로 본다. token 자리가 없으면 null, 모양이 다르면 token 이 null 이다', () => {
    expect(readResetHash(`#token=${TOKEN}`)).toEqual({ token: TOKEN });
    expect(readResetHash(`#x=1&token=${TOKEN}`)).toEqual({ token: TOKEN });
    for (const hash of ['', '#', '#main', `#${TOKEN}`]) expect(readResetHash(hash)).toBeNull();
    for (const value of [
      '',
      'cut-off',
      `${TOKEN}A`,
      `${'A'.repeat(42)}!`,
      `${'A'.repeat(42)}%0A`,
    ]) {
      expect(readResetHash(`#token=${value}`)).toEqual({ token: null });
    }
  });

  const windowAt = (hash: string, search = '') => ({
    location: { hash, pathname: '/en/password-reset', search },
    history: { state: { __NA: true }, replaceState: vi.fn() },
  });

  it('읽은 자리에서 주소를 지운다 — 기록을 늘리지 않고 history 상태를 지킨다', () => {
    const target = windowAt(`#token=${TOKEN}`, '?utm_source=x');
    expect(takeResetToken(target)).toEqual({ token: TOKEN });
    expect(target.history.replaceState).toHaveBeenCalledExactlyOnceWith(
      { __NA: true },
      '',
      '/en/password-reset?utm_source=x',
    );
  });

  it('query 로 온 토큰과 다른 fragment 는 읽지도 지우지도 않는다', () => {
    for (const target of [windowAt('', `?token=${TOKEN}`), windowAt('#main')]) {
      expect(takeResetToken(target)).toBeNull();
      expect(target.history.replaceState).not.toHaveBeenCalled();
    }
  });

  it('이른 스크립트가 떼어 둔 값을 한 번 읽고 지운다. 주소에 새 토큰이 있으면 그것이 먼저다', () => {
    const early = { ...windowAt(''), __cfResetHash: `#token=${TOKEN}` };
    expect(takeResetToken(early)).toEqual({ token: TOKEN });
    expect(early).not.toHaveProperty('__cfResetHash');
    expect(takeResetToken(early)).toBeNull();

    const newer = 'B'.repeat(43);
    const both = { ...windowAt(`#token=${newer}`), __cfResetHash: `#token=${TOKEN}` };
    expect(takeResetToken(both)).toEqual({ token: newer });
    expect(both).not.toHaveProperty('__cfResetHash');
  });

  it('이른 스크립트는 token fragment 만 떼고 주소를 지운다', () => {
    const run = (hash: string) => {
      const target = windowAt(hash, '?a=1');
      const scope: { __cfResetHash?: string } = {};
      new Function('window', 'location', 'history', RESET_HASH_SCRIPT)(
        scope,
        target.location,
        target.history,
      );
      return { scope, written: target.history.replaceState.mock.calls };
    };
    expect(run(`#token=${TOKEN}`)).toEqual({
      scope: { __cfResetHash: `#token=${TOKEN}` },
      written: [[null, '', '/en/password-reset?a=1']],
    });
    expect(run('#main')).toEqual({ scope: {}, written: [] });
  });

  it('라우터 주소 맞추기는 라우터 상태가 아닌 값(null)으로 부른다. 그 사이 새 토큰이 왔으면 건드리지 않는다', () => {
    const target = windowAt('#main', '?a=1');
    syncRouterAddress(target);
    expect(target.history.replaceState).toHaveBeenCalledExactlyOnceWith(
      null,
      '',
      '/en/password-reset?a=1#main',
    );
    const pending = windowAt(`#token=${TOKEN}`);
    syncRouterAddress(pending);
    expect(pending.history.replaceState).not.toHaveBeenCalled();
  });
});

describe('언어 전환', () => {
  it('토큰을 fragment 로만 붙여 replace 한다', () => {
    const replace = vi.fn();
    const at = (pathname: string, search = '') => ({ pathname, search, replace });
    openResetInLocale(at('/password-reset', '?a=1'), '', { origin: '', prefix: '/en' }, TOKEN);
    openResetInLocale(at('/en/password-reset'), '/en', { origin: '', prefix: '' }, TOKEN);
    openResetInLocale(
      at('/password-reset'),
      '',
      { origin: 'https://en.example.com', prefix: '' },
      TOKEN,
    );
    expect(replace.mock.calls).toEqual([
      [`/en/password-reset?a=1#token=${TOKEN}`],
      [`/password-reset#token=${TOKEN}`],
      [`https://en.example.com/password-reset#token=${TOKEN}`],
    ]);
  });
});

describe('완료 응답', () => {
  it.each([
    [null, false],
    [{}, false],
    [{ socialAccountsUnlinked: false }, false],
    [{ socialAccountsUnlinked: null }, false],
    [{ socialAccountsUnlinked: 'true' }, false],
    [{ socialAccountsUnlinked: 1 }, false],
    ['true', false],
    [{ socialAccountsUnlinked: true }, true],
  ])('%j → %s', (dataBody, expected) => {
    expect(socialAccountsUnlinked(dataBody)).toBe(expected);
  });
});

describe.each([
  ['ko', ko.auth],
  ['en', en.auth],
] as const)('실패 → 화면 (%s)', (locale, t) => {
  const reset = (cause: unknown) => resetFailure(cause, t, locale);
  const request = (cause: unknown) => resetRequestFailure(cause, t, locale);
  const form = (message: string | undefined) => ({
    kind: 'errors',
    errors: { form: [message], field: [] },
  });

  it('링크를 쓸 수 없는 코드는 원인을 나누지 않는다', () => {
    expect(reset(new ApiError('server', 400, 'AUTH_066', SERVER_TEXT))).toEqual({ kind: 'spent' });
    expect(reset(new ApiError('conflict', 409, 'AUTH_069', SERVER_TEXT))).toEqual({
      kind: 'spent',
    });
    expect(
      reset(
        new ApiError('validation', 400, 'COMMON_001', SERVER_TEXT, [
          { field: 'token', code: 'AUTH_166', message: SERVER_TEXT },
        ]),
      ),
    ).toEqual({ kind: 'spent' });
  });

  it('꺼짐은 disabled, 저장소 장애 · 요청 제한 · 그 밖의 거절은 폼에 남는다', () => {
    const off = new ApiError('unavailable', 503, 'AUTH_068', SERVER_TEXT);
    expect(reset(off)).toEqual({ kind: 'disabled' });
    expect(request(off)).toEqual({ kind: 'disabled' });

    const store = new ApiError('unavailable', 503, 'AUTH_013', SERVER_TEXT);
    expect(reset(store)).toEqual(form(t.passwordReset.storeUnavailable));
    expect(request(store)).toEqual(form(t.passwordReset.requestFailed));

    const limited = new ApiError('rateLimited', 429, 'AUTH_067', SERVER_TEXT, [], 840);
    const text = `${t.rateLimit.reasons.AUTH_067} ${locale === 'ko' ? '14분 뒤에 다시 시도해 주세요.' : 'Please try again in 14 min.'}`;
    expect(reset(limited)).toEqual(form(text));
    expect(request(limited)).toEqual(form(text));

    const refused = new ApiError('forbidden', 403, 'BFF_003', SERVER_TEXT);
    expect(reset(refused)).toEqual(form(t.passwordReset.failed));
  });

  it('바뀌었는지 모르는 실패는 unknown 이고, 메일 요청은 다시 시도다', () => {
    for (const cause of [
      new ApiError('network', null, null, null),
      new ApiError('invalidResponse', 200, null, null),
      new ApiError('unavailable', 503, 'BFF_002', SERVER_TEXT),
      new ApiError('unknownOutcome', 502, null, SERVER_TEXT),
      new ApiError('unknownOutcome', 504, null, SERVER_TEXT),
      new ApiError('server', 500, 'COMMON_999', SERVER_TEXT),
      new Error('예상 밖'),
    ]) {
      expect(reset(cause)).toEqual({ kind: 'unknown' });
      expect(request(cause)).toEqual(form(t.passwordReset.requestFailed));
    }
  });

  it('칸 오류는 가입 폼과 같은 문구다. 모르는 코드는 국문만 서버 문구를 쓴다', () => {
    const validation = (field: string, code: string) =>
      new ApiError('validation', 400, code, SERVER_TEXT, [{ field, code, message: SERVER_TEXT }]);
    for (const code of ['AUTH_104', 'AUTH_105', 'AUTH_106']) {
      expect(reset(validation('newPassword', code))).toEqual({
        kind: 'errors',
        errors: { form: [], field: [t.errors[code]] },
      });
    }
    for (const code of ['AUTH_101', 'AUTH_102', 'AUTH_103']) {
      expect(request(validation('email', code))).toEqual({
        kind: 'errors',
        errors: { form: [], field: [t.errors[code]] },
      });
    }
    const unknown = locale === 'ko' ? SERVER_TEXT : t.fieldInvalid;
    expect(reset(validation('newPassword', 'AUTH_199'))).toMatchObject({
      errors: { field: [unknown] },
    });
    expect(request(validation('other', 'AUTH_199'))).toEqual(form(t.passwordReset.requestFailed));
  });
});

it('영문 화면에는 어떤 실패에도 서버 국문이 나오지 않는다', () => {
  const codes = ['AUTH_013', 'AUTH_066', 'AUTH_067', 'AUTH_068', 'AUTH_069', 'AUTH_166', 'X_1'];
  for (const code of codes) {
    for (const [kind, status] of [
      ['server', 400],
      ['conflict', 409],
      ['rateLimited', 429],
      ['unavailable', 503],
      ['validation', 400],
    ] as const) {
      const cause = new ApiError(
        kind,
        status,
        code,
        SERVER_TEXT,
        kind === 'validation'
          ? [
              { field: 'newPassword', code, message: SERVER_TEXT },
              { field: 'email', code, message: SERVER_TEXT },
            ]
          : [],
      );
      const shown = [resetFailure(cause, en.auth, 'en'), resetRequestFailure(cause, en.auth, 'en')];
      expect(JSON.stringify(shown)).not.toMatch(/[가-힣]/);
    }
  }
  expect(JSON.stringify({ ...en.auth.passwordReset, viewInThisLanguage: '' })).not.toMatch(
    /[가-힣]/,
  );
});
