import { headers } from 'next/headers';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { localeRouting } from '@/lib/i18n/config';
import robots from './robots';
import sitemap from './sitemap';

vi.mock('next/headers', () => ({ headers: vi.fn() }));
vi.mock('@/lib/env', () => ({ siteUrl: 'https://store.example.test' }));
vi.mock('@/lib/i18n/config', () => ({
  localeRouting: { defaultLocale: 'ko', locales: ['ko', 'en'], hosts: {} },
}));

const primary = 'https://store.example.test';
const english = 'https://en.store.example.test';

describe('스토어프론트 크롤러 메타데이터', () => {
  afterEach(() => {
    localeRouting.hosts = {};
    vi.clearAllMocks();
  });

  it('경로 방식의 사이트맵은 홈과 SHOP의 두 언어 정식 주소를 담는다', async () => {
    const rows = await sitemap();
    expect(rows.map(({ url }) => url)).toEqual([
      `${primary}/`,
      `${primary}/en`,
      `${primary}/shop`,
      `${primary}/en/shop`,
    ]);
    expect(rows[3]?.alternates?.languages).toEqual({
      ko: `${primary}/shop`,
      en: `${primary}/en/shop`,
      'x-default': `${primary}/shop`,
    });
    expect((await robots()).sitemap).toBe(`${primary}/sitemap.xml`);
    expect(headers).not.toHaveBeenCalled();
  });

  it.each([
    ['store.example.test', primary],
    ['EN.STORE.EXAMPLE.TEST:443', english],
    ['unconfigured.example.test', primary],
  ])('요청 호스트 %s에서 설정된 사이트맵만 제공한다', async (host, origin) => {
    localeRouting.hosts = { en: 'en.store.example.test' };
    vi.mocked(headers).mockResolvedValue(
      new Headers({ host: 'upstream.example.test', 'x-forwarded-host': host }),
    );

    const rows = await sitemap();
    expect(rows.map(({ url }) => url)).toEqual([`${origin}/`, `${origin}/shop`]);
    expect(rows[1]?.alternates?.languages).toEqual({
      ko: `${primary}/shop`,
      en: `${english}/shop`,
      'x-default': `${primary}/shop`,
    });
    expect((await robots()).sitemap).toBe(`${origin}/sitemap.xml`);
  });

  it('Host 헤더로도 전용 호스트를 고른다', async () => {
    localeRouting.hosts = { en: 'en.store.example.test' };
    vi.mocked(headers).mockResolvedValue(new Headers({ host: 'en.store.example.test' }));
    expect((await robots()).sitemap).toBe(`${english}/sitemap.xml`);
  });
});
