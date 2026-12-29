import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import { ko } from '@/lib/i18n/dictionaries/ko';
import type { Locale } from '@cf/ui';
import type { ReactNode } from 'react';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { en } from '@/lib/i18n/dictionaries/en';
import {
  missingAgreementErrors,
  restartHref,
  SocialAgreements,
  SocialCallback,
  SocialLoginError,
} from './SocialCallback';

vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn(), refresh: vi.fn() }) }));

const t = ko.auth;

describe('SocialCallback', () => {
  it('서버에서는 쿼리를 읽지 않고 처리 중 안내만 그린다', () => {
    const html = renderToStaticMarkup(<SocialCallback provider="kakao" />);
    expect(html).toContain('role="status"');
    expect(html).toContain(t.social.working);
  });

  it('다시 시작은 돌아갈 경로를 이은 로그인 화면이다', () => {
    expect(restartHref('/')).toBe('/login');
    expect(restartHref('/shop?page=2')).toBe('/login?next=%2Fshop%3Fpage%3D2');
  });

  it('필수 동의가 빠진 칸에만 가입 폼과 같은 문구를 붙인다', () => {
    expect(
      missingAgreementErrors({ termsOfService: false, privacyPolicy: true, marketing: false }, t),
    ).toEqual({
      agreements: [],
      termsOfService: [t.errors.AUTH_111],
      privacyPolicy: [],
      marketing: [],
    });
  });
});

const draw = (locale: Locale, node: ReactNode) =>
  renderToStaticMarkup(
    <LocaleProvider
      locale={locale}
      prefix={locale === 'en' ? '/en' : ''}
      dict={locale === 'en' ? en : ko}
    >
      {node}
    </LocaleProvider>,
  );
const links = (html: string) =>
  [...html.matchAll(/<a [^>]*href="([^"]*)"[^>]*>([^<]*)<\/a>/g)].map(([, href, label]) => [
    href,
    label,
  ]);

describe.each([
  ['ko', '', ko.auth.social],
  ['en', '/en', en.auth.social],
] as const)('해제된 소셜로 먼저 들어온 회원 안내 (#1880, %s)', (locale, prefix, text) => {
  it('AUTH_002 는 비밀번호 로그인이 주 버튼이고 원래 경로의 로그인 화면은 보조 링크다', () => {
    const html = draw(
      locale,
      <SocialLoginError message={text.errors.AUTH_002!} returnPath="/cart" passwordLogin />,
    );
    expect(html).toContain('role="alert"');
    expect(links(html)).toEqual([
      [`${prefix}/login?next=%2Fmypage%2Fsocial`, text.passwordLogin],
      [`${prefix}/login?next=%2Fcart`, text.restart],
    ]);
    expect(html.match(/bg-primary/g)).toHaveLength(1);
    expect(html.indexOf('bg-primary')).toBeLessThan(html.indexOf(text.passwordLogin));
  });

  it('다른 오류는 로그인 화면으로 가는 버튼 하나다', () => {
    const html = draw(
      locale,
      <SocialLoginError message={text.failed} returnPath="/cart" passwordLogin={false} />,
    );
    expect(links(html)).toEqual([[`${prefix}/login?next=%2Fcart`, text.restart]]);
  });

  it('신규 가입 동의 화면은 동의 칸보다 앞에 비밀번호 로그인 안내를 둔다', () => {
    const html = draw(
      locale,
      <SocialAgreements
        flow={{
          provider: 'kakao',
          state: 's',
          verifier: 'v',
          returnPath: '/cart',
          localePrefix: prefix,
          agreements: null,
        }}
      />,
    );
    const notice = html.indexOf(text.consentMemberNotice);
    expect(notice).toBeGreaterThan(-1);
    expect(notice).toBeLessThan(html.indexOf('type="checkbox"'));
    expect(notice).toBeLessThan(html.indexOf('type="submit"'));
    expect(links(html)).toEqual([
      [`${prefix}/login?next=%2Fmypage%2Fsocial`, text.consentMemberLogin],
      [`${prefix}/terms`, locale === 'ko' ? '보기 (새 탭)' : 'View (new tab)'],
      [`${prefix}/privacy`, locale === 'ko' ? '보기 (새 탭)' : 'View (new tab)'],
      [`${prefix}/login?next=%2Fcart`, text.consentCancel],
    ]);
  });
});
