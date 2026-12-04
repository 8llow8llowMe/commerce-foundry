import { unstable_doesMiddlewareMatch } from 'next/experimental/testing/server';
import { NextRequest } from 'next/server';
import { describe, expect, it } from 'vitest';
import { setFramePolicy } from '@/lib/frame-policy';
import { config, proxy } from './proxy';

// 테스트 환경은 ADMIN_ORIGIN 이 없어 개발 기본값(http://localhost:3001)이다
const run = (path: string) => proxy(new NextRequest(`http://localhost:3000${path}`));

describe('proxy — 메인 전시 미리보기 iframe 허용', () => {
  it('미리보기 경로에만 어드민 origin 의 frame-ancestors 를 붙인다', () => {
    for (const path of ['/preview/main', '/en/preview/main']) {
      const headers = run(path).headers;
      expect(headers.get('content-security-policy')).toBe('frame-ancestors http://localhost:3001');
      // XFO 는 특정 출처를 허용할 수 없어 싣지 않는다
      expect(headers.get('x-frame-options')).toBeNull();
    }
  });
});

describe('proxy — iframe 허용 범위(클릭재킹, #345)', () => {
  it.each(['/', '/login', '/cart', '/checkout', '/shop', '/en/shop'])(
    '%s 는 같은 출처만 감쌀 수 있다',
    (path) => {
      const headers = run(path).headers;
      expect(headers.get('content-security-policy')).toBe("frame-ancestors 'self'");
      expect(headers.get('x-frame-options')).toBe('SAMEORIGIN');
    },
  );

  it.each([
    '/api/v1/products',
    '/_next/static/a.js',
    '/favicon.ico',
    '/sitemap.xml',
    '/robots.txt',
  ])('%s 는 화면이 아니라 proxy 를 타지 않는다', (url) => {
    expect(unstable_doesMiddlewareMatch({ config, url })).toBe(false);
  });
});

describe('proxy — OAuth 콜백 응답 보호', () => {
  const query = '?code=fixture%2Bcode&state=fixture%2Fstate';

  it.each([
    ['/login/oauth/kakao', '/ko/login/oauth/kakao'],
    ['/en/login/oauth/naver', '/en/login/oauth/naver'],
    ['/login/oauth/%6bakao', '/ko/login/oauth/%6bakao'],
  ])('%s 콜백의 rewrite에 캐시와 Referer 정책을 붙인다', (path, destination) => {
    const response = run(path + query);
    expect(response.status).toBe(200);
    expect(response.headers.get('x-middleware-rewrite')).toBe(
      `http://localhost:3000${destination}${query}`,
    );
    expect(response.headers.get('cache-control')).toBe('no-store');
    expect(response.headers.get('referrer-policy')).toBe('no-referrer');
  });

  it('기본 언어 별칭 콜백을 쿼리와 함께 임시로 이동한다', () => {
    const response = run('/ko/login/oauth/naver' + query);
    expect(response.status).toBe(307);
    expect(response.headers.get('location')).toBe(
      `http://localhost:3000/login/oauth/naver${query}`,
    );
    expect(response.headers.get('cache-control')).toBe('no-store');
    expect(response.headers.get('referrer-policy')).toBe('no-referrer');
  });

  it.each([
    '/shop',
    '/login/oauth/unknown',
    '/login/oauth/kakao%2Funknown',
    '/fr/login/oauth/naver',
    '/en/login/oauth/naver/extra',
  ])('%s에는 콜백 전용 헤더를 붙이지 않는다', (path) => {
    const { headers } = run(path);
    expect(headers.get('cache-control')).toBeNull();
    expect(headers.get('referrer-policy')).toBeNull();
  });

  it('일반 경로의 언어 별칭은 계속 영구 이동한다', () => {
    const response = run('/ko/shop?sort=recent');
    expect(response.status).toBe(308);
    expect(response.headers.get('location')).toBe('http://localhost:3000/shop?sort=recent');
    expect(response.headers.get('cache-control')).toBeNull();
    expect(response.headers.get('referrer-policy')).toBeNull();
  });
});

describe('setFramePolicy', () => {
  it('기본값이 아닌 정책에는 X-Frame-Options 를 싣지 않는다(특정 출처를 표현할 수 없다)', () => {
    const headers = new Headers({ 'X-Frame-Options': 'SAMEORIGIN' });
    setFramePolicy(headers, 'frame-ancestors https://admin.test');
    expect(headers.get('content-security-policy')).toBe('frame-ancestors https://admin.test');
    expect(headers.get('x-frame-options')).toBeNull();
  });
});
