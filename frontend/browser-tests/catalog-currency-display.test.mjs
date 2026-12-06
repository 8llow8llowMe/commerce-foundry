// From frontend/ on POSIX with Node 24, Corepack, git and tar:
//   corepack pnpm install --frozen-lockfile
//   NODE_PATH=/path/to/external/node_modules CHROMIUM_EXECUTABLE=/path/to/chromium \
//     node --test browser-tests/catalog-currency-display.test.mjs
// Requires external Playwright 1.48+ and Chromium. The runner builds storefront from HEAD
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
  CATEGORY,
  PRODUCTS,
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

async function buildStorefront(scratch, gatewayOrigin) {
  assert.match(gatewayOrigin, /^http:\/\/127\.0\.0\.1:\d+$/);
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

  const cwd = join(frontend, 'apps', 'storefront');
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
  const standalone = join(cwd, '.next', 'standalone', 'apps', 'storefront');
  await cp(join(cwd, '.next', 'static'), join(standalone, '.next', 'static'), { recursive: true });
  return { standalone, env };
}

async function withStorefront(t, { standalone, env }, exercise) {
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
      'Loopback storefront did not become ready',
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

test(
  'catalog cards and details display server money in Korean and English',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-catalog-currency-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const gateway = await startCatalogCurrencyGateway();
    t.after(() => gateway.close());
    const storefront = await buildStorefront(scratch, gateway.origin);
    const browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_EXECUTABLE,
      proxy: { server: gateway.origin, bypass: '<-loopback>' },
      timeout: 25_000,
    });
    t.after(() => browser.close());

    await withStorefront(t, storefront, async (origin) => {
      const context = await browser.newContext({
        viewport: { width: 1280, height: 900 },
        serviceWorkers: 'block',
        proxy: { server: gateway.origin, bypass: '<-loopback>,' + new URL(origin).host },
      });
      try {
        await context.route('**/*', (route) => {
          const request = route.request();
          const { origin: target, pathname } = new URL(request.url());
          // Permit catalog navigation and local JS/CSS/font assets only.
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
        const shop = await page.goto(origin + shopPath('ko'));
        assert.equal(shop?.status(), 200);
        await checkCatalog(page, origin, 'ko');
        await switchLanguage(page, origin, 'ko', 'en', shopPath('en'));
        await checkCatalog(page, origin, 'en');
      } finally {
        await context.close();
      }
    });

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
