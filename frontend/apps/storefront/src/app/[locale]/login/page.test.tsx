import type { Locale } from '@cf/ui';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { getDictionary } from '@/lib/i18n/dictionaries';
import { fill } from '@/lib/i18n/format';
import LoginPage from './page';

const { getI18n } = vi.hoisted(() => ({ getI18n: vi.fn() }));
vi.mock('@/lib/i18n/server', () => ({ getI18n, localeAlternates: vi.fn() }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn(), refresh: vi.fn() }) }));

async function draw(locale: Locale, params: Record<string, string> = {}) {
  const dict = getDictionary(locale);
  getI18n.mockResolvedValue({ dict });
  const page = await LoginPage({
    params: Promise.resolve({ locale }),
    searchParams: Promise.resolve(params),
  });
  return renderToStaticMarkup(
    <LocaleProvider locale={locale} prefix={locale === 'en' ? '/en' : ''} dict={dict}>
      {page}
    </LocaleProvider>,
  );
}

describe.each([
  ['ko', '/password-reset/request'],
  ['en', '/en/password-reset/request'],
] as const)('로그인 화면의 비밀번호 재설정 안내 (#1880, %s)', (locale, requestHref) => {
  const t = getDictionary(locale).auth.passwordReset;
  afterEach(() => vi.unstubAllEnvs());

  it('"비밀번호를 잊으셨나요?" 는 늘 요청 화면으로 간다', async () => {
    const html = await draw(locale);
    expect(html).toMatch(
      new RegExp(`<a[^>]*href="${requestHref}"[^>]*>${t.forgot.replace('?', '\\?')}</a>`),
    );
  });

  it('이관 회원 안내는 기본으로 꺼져 있고 플래그를 켜면 링크와 함께 보인다', async () => {
    vi.stubEnv('MIGRATED_MEMBER_NOTICE_ENABLED', undefined);
    expect(await draw(locale)).not.toContain(t.migratedNotice);
    vi.stubEnv('MIGRATED_MEMBER_NOTICE_ENABLED', 'true');
    const html = await draw(locale);
    expect(html).toContain(t.migratedNotice);
    expect(html).toMatch(new RegExp(`<a[^>]*href="${requestHref}"[^>]*>${t.migratedLink}</a>`));
  });

  it('간편 로그인 연결 화면으로 돌아갈 때는 플래그가 켜져 있어도 이관 회원 안내를 숨긴다', async () => {
    vi.stubEnv('MIGRATED_MEMBER_NOTICE_ENABLED', 'true');
    const relinking = await draw(locale, { next: '/mypage/social' });
    expect(relinking).not.toContain(t.migratedNotice);
    expect(relinking).toContain(t.loginBeforeLink);
    expect(await draw(locale, { next: '/mypage/profile' })).toContain(t.migratedNotice);
  });

  it('간편 로그인 연결 화면으로 돌아갈 때만 비밀번호 로그인을 먼저 하라고 알린다', async () => {
    expect(await draw(locale, { next: '/mypage/social' })).toContain(t.loginBeforeLink);
    expect(await draw(locale, { next: '/mypage/profile' })).not.toContain(t.loginBeforeLink);
    expect(await draw(locale)).not.toContain(t.loginBeforeLink);
  });

  it('연결을 해제하고 왔을 때만 해제 안내를 보인다 — 아는 제공자이고 연결 화면으로 돌아갈 때(#1896)', async () => {
    const link = getDictionary(locale).auth.socialLink;
    const notice = (provider: string) => fill(link.unlink.loginNotice, { provider });
    const done = await draw(locale, { next: '/mypage/social', unlinked: 'kakao' });
    expect(done).toContain(`role="status"`);
    expect(done).toContain(notice(link.providers.kakao));
    expect(done).toContain(t.loginBeforeLink);
    const others: Record<string, string>[] = [
      { next: '/mypage/social' },
      { next: '/mypage/social', unlinked: 'google' },
      { next: '/mypage/social', unlinked: '<b>x</b>' },
      { next: '/mypage/profile', unlinked: 'kakao' },
      { unlinked: 'kakao' },
    ];
    for (const params of others) {
      expect(await draw(locale, params)).not.toContain(notice('').trim().slice(-20));
    }
  });
});
