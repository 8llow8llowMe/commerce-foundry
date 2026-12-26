import { ApiError, type ApiErrorKind } from '@cf/api-client';
import { describe, expect, it } from 'vitest';
import { getDictionary } from '@/lib/i18n/dictionaries';
import { en } from '@/lib/i18n/dictionaries/en';
import { ko } from '@/lib/i18n/dictionaries/ko';
import {
  readUnlinkedProvider,
  unlinkFailure,
  unlinkResult,
  unlinkedLoginPath,
} from './social-unlink';

const SERVER_TEXT = '서버 국문 문구';
const failure = (kind: ApiErrorKind, status: number | null, code: string | null = null) =>
  new ApiError(kind, status, code, SERVER_TEXT);

describe('unlinkResult', () => {
  const body = { passwordEnabled: true, providers: ['naver'], sessionsRevoked: true };

  it('sessionsRevoked 가 true 면 해제됐고 로그인이 끊겼다', () => {
    expect(unlinkResult('kakao', body)).toEqual({ kind: 'revoked' });
  });

  it('false 면 연결돼 있지 않았고 남은 연결을 돌려준다', () => {
    expect(unlinkResult('kakao', { ...body, sessionsRevoked: false })).toEqual({
      kind: 'notLinked',
      accounts: { passwordEnabled: true, providers: ['naver'] },
    });
  });

  it('모양이 다르거나 앞뒤가 맞지 않으면 결과를 모른다', () => {
    for (const value of [
      null,
      undefined,
      'ok',
      {},
      { ...body, sessionsRevoked: 'true' },
      { ...body, sessionsRevoked: undefined },
      { sessionsRevoked: false },
      // 연결돼 있지 않았다면서 목록에는 남아 있다
      { ...body, sessionsRevoked: false, providers: ['kakao'] },
    ]) {
      expect(unlinkResult('kakao', value)).toEqual({ kind: 'unknown' });
    }
  });
});

describe.each(['ko', 'en'] as const)('unlinkFailure (%s)', (locale) => {
  const t = getDictionary(locale).auth;
  const { errors, failed } = t.socialLink.unlink;

  it.each([
    ['이미 끊긴 로그인', failure('unauthorized', 401, 'AUTH_011')],
    ['코드 없는 401', failure('unauthorized', 401)],
    ['저장소 장애', failure('unavailable', 503, 'AUTH_013')],
    ['게이트웨이 연결 실패 · 재발급 일시 장애', failure('unavailable', 503, 'BFF_002')],
    ['502', failure('unknownOutcome', 502)],
    ['504', failure('unknownOutcome', 504)],
    ['500', failure('server', 500, 'COMMON_999')],
    ['연결 끊김', failure('network', null)],
    ['봉투가 아닌 200', failure('invalidResponse', 200)],
    ['ApiError 가 아님', new TypeError('x')],
  ])('%s 은(는) 결과를 모른다', (_, cause) => {
    expect(unlinkFailure(cause, t)).toEqual({ kind: 'unknown' });
  });

  it.each([
    ['AUTH_003', 'notFound', 404],
    ['AUTH_004', 'conflict', 409],
    ['AUTH_050', 'server', 400],
    ['AUTH_058', 'server', 400],
    ['AUTH_060', 'unavailable', 503],
    ['AUTH_104', 'server', 400],
  ] as const)('%s 는 해제용 문구로 폼에 남긴다', (code, kind, status) => {
    expect(errors[code]).toBeTruthy();
    expect(unlinkFailure(failure(kind, status, code), t)).toEqual({
      kind: 'error',
      message: errors[code],
    });
  });

  it('AUTH_060 은 연결 문구와 다르다', () => {
    expect(errors.AUTH_060).not.toBe(t.socialLink.errors.AUTH_060);
  });

  it('칸 오류(AUTH_104)도 해제용 문구다', () => {
    const cause = new ApiError('validation', 400, 'COMMON_400', SERVER_TEXT, [
      { field: 'currentPassword', code: 'AUTH_104', message: SERVER_TEXT },
    ]);
    expect(unlinkFailure(cause, t)).toEqual({ kind: 'error', message: errors.AUTH_104 });
  });

  it('AUTH_070 은 전용 계정, 429 는 남은 시간 안내, 없는 코드는 일반 문구다', () => {
    expect(unlinkFailure(failure('conflict', 409, 'AUTH_070'), t)).toEqual({
      kind: 'socialOnly',
      message: errors.AUTH_070,
    });
    const limited = new ApiError('rateLimited', 429, 'AUTH_059', SERVER_TEXT, [], 120);
    const result = unlinkFailure(limited, t);
    expect(result).toMatchObject({ kind: 'error' });
    expect((result as { message: string }).message).toContain(t.rateLimit.reasons.AUTH_059);
    expect((result as { message: string }).message).toContain('2');
    expect(unlinkFailure(failure('server', 400, 'AUTH_999'), t)).toEqual({
      kind: 'error',
      message: failed,
    });
  });
});

it('국문 · 영문 해제 사전은 같은 코드를 갖는다', () => {
  expect(Object.keys(en.auth.socialLink.unlink.errors).sort()).toEqual(
    Object.keys(ko.auth.socialLink.unlink.errors).sort(),
  );
});

describe('로그인 화면으로', () => {
  it('해제한 제공자를 붙이고 연결 화면으로 돌아온다', () => {
    const url = new URL(unlinkedLoginPath('naver'), 'http://site.invalid');
    expect(url.pathname).toBe('/login');
    expect(Object.fromEntries(url.searchParams)).toEqual({
      next: '/mypage/social',
      unlinked: 'naver',
    });
  });

  it('아는 제공자이고 연결 화면으로 돌아갈 때만 읽는다', () => {
    expect(readUnlinkedProvider('kakao', '/mypage/social')).toBe('kakao');
    expect(readUnlinkedProvider('google', '/mypage/social')).toBeNull();
    expect(readUnlinkedProvider(['kakao'], '/mypage/social')).toBeNull();
    expect(readUnlinkedProvider(undefined, '/mypage/social')).toBeNull();
    expect(readUnlinkedProvider('kakao', '/')).toBeNull();
  });
});
