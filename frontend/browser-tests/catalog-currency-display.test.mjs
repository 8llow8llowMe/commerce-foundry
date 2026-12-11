// From frontend/ on POSIX with Node 24, Corepack, git and tar:
//   corepack pnpm install --frozen-lockfile
//   NODE_PATH=/path/to/external/node_modules CHROMIUM_EXECUTABLE=/path/to/chromium \
//     node --test browser-tests/catalog-currency-display.test.mjs
// Requires external Playwright 1.48+ and Chromium. The runner builds the apps from HEAD
// in a temporary directory using the local pnpm store.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { stripVTControlCharacters } from 'node:util';
import {
  ADMIN_TOKEN,
  CATEGORY,
  PRODUCTS,
  SOLD_OUT_PRODUCT,
  startCatalogCurrencyGateway,
} from './fixtures/catalog-currency-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright');

// Next normalizes loopback addresses to localhost when rewriting localized paths.
const APP_HOST = 'localhost';
const STORE_PATH = /^(?:\/en)?\/(?:shop|products\/\d+)$/;
const LOCALES = {
  ko: {
    prefix: '',
    menu: '전체 메뉴 열기',
    language: '언어 선택',
    name: '한국어',
    categories: '카테고리',
    breadcrumb: '카테고리 경로',
    discount: '할인율',
    regular: '정가',
  },
  en: {
    prefix: '/en',
    menu: 'Open menu',
    language: 'Language',
    name: 'English',
    categories: 'Categories',
    breadcrumb: 'Breadcrumb',
    discount: 'Discount',
    regular: 'Regular price',
  },
};
const EXPECTED_PRICES = {
  krwDiscount: {
    ko: { sale: '129,000원', regular: '159,000원', discount: '18%' },
    en: { sale: '₩129,000', regular: '₩159,000', discount: '18%' },
  },
  usdDiscount: {
    ko: { sale: '$89.50', regular: '$117.50', discount: '23%' },
    en: { sale: '$89.50', regular: '$117.50', discount: '23%' },
  },
  usdWithoutDiscount: {
    ko: { sale: '$0.05' },
    en: { sale: '$0.05' },
  },
};

function installWorkspace(scratch) {
  // An archived checkout excludes workstation env files and prior build artifacts.
  const archive = execFileSync('git', ['archive', 'HEAD', 'frontend'], {
    cwd: join(import.meta.dirname, '../..'),
    maxBuffer: 32 * 1024 * 1024,
    timeout: 15_000,
  });
  execFileSync('tar', ['-xf', '-', '-C', scratch], { input: archive, timeout: 15_000 });
  const frontend = join(scratch, 'frontend');
  execFileSync('corepack', ['pnpm', 'install', '--offline', '--frozen-lockfile'], {
    cwd: frontend,
    env: { ...process.env, CI: '1', COREPACK_ENABLE_NETWORK: '0' },
    stdio: 'inherit',
    timeout: 90_000,
  });

  return frontend;
}

async function buildApp(frontend, gatewayOrigin, app) {
  assert.match(gatewayOrigin, /^http:\/\/127\.0\.0\.1:\d+$/);
  const cwd = join(frontend, 'apps', app);
  const next = join(cwd, 'node_modules/next/dist/bin/next');
  const env = {
    PATH: process.env.PATH,
    NODE_OPTIONS: '--dns-result-order=ipv4first',
    NEXT_PUBLIC_SITE_URL: 'https://catalog-currency.test',
    LOCALE_HOSTS: '',
    GATEWAY_URL: gatewayOrigin,
    NEXT_TELEMETRY_DISABLED: '1',
    FORCE_COLOR: '0',
  };
  // Static generation may call the fixture on this event loop.
  const build = spawn(process.execPath, [next, 'build'], {
    cwd,
    env,
    stdio: 'inherit',
    signal: AbortSignal.timeout(120_000),
  });
  const [code, signal] = await once(build, 'exit');
  assert.equal(code, 0, 'Next build exited: ' + (signal ?? code));
  const standalone = join(cwd, '.next', 'standalone', 'apps', app);
  await cp(join(cwd, '.next', 'static'), join(standalone, '.next', 'static'), { recursive: true });
  return { standalone, env, app };
}

async function withApp(t, { standalone, env, app }, exercise) {
  const probe = createServer().listen(0, '127.0.0.1');
  await once(probe, 'listening');
  const { port } = probe.address();
  const released = once(probe, 'close');
  probe.close();
  await released;

  const origin = `http://${APP_HOST}:${port}`;
  const child = spawn(process.execPath, ['server.js'], {
    cwd: standalone,
    env: { ...env, HOSTNAME: APP_HOST, PORT: String(port) },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  const closed = new Promise((resolve) => child.once('close', resolve));
  const timer = new AbortController();
  let output = '';
  const ready = new Promise((resolve, reject) => {
    const append = (chunk) => {
      output = (output + chunk).slice(-12_000);
      if (output.includes(origin) && output.includes('Ready in')) resolve(true);
    };
    child.stdout.on('data', append);
    child.stderr.on('data', append);
    child.once('error', reject);
    child.once('exit', (code, signal) => reject(new Error('Next exited: ' + (signal ?? code))));
  });
  try {
    assert.ok(
      await Promise.race([ready, delay(30_000, false, { signal: timer.signal })]),
      `Loopback ${app} did not become ready`,
    );
    await exercise(origin);
  } catch (error) {
    t.diagnostic(stripVTControlCharacters(output));
    throw error;
  } finally {
    timer.abort();
    child.kill('SIGKILL');
    await closed;
  }
}

function shopPath(locale) {
  return LOCALES[locale].prefix + '/shop';
}

function productPath(locale, productId) {
  return LOCALES[locale].prefix + '/products/' + productId;
}

async function followLink(page, link, url) {
  await Promise.all([page.waitForURL(url), link.click()]);
}

async function switchLanguage(page, origin, from, to, path) {
  const header = page.getByRole('banner');
  await header.getByRole('button', { name: LOCALES[from].menu, exact: true }).click();
  const link = header
    .getByRole('dialog')
    .getByRole('navigation', { name: LOCALES[from].language, exact: true })
    .getByRole('link', { name: LOCALES[to].name, exact: true });
  await followLink(page, link, origin + path);
}

async function assertPrice(page, scope, key, locale) {
  const expected = EXPECTED_PRICES[key][locale];
  const row = scope
    .locator('p:visible')
    .filter({ has: page.getByText(expected.sale, { exact: true }) });
  await row.getByText(expected.sale, { exact: true }).waitFor();

  const regular = row.locator('del');
  if (!expected.regular) {
    assert.equal(await regular.count(), 0);
    assert.equal((await row.innerText()).trim(), expected.sale);
    return;
  }

  await regular.waitFor();
  // The del and percentage include screen-reader labels ahead of the visible values.
  assert.equal(
    (await regular.innerText()).replace(/\s+/g, ' ').trim(),
    `${LOCALES[locale].regular} ${expected.regular}`,
  );
  await row
    .getByText(`${LOCALES[locale].discount} ${expected.discount}`, { exact: true })
    .waitFor();
}

async function assertDetail(page, main, key, product, locale) {
  await main.getByRole('heading', { level: 1, name: product.name[locale], exact: true }).waitFor();
  const category = main
    .getByRole('navigation', { name: LOCALES[locale].breadcrumb, exact: true })
    .getByRole('link', { name: CATEGORY.name[locale], exact: true });
  await category.waitFor();
  assert.equal(
    await category.getAttribute('href'),
    `${shopPath(locale)}?category=${CATEGORY.categoryId}`,
  );
  await assertPrice(page, main, key, locale);
}

async function checkCatalog(page, origin, locale) {
  const main = page.getByRole('main');
  const category = main
    .getByRole('navigation', { name: LOCALES[locale].categories, exact: true })
    .getByRole('link', { name: CATEGORY.name[locale], exact: true });
  await category.waitFor();
  assert.equal(
    await category.getAttribute('href'),
    `${shopPath(locale)}?category=${CATEGORY.categoryId}`,
  );

  for (const [key, product] of Object.entries(PRODUCTS)) {
    const path = productPath(locale, product.productId);
    const card = main
      .getByRole('list')
      .getByRole('link')
      .and(page.locator(`a[href="${path}"]`));
    await card.getByText(product.name[locale], { exact: true }).waitFor();
    await assertPrice(page, card, key, locale);
    await followLink(page, card, origin + path);
    await assertDetail(page, main, key, product, locale);

    if (locale === 'en' && key === 'krwDiscount') {
      await switchLanguage(page, origin, 'en', 'ko', productPath('ko', product.productId));
      await assertDetail(page, main, key, product, 'ko');
    }

    const shop = await page.goto(origin + shopPath(locale));
    assert.equal(shop?.status(), 200);
  }
}

async function withCatalogPage(browser, gateway, origin, exercise) {
  const context = await browser.newContext({
    viewport: { width: 1280, height: 900 },
    serviceWorkers: 'block',
    proxy: { server: gateway.origin, bypass: '<-loopback>,' + new URL(origin).host },
  });
  try {
    await context.route('**/*', (route) => {
      const request = route.request();
      const { origin: target, pathname } = new URL(request.url());
      // Permit read-only catalog navigation and local JS/CSS/font assets.
      if (
        request.method() === 'GET' &&
        target === origin &&
        (STORE_PATH.test(pathname) || pathname.startsWith('/_next/static/'))
      ) {
        return route.continue();
      }
      return route.abort();
    });
    await context.routeWebSocket('**/*', (route) => route.close());
    const page = await context.newPage();
    page.setDefaultTimeout(10_000);
    await exercise(page);
  } finally {
    await context.close();
  }
}

test(
  'catalog cards and details display server money in Korean and English',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-catalog-currency-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const gateway = await startCatalogCurrencyGateway();
    t.after(() => gateway.close());
    const storefront = await buildApp(installWorkspace(scratch), gateway.origin, 'storefront');
    const browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_EXECUTABLE,
      proxy: { server: gateway.origin, bypass: '<-loopback>' },
      timeout: 25_000,
    });
    t.after(() => browser.close());

    await withApp(t, storefront, (origin) =>
      withCatalogPage(browser, gateway, origin, async (page) => {
        const shop = await page.goto(origin + shopPath('ko'));
        assert.equal(shop?.status(), 200);
        await checkCatalog(page, origin, 'ko');
        await switchLanguage(page, origin, 'ko', 'en', shopPath('en'));
        await checkCatalog(page, origin, 'en');
      }),
    );

    const paths = [
      '/api/v1/categories',
      '/api/v1/products',
      ...Object.values(PRODUCTS).map(({ productId }) => '/api/v1/products/' + productId),
    ];
    for (const locale of Object.keys(LOCALES)) {
      for (const pathname of paths) {
        assert.ok(
          gateway.reads.some(
            (read) => read.pathname === pathname && read.locale === locale && read.anonymous,
          ),
          `Expected anonymous ${locale} read of ${pathname}`,
        );
      }
    }
  },
);

async function selectPricedOption(page, product, locale, sale, surcharge) {
  const main = page.getByRole('main');
  assert.equal(await page.locator('html').getAttribute('lang'), locale);
  await main.getByRole('heading', { level: 1, name: product.name[locale], exact: true }).waitFor();

  const groupName = locale === 'ko' ? '마감' : 'Finish';
  const optionName = locale === 'ko' ? '오트 마감' : 'Oat finish';
  const group = main.getByRole('group', { name: groupName, exact: true });
  const option = group.getByRole('radio', { name: optionName, exact: true });
  assert.equal(await option.getAttribute('value'), '31202');
  const label = locale === 'ko' ? '옵션 추가금' : 'Option surcharge';
  const surchargeText = main.getByText(`${label} +${surcharge}`, { exact: true });
  // A restored checked radio must still respond to a new selection.
  if (await option.isChecked()) {
    const standard = group.getByRole('radio', {
      name: locale === 'ko' ? '기본 마감' : 'Standard finish',
      exact: true,
    });
    await standard.press('Space');
    assert.ok(await standard.isChecked());
    await surchargeText.waitFor({ state: 'hidden' });
  }
  await option.press('Space');
  await surchargeText.waitFor();
  assert.ok(await option.isChecked());
  const price = main.locator('p:visible').filter({ has: page.getByText(sale, { exact: true }) });
  await price.getByText(sale, { exact: true }).waitFor();
  assert.equal(await price.locator('del').count(), 0);
  assert.doesNotMatch(await price.innerText(), /%/);
}

test(
  'product locale links and Back recover the same product context',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-catalog-locale-back-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const gateway = await startCatalogCurrencyGateway({ optionPricing: true });
    t.after(() => gateway.close());
    const storefront = await buildApp(installWorkspace(scratch), gateway.origin, 'storefront');
    const browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_EXECUTABLE,
      proxy: { server: gateway.origin, bypass: '<-loopback>' },
      timeout: 25_000,
    });
    t.after(() => browser.close());

    const cases = [
      {
        product: PRODUCTS.krwDiscount,
        from: 'ko',
        to: 'en',
        prices: { ko: ['141,345원', '12,345원'], en: ['₩141,345', '₩12,345'] },
      },
      {
        product: PRODUCTS.usdDiscount,
        from: 'en',
        to: 'ko',
        prices: { ko: ['$92.07', '$2.57'], en: ['$92.07', '$2.57'] },
      },
    ];
    await withApp(t, storefront, async (origin) => {
      for (const { product, from, to, prices } of cases) {
        await t.test(`${product.salePrice.currency} ${from} → ${to} → Back`, () =>
          withCatalogPage(browser, gateway, origin, async (page) => {
            const query = '?utm_source=locale-history&ref=test%20catalog';
            const source = productPath(from, product.productId) + query;
            const target = productPath(to, product.productId) + query;
            assert.equal((await page.goto(origin + source)).status(), 200);
            await selectPricedOption(page, product, from, ...prices[from]);

            const firstRead = gateway.reads.length;
            const [document] = await Promise.all([
              page.waitForResponse(
                (response) =>
                  response.url() === origin + target &&
                  response.request().resourceType() === 'document' &&
                  response.request().isNavigationRequest() &&
                  response.frame() === page.mainFrame(),
              ),
              switchLanguage(page, origin, from, to, target),
            ]);
            assert.equal(document.status(), 200);
            await selectPricedOption(page, product, to, ...prices[to]);
            assert.ok(
              gateway.reads
                .slice(firstRead)
                .some(
                  ({ pathname, locale, anonymous }) =>
                    pathname === '/api/v1/products/' + product.productId &&
                    locale === to &&
                    anonymous,
                ),
              'The switched document reads the same product anonymously in its language',
            );

            await page.goBack();
            assert.equal(page.url(), origin + source);
            const menu = page.getByRole('banner').getByRole('dialog');
            if (await menu.isVisible()) {
              await page.keyboard.press('Escape');
              await menu.waitFor({ state: 'hidden' });
            }
            await selectPricedOption(page, product, from, ...prices[from]);
          }),
        );
      }
    });
  },
);

async function assertRangePrice(page, scope, sale, range, label) {
  const row = scope.locator('p:visible').filter({
    has: page.getByText(range ? sale + '~ ' + label : sale, { exact: true }),
  });
  await row.waitFor();
  assert.equal(await row.getByText('~', { exact: true }).count(), range ? 1 : 0);
}

async function assertOptionPrice(page, scope, expected, locale, range = false) {
  const label = locale === 'ko' ? '부터' : 'from';
  const sale = range ? expected.sale + '~ ' + label : expected.sale;
  const amount = scope.getByText(sale, { exact: true }).and(page.locator(':visible'));
  await amount.waitFor();
  const row = amount.locator('..');
  assert.equal(await row.getByText('~', { exact: true }).count(), range ? 1 : 0);
  if (range)
    assert.equal(await row.getByText('~', { exact: true }).getAttribute('aria-hidden'), 'true');

  if (expected.regular) {
    const regular = row.locator('del');
    await regular.waitFor();
    assert.equal(
      (await regular.innerText()).replace(/\s+/g, ' ').trim(),
      LOCALES[locale].regular + ' ' + expected.regular,
    );
    await row
      .getByText(LOCALES[locale].discount + ' ' + expected.discount, { exact: true })
      .waitFor();
  } else {
    assert.equal(await row.locator('del').count(), 0);
    assert.doesNotMatch(await row.innerText(), /%/);
  }
}

async function chooseFinish(scope, locale, premium) {
  const [groupName, standard, oat] =
    locale === 'ko'
      ? ['마감', '기본 마감', '오트 마감']
      : ['Finish', 'Standard finish', 'Oat finish'];
  const group = scope.getByRole('group', { name: groupName, exact: true });
  const option = group.getByRole('radio', { name: premium ? oat : standard, exact: true });
  assert.equal(await option.getAttribute('value'), premium ? '31202' : '31201');
  await option.press('Space');
  assert.ok(await option.isChecked());
}

test(
  'purchase surfaces recover option prices and discounts in the product currency',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-catalog-option-prices-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const gateway = await startCatalogCurrencyGateway({ optionPricing: true, lookPricing: true });
    t.after(() => gateway.close());
    const storefront = await buildApp(installWorkspace(scratch), gateway.origin, 'storefront');
    const browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_EXECUTABLE,
      proxy: { server: gateway.origin, bypass: '<-loopback>' },
      timeout: 25_000,
    });
    t.after(() => browser.close());
    const premiumPrices = {
      krwDiscount: { ko: '141,345원', en: '₩141,345' },
      usdDiscount: { ko: '$92.07', en: '$92.07' },
    };

    await withApp(t, storefront, async (origin) => {
      for (const locale of Object.keys(LOCALES)) {
        const ko = locale === 'ko';
        for (const [key, localizedPremium] of Object.entries(premiumPrices)) {
          const product = PRODUCTS[key];
          const base = EXPECTED_PRICES[key][locale];
          const premium = { sale: localizedPremium[locale] };
          const detail = origin + productPath(locale, product.productId);
          const label = locale + ' ' + product.salePrice.currency;
          await t.test(label + ' look → detail', () =>
            withCatalogPage(browser, gateway, origin, async (page) => {
              await page.setViewportSize({ width: 375, height: 620 });
              const anchor = PRODUCTS.usdWithoutDiscount.productId;
              assert.equal((await page.goto(origin + productPath(locale, anchor))).status(), 200);
              const look = page.getByRole('region', { name: 'Shop the Look' });
              const item = look
                .getByRole('checkbox', { name: product.name[locale], exact: true })
                .locator('..');
              await assertOptionPrice(page, item, base, locale, true);
              const name = item.locator('label').filter({ hasText: product.name[locale] });
              assert.ok(
                (await name.boundingBox()).width > 0,
                'The narrow look keeps its product name',
              );
              await chooseFinish(item, locale, true);
              await assertOptionPrice(page, item, premium, locale);
              assert.equal(await item.getByText(base.sale, { exact: true }).count(), 0);
              await chooseFinish(item, locale, false);
              await assertOptionPrice(page, item, base, locale);

              const link = item.getByRole('link', {
                name: ko ? '상품 보기' : 'View product',
                exact: true,
              });
              await followLink(page, link, detail);
              await page.setViewportSize({ width: 1280, height: 900 });
              const main = page.getByRole('main');
              await assertOptionPrice(page, main, base, locale, true);
              await chooseFinish(main, locale, true);
              await assertOptionPrice(page, main, premium, locale);
              await chooseFinish(main, locale, false);
              await assertOptionPrice(page, main, base, locale);
              assert.ok(
                gateway.reads.some(
                  (read) =>
                    read.pathname === '/api/v1/products/' + anchor + '/looks' &&
                    read.locale === locale &&
                    read.anonymous,
                ),
              );
            }),
          );

          await t.test(label + ' mobile bar → sheet → panel', () =>
            withCatalogPage(browser, gateway, origin, async (page) => {
              await page.setViewportSize({ width: 375, height: 620 });
              assert.equal((await page.goto(detail)).status(), 200);
              const main = page.getByRole('main');
              const buy = main.getByRole('button', {
                name: ko ? '구매하기' : 'Buy now',
                exact: true,
              });
              const bar = buy.locator('..');
              await buy.waitFor();
              const barBox = await bar.boundingBox();
              assert.ok(barBox.y >= 0 && barBox.y + barBox.height <= 620);
              await assertOptionPrice(page, bar, base, locale, true);
              await buy.click();
              const sheet = main.getByRole('dialog', { name: product.name[locale], exact: true });
              await sheet.waitFor();
              await assertOptionPrice(page, sheet, base, locale, true);
              await chooseFinish(sheet, locale, true);
              await assertOptionPrice(page, sheet, premium, locale);
              await page.keyboard.press('Escape');
              await sheet.waitFor({ state: 'hidden' });
              await assertOptionPrice(page, bar, premium, locale);

              await buy.click();
              await sheet.waitFor();
              await chooseFinish(sheet, locale, false);
              await assertOptionPrice(page, sheet, base, locale);

              await page.keyboard.press('Escape');
              await sheet.waitFor({ state: 'hidden' });
              await assertOptionPrice(page, bar, base, locale);

              const group = main.getByRole('group', { name: ko ? '마감' : 'Finish', exact: true });
              const panel = group.locator('..').locator(':scope > div').first();
              await assertOptionPrice(page, panel, base, locale);
              assert.ok(
                await group
                  .getByRole('radio', { name: ko ? '기본 마감' : 'Standard finish', exact: true })
                  .isChecked(),
              );
              assert.equal(
                await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
                true,
              );
            }),
          );
        }
      }
    });
    assert.deepEqual(gateway.writes, []);
  },
);

test(
  'catalog list and product detail preserve the same currency price and purchase availability',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-catalog-availability-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const gateway = await startCatalogCurrencyGateway({ availabilityPricing: true });
    t.after(() => gateway.close());
    const storefront = await buildApp(installWorkspace(scratch), gateway.origin, 'storefront');
    const browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_EXECUTABLE,
      proxy: { server: gateway.origin, bypass: '<-loopback>' },
      timeout: 25_000,
    });
    t.after(() => browser.close());

    await withApp(t, storefront, async (origin) => {
      for (const locale of ['ko', 'en']) {
        await t.test(locale + ' list → detail', () =>
          withCatalogPage(browser, gateway, origin, async (page) => {
            const main = page.getByRole('main');
            const en = locale === 'en';
            const purchase = main.getByRole('button', {
              name: en ? 'Add to bag' : '장바구니 담기',
              exact: true,
            });
            const rangeLabel = en ? 'from' : '부터';
            const cases = [
              { key: 'krwDiscount' },
              { key: 'usdDiscount', range: true },
              { key: 'usdWithoutDiscount', unavailable: en ? 'No longer sold' : '판매 종료' },
              {
                key: 'usdWithoutDiscount',
                product: SOLD_OUT_PRODUCT,
                unavailable: en ? 'Sold out' : '품절',
              },
            ];

            for (const { key, product = PRODUCTS[key], range = false, unavailable } of cases) {
              const before = gateway.reads.length;
              assert.equal((await page.goto(origin + shopPath(locale))).status(), 200);
              const target = productPath(locale, product.productId);
              const card = main
                .getByRole('list')
                .getByRole('link')
                .and(page.locator(`a[href="${target}"]`));
              const expected = EXPECTED_PRICES[key][locale];
              await card.getByText(product.name[locale], { exact: true }).waitFor();
              await assertRangePrice(page, card, expected.sale, range, rangeLabel);

              if (unavailable) {
                await card.getByText('· ' + unavailable, { exact: true }).waitFor();
              }
              await followLink(page, card, origin + target);
              await main
                .getByRole('heading', { level: 1, name: product.name[locale], exact: true })
                .waitFor();
              await assertRangePrice(page, main, expected.sale, range, rangeLabel);
              assert.ok(await purchase.isDisabled());

              if (unavailable) {
                await main.getByRole('status').filter({ hasText: unavailable }).waitFor();
                assert.equal(await main.getByText('$2.62', { exact: true }).count(), 0);
                assert.equal(await main.getByText(/\+\$2\.57/).count(), 0);
                await assertPrice(page, main, key, locale);
              } else {
                const group = main.getByRole('group', {
                  name: en ? 'Finish' : '마감',
                  exact: true,
                });
                const optionUnavailable =
                  key === 'krwDiscount'
                    ? en
                      ? 'Oat finish (unavailable)'
                      : '오트 마감 (선택 불가)'
                    : en
                      ? 'Oat finish (sold out)'
                      : '오트 마감 (품절)';
                assert.ok(
                  await group
                    .getByRole('radio', { name: optionUnavailable, exact: true })
                    .isDisabled(),
                );

                const standard = group.getByRole('radio', {
                  name: en ? 'Standard finish' : '기본 마감',
                  exact: true,
                });
                assert.equal(await standard.getAttribute('value'), '31201');
                await standard.press('Space');
                assert.ok(await standard.isChecked());
                await assertPrice(page, main, key, locale);
                assert.ok(await purchase.isEnabled());
              }

              const reads = gateway.reads.slice(before);
              for (const pathname of [
                '/api/v1/products',
                '/api/v1/products/' + product.productId,
              ]) {
                assert.ok(
                  reads.some(
                    (read) =>
                      read.pathname === pathname && read.locale === locale && read.anonymous,
                  ),
                  `${locale}: expected anonymous ${pathname}`,
                );
              }
            }
          }),
        );
      }
    });
  },
);

async function withPricingPage(browser, gateway, origin, admin, exercise) {
  const context = await browser.newContext({
    viewport: { width: 1280, height: 900 },
    serviceWorkers: 'block',
    proxy: { server: gateway.origin, bypass: '<-loopback>,' + new URL(origin).host },
  });
  try {
    await context.route('**/*', (route) =>
      new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
    );
    await context.routeWebSocket('**/*', (route) => route.close());
    if (admin) {
      await context.addCookies([
        { name: 'cf_admin_at', value: ADMIN_TOKEN, url: origin, httpOnly: true },
      ]);
    }
    const page = await context.newPage();
    page.setDefaultTimeout(12_000);
    await exercise(page);
  } finally {
    await context.close();
  }
}

async function checkRegistrationCurrency(page, origin) {
  assert.equal((await page.goto(origin + '/products/new')).status(), 200);
  const sale = page.getByLabel(/^판매가 \(/);
  const list = page.getByLabel(/^정가 \(/);
  const surcharge = page.getByLabel('기본 추가금', { exact: true });
  const weight = page.getByLabel('기본 무게(g)', { exact: true });
  const currency = page.getByLabel('통화', { exact: true });
  await page.getByLabel(/^상품명/).fill('합성 가격 전환 상품');
  await page.getByLabel('대표 카테고리', { exact: true }).selectOption(CATEGORY.categoryId);
  await sale.fill('89');
  await list.fill('110');
  await surcharge.fill('5');
  await weight.fill('400');
  await currency.selectOption('USD');
  assert.equal(await page.getByLabel('판매가 (달러, 센트까지)', { exact: true }).inputValue(), '');
  assert.equal(await list.inputValue(), '');
  assert.equal(await surcharge.inputValue(), '');
  assert.equal(await weight.inputValue(), '400');
  await sale.fill('89.');
  await page.getByRole('button', { name: '상품 등록', exact: true }).click();
  await page.getByText(/^달러 금액은 0 이상, 소수 둘째 자리까지/).waitFor();
  assert.equal(await sale.inputValue(), '89.');

  await sale.fill('89.50');
  await list.fill('120.25');
  await surcharge.fill('0.00');
  await currency.selectOption('KRW');
  assert.equal(await page.getByLabel('판매가 (원)', { exact: true }).inputValue(), '');
  assert.equal(await list.inputValue(), '');
  assert.equal(await surcharge.inputValue(), '0');
  assert.equal(await weight.inputValue(), '400');
  assert.equal(await page.getByLabel(/^상품명/).inputValue(), '합성 가격 전환 상품');
}

async function saveUsdPrice(page, origin, gateway) {
  const detail = '/products/' + PRODUCTS.usdDiscount.productId;
  const pricing = detail + '/edit/pricing';
  const pricingApi = '/api/v1/admin' + detail + '/pricing';
  assert.equal((await page.goto(origin + pricing)).status(), 200);
  const sale = page.getByLabel('판매가 (달러, 센트까지)', { exact: true });
  const list = page.getByLabel('정가 (선택, 달러, 센트까지)', { exact: true });
  const save = page.getByRole('button', { name: '저장', exact: true });
  assert.equal(await sale.inputValue(), '89.50');
  assert.equal(await list.inputValue(), '117.50');

  await sale.fill('89.5');
  await list.fill('117.5');
  assert.ok(await save.isDisabled(), 'Equivalent USD input should not enable saving');

  await sale.fill('90.055');
  await save.click();
  await page.getByText(/^달러 금액은 0 이상, 소수 둘째 자리까지/).waitFor();
  assert.equal(await sale.inputValue(), '90.055');
  assert.deepEqual(gateway.writes, []);

  await sale.fill('90.05');
  await list.fill('');
  const saved = page.waitForResponse(
    (response) => response.url() === origin + pricingApi && response.request().method() === 'PUT',
  );
  await save.click();
  assert.equal((await saved).status(), 200);
  await page.waitForURL(origin + detail);
  assert.equal((await page.reload()).status(), 200);
  await page.getByText('$90.05', { exact: true }).waitFor();
  const skuTable = page.getByRole('table', { name: 'SKU 목록' });
  await skuTable.getByText('$0.00', { exact: true }).waitFor();

  assert.equal((await page.goto(origin + pricing)).status(), 200);
  assert.equal(await sale.inputValue(), '90.05');
  assert.equal(await list.inputValue(), '');
  assert.ok(await save.isDisabled(), 'Reopened form matches saved prices');
  assert.deepEqual(gateway.writes, [
    {
      method: 'PUT',
      pathname: pricingApi,
      body: { version: 3, salePrice: { amount: 9005, currency: 'USD' }, listPrice: null },
    },
  ]);
  assert.deepEqual(gateway.adminReads.at(-1), {
    version: 4,
    salePrice: { amount: 9005, currency: 'USD' },
    listPrice: null,
  });
}

test(
  'admin USD price reaches fresh admin reads and the English storefront',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-admin-usd-price-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const gateway = await startCatalogCurrencyGateway({ adminPricing: true });
    t.after(() => gateway.close());
    const frontend = installWorkspace(scratch);
    const admin = await buildApp(frontend, gateway.origin, 'admin');
    const storefront = await buildApp(frontend, gateway.origin, 'storefront');
    const browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_EXECUTABLE,
      proxy: { server: gateway.origin, bypass: '<-loopback>' },
      timeout: 25_000,
    });
    t.after(() => browser.close());

    await withApp(t, admin, (origin) =>
      withPricingPage(browser, gateway, origin, true, async (page) => {
        await checkRegistrationCurrency(page, origin);
        assert.deepEqual(gateway.writes, []);
        await saveUsdPrice(page, origin, gateway);
      }),
    );
    await withApp(t, storefront, (origin) =>
      withPricingPage(browser, gateway, origin, false, async (page) => {
        const { usdDiscount, krwDiscount } = PRODUCTS;
        const shop = '/en/shop';
        assert.equal((await page.goto(origin + shop)).status(), 200);
        const main = page.getByRole('main');
        const card = (product) => main.locator(`a[href="${productPath('en', product.productId)}"]`);
        await card(usdDiscount).getByText('$90.05', { exact: true }).waitFor();
        assert.equal(await card(usdDiscount).locator('del').count(), 0);
        await card(krwDiscount).getByText('₩129,000', { exact: true }).waitFor();

        const path = productPath('en', usdDiscount.productId);
        await followLink(page, card(usdDiscount), origin + path);
        await main.getByRole('heading', { level: 1, name: usdDiscount.name.en }).waitFor();
        await main.getByText('$90.05', { exact: true }).first().waitFor();
        assert.equal(await main.getByText('$117.50', { exact: true }).count(), 0);
        assert.ok(
          gateway.reads.some(
            ({ pathname, locale, anonymous }) =>
              pathname === '/api/v1/products/' + usdDiscount.productId &&
              locale === 'en' &&
              anonymous,
          ),
        );
      }),
    );
  },
);
