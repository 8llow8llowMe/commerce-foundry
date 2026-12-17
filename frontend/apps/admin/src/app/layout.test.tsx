import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { unstable_doesMiddlewareMatch } from 'next/experimental/testing/server';
import { NextRequest } from 'next/server';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { config, proxy } from '@/proxy';

vi.mock('@cf/brand', () => ({
  brand: { name: 'TEST_BRAND' },
}));

const { default: RootLayout, metadata } = await import('./layout');

describe('어드민 루트 파비콘 · 메타데이터', () => {
  it('app/favicon.ico 는 유효한 16×16 · 32×32 ICO 파일이다', () => {
    const ico = readFileSync(join(import.meta.dirname, 'favicon.ico'));
    expect(ico.length).toBeGreaterThan(6);
    expect(ico.readUInt16LE(0)).toBe(0);
    expect(ico.readUInt16LE(2)).toBe(1);

    const count = ico.readUInt16LE(4);
    expect(count).toBeGreaterThanOrEqual(2);
    expect(ico.length).toBeGreaterThanOrEqual(6 + count * 16);

    const sizes: Array<{ width: number; height: number }> = [];
    for (let i = 0; i < count; i += 1) {
      const entryOffset = 6 + i * 16;
      const width = ico.readUInt8(entryOffset) || 256;
      const height = ico.readUInt8(entryOffset + 1) || 256;
      const bytesInRes = ico.readUInt32LE(entryOffset + 8);
      const imageOffset = ico.readUInt32LE(entryOffset + 12);

      expect(bytesInRes).toBeGreaterThan(40);
      expect(imageOffset + bytesInRes).toBeLessThanOrEqual(ico.length);
      expect(ico.readUInt32LE(imageOffset)).toBe(40);
      expect(ico.readInt32LE(imageOffset + 4)).toBe(width);
      expect(ico.readInt32LE(imageOffset + 8)).toBe(height * 2);
      sizes.push({ width, height });
    }

    expect(sizes).toEqual(
      expect.arrayContaining([
        { width: 16, height: 16 },
        { width: 32, height: 32 },
      ]),
    );
  });

  it('루트 메타데이터와 레이아웃은 브랜드 이름을 하드코딩하지 않고 중립 토큰과 noindex 를 유지한다', () => {
    expect(metadata.title).toEqual({
      default: 'TEST_BRAND 어드민',
      template: '%s | TEST_BRAND 어드민',
    });
    expect(metadata.robots).toEqual({ index: false, follow: false });

    const html = renderToStaticMarkup(
      <RootLayout>
        <main>내용</main>
      </RootLayout>,
    );
    expect(html).toContain('<html lang="ko">');
    expect(html).toContain('bg-bg font-sans text-fg antialiased');
    expect(html).not.toContain('MOKOYURI');
  });

  it('기본 경로(/) 미인증 접근은 /login 으로 보내고 /favicon.ico 는 인증 프록시를 건너뛴다', () => {
    expect(unstable_doesMiddlewareMatch({ config, url: '/' })).toBe(true);
    expect(unstable_doesMiddlewareMatch({ config, url: '/login' })).toBe(false);
    expect(unstable_doesMiddlewareMatch({ config, url: '/favicon.ico' })).toBe(false);

    const res = proxy(new NextRequest('http://localhost:3001/'));
    expect(res.status).toBe(307);
    expect(res.headers.get('location')).toBe('http://localhost:3001/login');
  });
});
