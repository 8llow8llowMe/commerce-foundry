import { describe, expect, it, vi } from 'vitest';
import { readResetHash, RESET_HASH_SCRIPT, syncRouterAddress, takeResetToken } from './reset-token';

const TOKEN = 'A'.repeat(43);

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
    // 메일 도구가 고쳐 쓴 링크 — 토큰으로 쓰지는 않지만 주소에서 지울 대상이다
    for (const hash of [`#token%3D${TOKEN}`, `#Token=${TOKEN}`, `#/token=${TOKEN}`]) {
      expect(readResetHash(hash)).toEqual({ token: null });
    }
  });

  const windowAt = (hash: string, search = '') => ({
    location: { hash, pathname: '/password-reset', search },
    history: { state: { __NA: true }, replaceState: vi.fn() },
  });

  it('읽은 자리에서 주소를 지운다 — 기록을 늘리지 않고 history 상태를 지킨다', () => {
    const target = windowAt(`#token=${TOKEN}`, '?utm_source=x');
    expect(takeResetToken(target)).toEqual({ token: TOKEN });
    expect(target.history.replaceState).toHaveBeenCalledExactlyOnceWith(
      { __NA: true },
      '',
      '/password-reset?utm_source=x',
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
      written: [[null, '', '/password-reset?a=1']],
    });
    expect(run('#main')).toEqual({ scope: {}, written: [] });
  });

  it('라우터 주소 맞추기는 라우터 상태가 아닌 값(null)으로 부른다. 그 사이 새 토큰이 왔으면 건드리지 않는다', () => {
    const target = windowAt('#main', '?a=1');
    syncRouterAddress(target);
    expect(target.history.replaceState).toHaveBeenCalledExactlyOnceWith(
      null,
      '',
      '/password-reset?a=1#main',
    );
    const pending = windowAt(`#token=${TOKEN}`);
    syncRouterAddress(pending);
    expect(pending.history.replaceState).not.toHaveBeenCalled();
  });
});
