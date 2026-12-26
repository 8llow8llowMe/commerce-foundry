// @vitest-environment jsdom
import type { Locale } from '@cf/ui';
import { act, type ReactElement } from 'react';
import { createRoot } from 'react-dom/client';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { RESET_HASH_SCRIPT } from '@/lib/auth/password-reset';
import { getDictionary } from '@/lib/i18n/dictionaries';
import PasswordResetPage, { generateMetadata as resetMetadata } from './page';
import PasswordResetRequestPage, { generateMetadata as requestMetadata } from './request/page';

const { getI18n, localeAlternates, loadStoreProfile } = vi.hoisted(() => ({
  getI18n: vi.fn(),
  localeAlternates: vi.fn(),
  loadStoreProfile: vi.fn(),
}));
vi.mock('@/lib/i18n/server', () => ({ getI18n, localeAlternates }));
vi.mock('@/lib/server-api', () => ({ serverFetch: vi.fn() }));
vi.mock('@/lib/store-profile', () => ({ loadStoreProfile }));
vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn(), refresh: vi.fn() }) }));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
afterEach(() => vi.unstubAllGlobals());

beforeEach(() => {
  localeAlternates.mockImplementation(async (path: string) => ({ canonical: path }));
  loadStoreProfile.mockResolvedValue({ kind: 'unavailable' });
});

async function screen(locale: Locale, page: () => Promise<ReactElement>) {
  const dict = getDictionary(locale);
  getI18n.mockResolvedValue({ dict, locale });
  return (
    <LocaleProvider locale={locale} prefix={locale === 'en' ? '/en' : ''} dict={dict}>
      {await page()}
    </LocaleProvider>
  );
}
const draw = async (locale: Locale, page: () => Promise<ReactElement>) =>
  renderToStaticMarkup(await screen(locale, page));

describe.each(['ko', 'en'] as const)('비밀번호 재설정 페이지 (#1880, %s)', (locale) => {
  const t = getDictionary(locale).auth.passwordReset;

  it('새 비밀번호 화면은 주소에서 토큰을 떼는 스크립트를 폼보다 앞에 그대로 싣는다', async () => {
    const html = await draw(locale, PasswordResetPage);
    // 이스케이프되면 돌지 않는다 — 원문 그대로 한 번
    const script = html.indexOf(`<script>${RESET_HASH_SCRIPT}</script>`);
    expect(script).toBeGreaterThan(-1);
    expect(html.match(/<script/g)).toHaveLength(1);
    // 서버는 fragment 를 모르므로 폼 자리는 "확인하는 중" 이다
    expect(script).toBeLessThan(html.indexOf(t.reading));
  });

  it('두 화면 모두 색인하지 않는다. referrer 정책은 두지 않는다(떠난 뒤 화면에도 남는다)', async () => {
    getI18n.mockResolvedValue({ dict: getDictionary(locale), locale });
    expect(await resetMetadata()).toEqual({
      title: t.title,
      alternates: { canonical: '/password-reset' },
      robots: { index: false },
    });
    expect(await requestMetadata()).toEqual({
      title: t.requestTitle,
      alternates: { canonical: '/password-reset/request' },
      robots: { index: false },
    });
  });

  it('요청 화면은 요청 전후 모두 같은 간편 로그인 안내를 보인다', async () => {
    const accepted = { success: true, resultCode: null, resultMessage: null, fieldErrors: null };
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => Response.json({ dataHeader: accepted, dataBody: null })),
    );
    const container = document.body.appendChild(document.createElement('div'));
    const root = createRoot(container);
    const page = await screen(locale, PasswordResetRequestPage);
    await act(async () => root.render(page));
    expect(container.querySelector('form')).not.toBeNull();
    expect(container.textContent).toContain(t.socialNotice);

    container.querySelector<HTMLInputElement>('input[name="email"]')!.value = 'a@example.com';
    await act(async () => {
      container
        .querySelector('form')!
        .dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    });
    expect(container.textContent).toContain(t.sentTitle);
    expect(container.textContent).toContain(t.socialNotice);
    act(() => root.unmount());
    container.remove();
  });
});
