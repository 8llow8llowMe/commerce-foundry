import type { NavItem } from '@cf/ui';
import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it, vi } from 'vitest';
import type { LanguageLink } from '@/components/i18n/LanguageLinks';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { en } from '@/lib/i18n/dictionaries/en';
import { ko } from '@/lib/i18n/dictionaries/ko';
import { SiteHeader } from './SiteHeader';

vi.mock('next/navigation', () => ({ useRouter: () => ({ replace: vi.fn(), refresh: vi.fn() }) }));

// 브랜드와 무관한 메뉴로 확인한다 — 컴포넌트가 특정 브랜드 메뉴를 갖고 있지 않아야 한다.
const NAV: NavItem[] = [
  { label: 'ALPHA', description: '첫째 설명', href: '/alpha', primary: true, shortcut: true },
  { label: 'BETA', description: '둘째 설명', href: '/beta', primary: true },
  { label: 'GAMMA', description: '셋째 설명', href: '/gamma' },
];

const render = (navigation: NavItem[] = NAV, languages: LanguageLink[] = [], signedIn = false) =>
  renderToStaticMarkup(
    <SiteHeader
      brandName="ACME"
      navigation={navigation}
      labels={ko.header}
      languages={languages}
      signedIn={signedIn}
    />,
  );

/** aria-label 로 찾은 링크 태그 */
const linkLabelled = (html: string, label: string) =>
  html.match(new RegExp(`<a [^>]*aria-label="${label}"[^>]*>`))?.[0] ?? '';

/** aria-label 로 찾은 nav 블록의 마크업 */
const navBlock = (html: string, label: string) =>
  html.match(new RegExp(`<nav aria-label="${label}"[\\s\\S]*?</nav>`))?.[0] ?? '';

describe('SiteHeader', () => {
  it('가운데 워드마크는 홈 링크이고, 장바구니 링크에 라벨이 있다', () => {
    const html = render();
    expect(html).toMatch(/<a [^>]*href="\/"[^>]*>ACME<\/a>/);
    expect(html).toMatch(/aria-label="장바구니"/);
  });

  it('게시한 로고가 있으면 홈 링크 안에 이미지로, 대체 텍스트를 붙인다. 패널 제목은 텍스트 그대로다 (#601)', () => {
    const url = '/api/v1/store/brand-assets/images/3/LOGO/a1b2c3d4-0000-4000-8000-000000000001';
    const html = renderToStaticMarkup(
      <SiteHeader
        brandName="ACME"
        logo={{ url, altText: '에이씨엠이 로고' }}
        navigation={NAV}
        labels={ko.header}
        languages={[]}
        signedIn={false}
      />,
    );
    expect(html).toMatch(
      new RegExp(`<a [^>]*href="/"[^>]*><img src="${url}" alt="에이씨엠이 로고"[^>]*/></a>`),
    );
    expect(html).not.toMatch(/<a [^>]*href="\/"[^>]*>ACME<\/a>/);
    expect(html).toMatch(/<dialog[\s\S]*>ACME</);
  });

  it('로고 대체 텍스트가 비었으면 쇼핑몰 이름을 대체 텍스트로 쓴다', () => {
    const html = renderToStaticMarkup(
      <SiteHeader
        brandName="ACME"
        logo={{ url: '/api/v1/store/brand-assets/images/3/LOGO/x', altText: '' }}
        navigation={NAV}
        labels={ko.header}
        languages={[]}
        signedIn={false}
      />,
    );
    expect(html).toContain('alt="ACME"');
  });

  it('검색 링크는 스토어 언어의 상품 검색 화면으로 간다 (#896)', () => {
    expect(linkLabelled(render(), '검색')).toContain('href="/search"');

    const html = renderToStaticMarkup(
      <LocaleProvider locale="en" prefix="/en" dict={en}>
        <SiteHeader
          brandName="ACME"
          navigation={NAV}
          labels={en.header}
          languages={[]}
          signedIn={false}
        />
      </LocaleProvider>,
    );
    expect(linkLabelled(html, 'Search')).toContain('href="/en/search"');
  });

  it('로그아웃 상태면 계정 아이콘은 로그인으로, 메뉴 계정 줄은 로그인 · 회원가입이다', () => {
    const html = render();
    expect(linkLabelled(html, '로그인')).toContain('href="/login"');
    const account = navBlock(html, '계정');
    expect(account).toContain('href="/login"');
    expect(account).toContain('href="/signup"');
    expect(account).not.toContain('로그아웃');
  });

  it('로그인 상태면 계정 아이콘은 마이페이지로, 메뉴 계정 줄은 마이페이지 · 로그아웃 버튼이다', () => {
    const html = render(NAV, [], true);
    expect(linkLabelled(html, '마이페이지')).toContain('href="/mypage"');
    const account = navBlock(html, '계정');
    expect(account).toContain('href="/mypage"');
    expect(account).toMatch(/<button type="button"[^>]*>로그아웃<\/button>/);
    expect(account).not.toContain('href="/login"');
  });

  it('전체 메뉴 버튼은 닫힌 상태로 시작하고 패널을 가리킨다', () => {
    const html = render();
    const button = html.match(/<button[^>]*aria-label="전체 메뉴 열기"[^>]*>/)?.[0] ?? '';
    expect(button).toContain('aria-expanded="false"');
    expect(button).toContain('aria-haspopup="dialog"');
    const controls = button.match(/aria-controls="([^"]+)"/)?.[1];
    expect(controls).toBeTruthy();
    expect(html).toMatch(new RegExp(`<dialog[^>]*id="${controls}"`));
    // 서버 렌더에서 패널은 열려 있지 않다
    expect(html).not.toMatch(/<dialog[^>]* open/);
  });

  it('전체 메뉴 패널은 모든 항목을 대제목 + 설명으로 보여 준다', () => {
    const panel = navBlock(render(), '전체 메뉴');
    for (const item of NAV) {
      expect(panel).toContain(`href="${item.href}"`);
      expect(panel).toContain(item.label);
      expect(panel).toContain(item.description);
    }
  });

  it('PC 1차 메뉴는 primary 만, 모바일 바로가기는 shortcut 만 보여 준다', () => {
    const html = render();
    const primary = navBlock(html, '주 메뉴');
    expect(primary).toContain('ALPHA');
    expect(primary).toContain('BETA');
    expect(primary).not.toContain('GAMMA');

    const shortcuts = navBlock(html, '바로가기');
    expect(shortcuts).toContain('ALPHA');
    expect(shortcuts).not.toContain('BETA');
  });

  it('메뉴 데이터만 바꾸면 컴포넌트 수정 없이 메뉴가 바뀐다', () => {
    const html = render([{ label: 'ONLY', description: '하나뿐', href: '/only' }]);
    expect(navBlock(html, '전체 메뉴')).toContain('ONLY');
    expect(html).not.toContain('ALPHA');
    // primary · shortcut 이 없으면 아래 줄 nav 를 그리지 않는다
    expect(html).not.toContain('aria-label="주 메뉴"');
    expect(html).not.toContain('aria-label="바로가기"');
  });

  describe('게시 메뉴(#602) — 하위 링크 · 링크 없는 대제목 · 다른 사이트', () => {
    const PUBLISHED: NavItem[] = [
      {
        label: 'SHOP',
        description: '전체 상품',
        href: '/shop',
        primary: true,
        shortcut: true,
        children: [
          { label: '신상품', href: '/new' },
          {
            label: '하의 묶음',
            href: null,
            children: [{ label: '긴 치마', href: '/shop?category=42' }],
          },
          { label: '제휴몰', href: 'https://partner.example.com', external: true },
        ],
      },
      { label: 'HELP', description: '', href: null, primary: true, shortcut: true },
      {
        label: 'MAGAZINE',
        description: '',
        href: 'https://magazine.example.com',
        external: true,
        primary: true,
      },
    ];

    it('전체 메뉴는 대제목 · 설명 아래 하위 링크를, 3단계는 들여쓴 목록으로 보인다', () => {
      const panel = navBlock(render(PUBLISHED), '전체 메뉴');
      expect(panel).toContain('href="/new"');
      // 링크 없는 하위 묶음 제목은 보조 글자색의 글자다
      expect(panel).toContain('<span class="break-words text-muted-fg">하의 묶음</span>');
      expect(panel).toMatch(/<ul class="ml-4[^"]*"><li[^>]*><a [^>]*href="\/shop\?category=42"/);
      // 링크 없는 대제목은 링크가 아니라 글자다
      expect(panel).not.toMatch(/<a [^>]*>[^<]*<span[^>]*>HELP/);
      expect(panel).toContain('HELP');
      // 설명이 비면 설명 줄을 그리지 않는다
      expect(panel).not.toMatch(/HELP<\/span><span class="text-sm text-muted-fg"><\/span>/);
    });

    it('다른 사이트는 새 창 · noopener noreferrer · 새 창 표시 · 안내 문구로 연다', () => {
      const html = render(PUBLISHED);
      const external =
        html.match(/<a [^>]*href="https:\/\/partner\.example\.com"[^>]*>[\s\S]*?<\/a>/)?.[0] ?? '';
      expect(external).toContain('target="_blank"');
      expect(external).toContain('rel="noopener noreferrer"');
      expect(external).toContain('<span aria-hidden="true"> ↗</span>');
      expect(external).toContain('<span class="sr-only"> (새 창에서 열림)</span>');
    });

    it('영문 스토어에서 내부 링크에는 /en 이 붙고 다른 사이트 주소는 그대로다', () => {
      const html = renderToStaticMarkup(
        <LocaleProvider locale="en" prefix="/en" dict={ko}>
          <SiteHeader
            brandName="ACME"
            navigation={PUBLISHED}
            labels={ko.header}
            languages={[]}
            signedIn={false}
          />
        </LocaleProvider>,
      );
      const primary = navBlock(html, '주 메뉴');
      expect(primary).toContain('href="/en/shop"');
      expect(primary).toContain('href="https://magazine.example.com"');
      expect(primary).not.toContain('/en/https');
      const panel = navBlock(html, '전체 메뉴');
      expect(panel).toContain('href="/en/new"');
      expect(panel).toContain('href="/en/shop?category=42"');
      expect(panel).toContain('href="https://partner.example.com"');
    });

    it('링크 없는 대제목은 1차 메뉴 · 바로가기 줄에 두지 않는다', () => {
      const html = render(PUBLISHED);
      expect(navBlock(html, '주 메뉴')).not.toContain('HELP');
      expect(navBlock(html, '바로가기')).not.toContain('HELP');
      expect(navBlock(html, '바로가기')).toContain('SHOP');
    });

    it('하위 링크가 없는 기존 메뉴는 대제목 링크 안에 설명까지 그대로다', () => {
      const panel = navBlock(render(), '전체 메뉴');
      expect(panel).toMatch(
        /<a [^>]*href="\/alpha"[^>]*><span[^>]*>ALPHA<\/span><span class="text-sm text-muted-fg">첫째 설명<\/span><\/a>/,
      );
      expect(panel).not.toContain('ml-4');
    });
  });

  it('언어가 둘 이상이면 메뉴 패널에 언어 전환 링크를 두고 지금 언어를 표시한다', () => {
    const languages: LanguageLink[] = [
      { locale: 'ko', name: '한국어', href: '/', target: { origin: '', prefix: '' } },
      { locale: 'en', name: 'English', href: '/en', target: { origin: '', prefix: '/en' } },
    ];
    expect(render(NAV, languages.slice(0, 1))).not.toContain('aria-label="언어 선택"');
    const html = render(NAV, languages);
    const block = navBlock(html, '언어 선택');
    const link = (name: string) => block.match(new RegExp(`<a [^>]*>${name}</a>`))?.[0] ?? '';
    expect(link('English')).toMatch(/href="\/en"/);
    expect(link('English')).toMatch(/hreflang="en"/i);
    expect(link('English')).not.toContain('aria-current');
    expect(link('한국어')).toContain('aria-current="true"');
  });

  it('영문 스토어에서는 앱 경로 링크에 /en 접두어가 붙는다', () => {
    const html = renderToStaticMarkup(
      <LocaleProvider locale="en" prefix="/en" dict={ko}>
        <SiteHeader
          brandName="ACME"
          navigation={NAV}
          labels={ko.header}
          languages={[]}
          signedIn={false}
        />
      </LocaleProvider>,
    );
    expect(html).toMatch(/<a [^>]*href="\/en"[^>]*>ACME<\/a>/);
    expect(navBlock(html, '주 메뉴')).toContain('href="/en/alpha"');
    expect(html).toContain('href="/en/login"');
  });
});
