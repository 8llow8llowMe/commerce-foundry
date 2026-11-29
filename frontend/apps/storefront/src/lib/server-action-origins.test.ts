import { describe, expect, it } from 'vitest';
import { serverActionAllowedOrigins } from './server-action-origins';

describe('serverActionAllowedOrigins', () => {
  it('정식 주소와 언어 전용 호스트를 Origin 과 같은 host 형식(소문자, 비기본 포트 포함)으로 모은다', () => {
    expect(
      serverActionAllowedOrigins(
        'https://Shop.Example.com/',
        'en=en.example.com, ko=shop.example.com,ja=ja.example.com:8443',
      ),
    ).toEqual(['shop.example.com', 'en.example.com', 'ja.example.com:8443']);
  });

  it('기본 포트는 빼고 비기본 포트는 남긴다 — 언어 호스트는 https 로 읽어 :80 이 남는다', () => {
    expect(serverActionAllowedOrigins('https://shop.example.com:443', undefined)).toEqual([
      'shop.example.com',
    ]);
    expect(serverActionAllowedOrigins('http://localhost:3000', '')).toEqual(['localhost:3000']);
    expect(serverActionAllowedOrigins(undefined, 'en=en.example.com:80')).toEqual([
      'en.example.com:80',
    ]);
  });

  it('언어 키는 보지 않고, userinfo · 경로는 떼어 호스트만 남긴다', () => {
    expect(
      serverActionAllowedOrigins(
        undefined,
        'fr=fr.example.com,en=evil.example.org@shop.example.com,ja=ja.example.com/x',
      ),
    ).toEqual(['fr.example.com', 'shop.example.com', 'ja.example.com']);
  });

  it('와일드카드 · null · 점 없는 이름은 버린다 — 허용 목록이 다른 사이트로 넓어지지 않는다', () => {
    expect(
      serverActionAllowedOrigins('https://*.example.com', 'en=*.com,ko=**,ja=null,fr=intranet'),
    ).toEqual([]);
    expect(serverActionAllowedOrigins('https://null', undefined)).toEqual([]);
  });

  it('비었거나 잘못된 값은 버린다 — 아무것도 없으면 빈 목록(Next 기본: Origin = Host)', () => {
    expect(serverActionAllowedOrigins(undefined, undefined)).toEqual([]);
    expect(serverActionAllowedOrigins('  ', ' , en= ,=,ko')).toEqual([]);
    expect(serverActionAllowedOrigins('not a url', undefined)).toEqual([]);
    expect(serverActionAllowedOrigins('ftp://shop.example.com', undefined)).toEqual([]);
  });
});
