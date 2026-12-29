// From frontend/: NODE_PATH=/path/to/external/node_modules CF_BROWSER_TEST=1 \
//   pnpm exec vitest run apps/storefront/src/components/home/ProductPickAccessibility.test.tsx
// Playwright uses bundled Chromium unless CHROMIUM_EXECUTABLE is set.
import { readFile } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest';
import { SiteFooter } from '@/components/footer/SiteFooter';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import type { ProductListItem } from '@/lib/catalog/types';
import { en } from '@/lib/i18n/dictionaries/en';
import { ko } from '@/lib/i18n/dictionaries/ko';
import { STORE_PROFILE_FIXTURE } from '@/lib/store-profile-fixtures';
import { revealFocusedPick } from './ProductPickList';
import { ProductPickSection } from './ProductPickSection';

vi.mock('next/navigation', () => ({ useSelectedLayoutSegment: () => null }));
vi.mock('@/lib/server-api', () => ({
  serverFetch: () => {
    throw new Error('Synthetic product picks must not fetch');
  },
}));

const palettes = ['light', 'dark'] as const;
const locales = ['ko', 'en'] as const;
const viewports = [
  { width: 390, height: 844 },
  { width: 1440, height: 900 },
];
const image = (fill: string) =>
  'data:image/svg+xml,' +
  encodeURIComponent(
    '<svg xmlns="http://www.w3.org/2000/svg" width="30" height="40"><rect width="100%" height="100%" fill="' +
      fill +
      '"/></svg>',
  );
const white = image('white');
const pink = image('pink');
const load = createRequire(import.meta.url);
const globalCss = fileURLToPath(new URL('../../app/globals.css', import.meta.url));

async function markup(locale: (typeof locales)[number], count: number, backdrop: boolean) {
  const dict = locale === 'ko' ? ko : en;
  const prefix = locale === 'ko' ? '' : '/en';
  const name = locale === 'ko' ? '테스트 상품' : 'Sample product';
  const viewAll = locale === 'ko' ? '전체 상품' : 'All products';
  const currency = locale === 'ko' ? 'KRW' : 'USD';
  const products = Array.from({ length: count }, (_, i): ProductListItem => ({
    productId: String(i + 1),
    name: name + ' ' + (i + 1),
    thumbnail:
      i === 1 ? null : { imageId: 'primary', url: white, altText: name, width: 30, height: 40 },
    hoverImage:
      i === 1 ? null : { imageId: 'alternate', url: pink, altText: null, width: 30, height: 40 },
    salePrice: { amount: locale === 'ko' ? 1000 : 1200, currency },
    listPrice: { amount: locale === 'ko' ? 2000 : 2400, currency },
    discountRate: 50,
    hasOptionSurcharge: false,
    saleStatus:
      i === 1
        ? { code: 'SOLD_OUT', name: locale === 'ko' ? '품절' : 'Sold out', description: '' }
        : { code: 'ON_SALE', name: '', description: '' },
    customOrder: false,
    preorder: i === 0,
  }));
  return renderToStaticMarkup(
    <LocaleProvider locale={locale} prefix={prefix} dict={dict}>
      {await ProductPickSection({
        section: {
          type: 'PRODUCT_PICK',
          id: 'pick',
          title: name,
          products,
          viewAll: { href: '/shop', label: viewAll },
        },
      })}
      <SiteFooter
        brandName="Example"
        links={[{ href: '/terms', label: locale === 'ko' ? '약관' : 'Terms' }]}
        labels={dict.footer}
        store={{ kind: 'registered', profile: STORE_PROFILE_FIXTURE }}
        backdrop={backdrop ? { image: { src: white, alt: '' }, placeholder: '' } : null}
        year={2026}
      />
    </LocaleProvider>,
  );
}

describe.skipIf(process.env.CF_BROWSER_TEST !== '1')('상품 픽과 푸터 브라우저 접근성', () => {
  const launch = () =>
    load('playwright').chromium.launch({
      executablePath: process.env.CHROMIUM_EXECUTABLE || undefined,
    });
  let browser: Awaited<ReturnType<typeof launch>>;
  let css: string;

  beforeAll(async () => {
    const pluginPath = load.resolve('@tailwindcss/postcss');
    const postcss = createRequire(pluginPath)('postcss');
    css = (
      await postcss([load(pluginPath)({ optimize: false })]).process(
        await readFile(globalCss, 'utf8'),
        { from: globalCss },
      )
    ).css;
    browser = await launch();
  }, 60_000);
  afterAll(async () => {
    await browser?.close();
  });

  const cases = locales.flatMap((locale) =>
    palettes.flatMap((scheme) =>
      viewports.flatMap((viewport) => [1, 5].map((count) => ({ locale, scheme, viewport, count }))),
    ),
  );
  it.each(cases)(
    '$locale $scheme $viewport.width px, $count 장 카드',
    async ({ locale, scheme, viewport, count }) => {
      const page = await browser.newPage({
        viewport,
        colorScheme: scheme,
        reducedMotion: 'reduce',
      });
      try {
        await page.setContent(
          '<!doctype html><html lang="' +
            locale +
            '"><body class="bg-bg text-fg">' +
            (await markup(locale, count, false)) +
            '</body></html>',
        );
        await page.addStyleTag({ content: css });
        const prefix = locale === 'ko' ? '' : '/en';
        const list = page.locator('section[aria-labelledby="pick-title"] > div > ul');
        // SSR fixture: React onFocus와 같이 브라우저의 버블링 focusin에 앱 핸들러를 연결한다.
        await list.evaluate((el: HTMLElement, handler: string) => {
          el.addEventListener(
            'focusin',
            new Function('event', 'return (' + handler + ')(event);') as EventListener,
          );
        }, revealFocusedPick.toString());
        const cards = list.locator('li > a');
        const shop = page.locator('a[href="' + prefix + '/shop"]');
        expect(await cards.count()).toBe(count);
        const layout = await list.evaluate((el: HTMLElement) => ({
          pageWidth: document.documentElement.scrollWidth,
          width: el.clientWidth,
          snap: getComputedStyle(el).scrollSnapType,
          scrollWidth: el.scrollWidth,
          rows: Array.from(el.children, (child) => child.getBoundingClientRect().top),
        }));
        expect(layout.pageWidth).toBe(viewport.width);
        if (viewport.width < 1024 && count > 1) {
          expect(layout.scrollWidth).toBeGreaterThan(layout.width);
          expect(layout.snap).toBe('x mandatory');
          expect(new Set(layout.rows).size).toBe(1);
        } else {
          expect(layout.scrollWidth).toBe(layout.width);
          if (count > 1) expect(layout.rows[4]).toBeGreaterThan(layout.rows[1]);
        }
        expect(await shop.textContent()).toContain(locale === 'ko' ? '전체 상품' : 'All products');
        await page.keyboard.press('Tab');
        expect(await shop.evaluate((el: Element) => el.matches(':focus-visible'))).toBe(true);
        const clipped: number[] = [];
        for (let i = 0; i < count; i++) {
          const card = cards.nth(i);
          await page.keyboard.press('Tab');
          expect(await card.getAttribute('href')).toBe(prefix + '/products/' + (i + 1));
          expect(await card.textContent()).toContain(locale === 'ko' ? '1,000원' : '$12.00');
          if (i === 1) {
            expect(await card.textContent()).toContain(
              (locale === 'ko' ? ko : en).product.imagePending,
            );
          } else {
            expect(await card.locator('img').first().getAttribute('alt')).toBe(
              locale === 'ko' ? '테스트 상품' : 'Sample product',
            );
            expect(
              await card
                .locator('img')
                .last()
                .evaluate((el: Element) => getComputedStyle(el).opacity),
            ).toBe('1');
          }
          const focus = await card.evaluate((el: HTMLElement) => {
            const style = getComputedStyle(el);
            const list = el.closest('ul')!;
            const card = el.getBoundingClientRect();
            const clip = list.getBoundingClientRect();
            const outset = Math.max(
              0,
              parseFloat(style.outlineWidth) + parseFloat(style.outlineOffset),
            );
            return {
              visible:
                el.matches(':focus-visible') &&
                style.outlineStyle !== 'none' &&
                parseFloat(style.outlineWidth) > 0,
              clipped:
                getComputedStyle(list).overflowX !== 'visible' &&
                (card.left - outset < clip.left - 0.5 ||
                  card.right + outset > clip.right + 0.5 ||
                  card.top - outset < clip.top - 0.5 ||
                  card.bottom + outset > clip.bottom + 0.5),
            };
          });
          expect(focus.visible).toBe(true);
          if (focus.clipped) clipped.push(i + 1);
        }
        if (viewport.width < 1024 && count > 1) {
          expect(await list.evaluate((el: Element) => el.scrollLeft)).toBeGreaterThan(0);
        }
        await page.keyboard.press('Shift+Tab');
        expect(
          await (count === 1 ? shop : cards.nth(count - 2)).evaluate((el: Element) =>
            el.matches(':focus-visible'),
          ),
        ).toBe(true);
        expect(clipped).toEqual([]);
      } finally {
        await page.close();
      }
    },
    30_000,
  );

  it.each(
    locales.flatMap((locale) =>
      palettes.flatMap((scheme) => viewports.map((viewport) => ({ locale, scheme, viewport }))),
    ),
  )(
    '$locale $scheme $viewport.width px 텍스트 대비',
    async ({ locale, scheme, viewport }) => {
      const page = await browser.newPage({
        viewport,
        colorScheme: scheme,
        reducedMotion: 'reduce',
      });
      const results: Record<string, number> = {};
      try {
        for (const backdrop of [false, true]) {
          await page.setContent(
            '<!doctype html><html lang="' +
              locale +
              '"><body class="bg-bg text-fg">' +
              (await markup(locale, 2, backdrop)) +
              '</body></html>',
          );
          await page.addStyleTag({ content: css });
          const footer = page.locator('footer');
          await footer.scrollIntoViewIfNeeded();
          if (backdrop) {
            await footer.locator('img').evaluate((el: HTMLImageElement) => el.decode());
          }
          await footer.locator('a[href*="ftc.go.kr"]').hover();
          const surface = await footer.screenshot();
          const values: Record<string, number> = await page.evaluate(async (png: string) => {
            // Canvas converts computed oklab/color-mix values to sRGB, including text alpha.
            const canvas = document.createElement('canvas');
            const ctx = canvas.getContext('2d', { willReadFrequently: true })!;
            const image = new Image();
            image.src = 'data:image/png;base64,' + png;
            await image.decode();
            canvas.width = image.width;
            canvas.height = image.height;
            ctx.drawImage(image, 0, 0);
            // Uniform white fixture isolates the lightest possible backdrop pixel.
            const background = ctx.getImageData(8, 8, 1, 1).data;
            const luminance = (rgb: ArrayLike<number>) =>
              [0.2126, 0.7152, 0.0722].reduce((sum, weight, i) => {
                const channel = (rgb[i] ?? 0) / 255;
                return (
                  sum +
                  weight *
                    (channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4)
                );
              }, 0);
            const ratio = (selector: string, bg: ArrayLike<number>) => {
              const node = document.querySelector(selector)!;
              ctx.clearRect(0, 0, 1, 1);
              ctx.fillStyle = 'rgb(' + Array.from(bg).slice(0, 3).join(',') + ')';
              ctx.fillRect(0, 0, 1, 1);
              ctx.fillStyle = getComputedStyle(node).color;
              ctx.globalAlpha = Number(getComputedStyle(node).opacity);
              ctx.fillRect(0, 0, 1, 1);
              ctx.globalAlpha = 1;
              const a = luminance(ctx.getImageData(0, 0, 1, 1).data);
              const b = luminance(bg);
              return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
            };
            const cssBackground = (selector: string) => {
              ctx.clearRect(0, 0, 1, 1);
              ctx.fillStyle = getComputedStyle(document.querySelector(selector)!).backgroundColor;
              ctx.fillRect(0, 0, 1, 1);
              return ctx.getImageData(0, 0, 1, 1).data;
            };
            const body = cssBackground('body');
            return {
              footerLink: ratio('footer nav a', background),
              footerLegal: ratio('footer dt', background),
              footerVerifyHover: ratio('footer a[href*="ftc.go.kr"]:hover', background),
              footerContact: ratio('footer a[href^="tel:"]', background),
              pickHeading: ratio('#pick-title', body),
              pickLink: ratio('[aria-labelledby="pick-title"] a', body),
              pickName: ratio('[aria-labelledby="pick-title"] li p', body),
              pickPrice: ratio(
                '[aria-labelledby="pick-title"] li p:nth-child(2) > span:nth-child(2)',
                body,
              ),
              pickListPrice: ratio('[aria-labelledby="pick-title"] del', body),
              pickSoldOut: ratio(
                '[aria-labelledby="pick-title"] li:nth-child(2) p:nth-child(2) > span:last-child',
                body,
              ),
              pickPlaceholder: ratio(
                '[aria-labelledby="pick-title"] li:nth-child(2) a > div:first-child > span',
                cssBackground('[aria-labelledby="pick-title"] li:nth-child(2) a > div:first-child'),
              ),
            };
          }, surface.toString('base64'));
          for (const [label, value] of Object.entries(values)) {
            results[(backdrop ? 'photo.' : 'muted.') + label] = value;
          }
        }
        console.info(locale, scheme, viewport.width, JSON.stringify(results));
        expect(Object.entries(results).filter(([, value]) => value < 4.5)).toEqual([]);
      } finally {
        await page.close();
      }
    },
    30_000,
  );
});
