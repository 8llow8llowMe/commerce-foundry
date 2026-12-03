import { existsSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { brand } from '@cf/brand';
import type { HomeSection, NavLink } from '@cf/ui';
import { describe, expect, it } from 'vitest';

// 메뉴 미게시 · 메뉴 API 실패 때 그리는 브랜드 기본값(#602)의 링크가 모두 실제 화면으로 가는지 본다(#836).
// 없는 경로는 [...missing] 이 '준비 중'(404)으로 받으므로, 첫 경로 조각이 app/[locale] 아래 라우트 폴더여야 한다.
const LOCALE_APP_DIR = join(dirname(fileURLToPath(import.meta.url)), '..', 'app', '[locale]');

function routeExists(href: string): boolean {
  const path = href.split(/[?#]/)[0] ?? '';
  if (path === '' || path === '/') {
    return existsSync(join(LOCALE_APP_DIR, 'page.tsx'));
  }
  const first = path.replace(/^\//, '').split('/')[0] ?? '';
  return existsSync(join(LOCALE_APP_DIR, first));
}

function navHrefs(
  items: ReadonlyArray<{ href: string | null; external?: boolean; children?: NavLink[] }>,
): string[] {
  return items.flatMap((item) => [
    ...(item.href !== null && !item.external ? [item.href] : []),
    ...navHrefs(item.children ?? []),
  ]);
}

function homeHrefs(sections: HomeSection[]): string[] {
  return sections.flatMap((section) => {
    switch (section.type) {
      case 'HERO':
        return [section.cta.href, ...(section.secondaryCta ? [section.secondaryCta.href] : [])];
      case 'PRODUCT_PICK':
        return section.viewAll ? [section.viewAll.href] : [];
      case 'STORY':
        return section.links.map((link) => link.href);
      case 'LOOK':
        return section.link ? [section.link.href] : [];
      default:
        return [];
    }
  });
}

describe('브랜드 기본 링크 (#836)', () => {
  for (const locale of brand.locales) {
    it(`${locale} — 기본 메뉴 · 푸터 · 메인 버튼이 모두 있는 화면을 가리킨다`, () => {
      const content = brand.content[locale];
      if (!content) {
        throw new Error(`brand content missing: ${locale}`);
      }
      const hrefs = [
        ...navHrefs(content.navigation),
        ...content.footerLinks.map((link) => link.href),
        ...homeHrefs(content.home),
      ].filter((href) => href.startsWith('/'));

      expect(hrefs.length).toBeGreaterThan(0);
      expect(hrefs.filter((href) => !routeExists(href))).toEqual([]);
    });
  }

  it('없는 경로는 실패로 잡는다', () => {
    expect(routeExists('/shop')).toBe(true);
    expect(routeExists('/')).toBe(true);
    expect(routeExists('/missing-default-link')).toBe(false);
  });

  it('헤더 상품 검색 링크에 실제 페이지가 있다 (#896)', () => {
    expect(existsSync(join(LOCALE_APP_DIR, 'search', 'page.tsx'))).toBe(true);
  });

  it('고객센터 조건부 링크에 실제 페이지가 있다', () => {
    expect(existsSync(join(LOCALE_APP_DIR, 'customer-care', 'page.tsx'))).toBe(true);
  });
});
