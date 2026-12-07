// From frontend/ on POSIX with Node 24, Corepack, git and tar:
//   corepack pnpm install --frozen-lockfile
//   NODE_PATH=/path/to/external/node_modules CHROMIUM_EXECUTABLE=/path/to/chromium \
//     node --test browser-tests/catalog-product-locale-seo.test.mjs
// Requires external Playwright 1.48+ and Chromium. The runner archives frontend from HEAD
// and installs from the local pnpm store before building the storefront.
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
  NOT_FOUND_PRODUCT_ID,
  PARTIALLY_TRANSLATED_PRODUCT,
  PRODUCT_COPY,
  UNAVAILABLE_PRODUCT_ID,
  VISIBLE_PRODUCT_ID,
  startCatalogProductGateway,
} from './fixtures/catalog-product-seo-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright');

const SITE_ORIGIN = 'https://catalog-seo.test';
const APP_HOST = 'localhost';
const QUERY = '?utm_source=locale-seo&probe=product-detail';
const DEDICATED_HOSTS = { ko: 'ko.catalog-seo.test', en: 'en.catalog-seo.test' };
const TWITTERBOT = 'Twitterbot/1.0';
const LOCALES = {
  ko: {
    prefix: '',
    browserLanguage: 'en-US',
    unavailable: '상품 정보를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.',
    reload: '다시 불러오기',
  },
  en: {
    prefix: '/en',
    browserLanguage: 'ko-KR',
    unavailable: 'We could not load this product. Please try again in a moment.',
    reload: 'Reload',
  },
};

async function buildStorefront(scratch, gatewayOrigin, localeHosts) {
  const gateway = new URL(gatewayOrigin);
  assert.equal(gateway.hostname, '127.0.0.1');
  assert.equal(gateway.protocol, 'http:');
  assert.equal(gateway.origin, gatewayOrigin);
  assert.ok(gateway.port);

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
    NEXT_PUBLIC_SITE_URL: SITE_ORIGIN,
    LOCALE_HOSTS: localeHosts,
    GATEWAY_URL: gatewayOrigin,
    NEXT_TELEMETRY_DISABLED: '1',
    FORCE_COLOR: '0',
  };
  // Static generation may read the fixture, whose server shares this event loop.
  const build = spawn(process.execPath, [next, 'build'], {
    cwd,
    env,
    stdio: 'inherit',
    signal: AbortSignal.timeout(120_000),
  });
  const [exitCode, signal] = await once(build, 'exit');
  assert.equal(exitCode, 0, 'Next build exited: ' + (signal ?? exitCode));
  const standalone = join(cwd, '.next', 'standalone', 'apps', 'storefront');
  await cp(join(cwd, '.next', 'static'), join(standalone, '.next', 'static'), { recursive: true });
  return { standalone, env };
}

async function withStorefront(t, { standalone, env }, exercise) {
  // The generated standalone entry point treats PORT=0 as its default port.
  const portProbe = createServer().listen(0, '127.0.0.1');
  await once(portProbe, 'listening');
  const { port } = portProbe.address();
  const released = once(portProbe, 'close');
  portProbe.close();
  await released;

  const child = spawn(process.execPath, ['server.js'], {
    cwd: standalone,
    env: { ...env, HOSTNAME: APP_HOST, PORT: String(port) },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  const closed = new Promise((resolve) => child.once('close', resolve));
  let output = '';
  const ready = new Promise((resolve, reject) => {
    const append = (chunk) => {
      output = (output + chunk).slice(-12_000);
      const local = /Local:\s+(http:\/\/localhost:\d+)(?=\s)/.exec(output);
      if (local && /Ready in/.test(output)) resolve(local[1]);
    };
    child.stdout.on('data', append);
    child.stderr.on('data', append);
    child.once('error', reject);
    child.once('exit', (code, signal) => reject(new Error('Next exited: ' + (signal ?? code))));
  });
  const timer = new AbortController();
  try {
    const origin = await Promise.race([ready, delay(30_000, undefined, { signal: timer.signal })]);
    assert.equal(
      origin,
      'http://' + APP_HOST + ':' + port,
      'The loopback storefront did not start',
    );
    await exercise(origin, () => stripVTControlCharacters(output));
  } catch (error) {
    t.diagnostic(stripVTControlCharacters(output));
    throw error;
  } finally {
    timer.abort();
    child.kill('SIGKILL');
    await closed;
  }
}

async function withPage(browser, proxy, origin, userAgent, exercise) {
  const appHost = new URL(origin).host;
  const context = await browser.newContext({
    javaScriptEnabled: false,
    serviceWorkers: 'block',
    // Remove Chromium's implicit loopback bypass and permit only the storefront host and port.
    proxy: { server: proxy, bypass: '<-loopback>,' + appHost },
    userAgent,
  });
  try {
    await context.route('**/*', (route) => {
      const url = new URL(route.request().url());
      // The image optimizer can make its own outbound request.
      if (url.origin !== origin || url.pathname === '/_next/image') return route.abort();
      return route.continue();
    });
    await context.routeWebSocket('**/*', (route) => {
      const url = new URL(route.url());
      if (url.protocol === 'ws:' && url.host === appHost) return route.connectToServer();
      return route.close();
    });
    const page = await context.newPage();
    page.setDefaultTimeout(10_000);
    await exercise(page);
  } finally {
    await context.close();
  }
}

function productPath(locale, productId) {
  return LOCALES[locale].prefix + '/products/' + productId;
}

async function openProduct(
  page,
  origin,
  gateway,
  locale,
  productId,
  upstreamStatus,
  { query = '', forwardedHost } = {},
) {
  const path = forwardedHost ? '/products/' + productId : productPath(locale, productId);
  const url = origin + path + query;
  // The storefront route selects the locale even when the browser prefers the other language.
  await page.setExtraHTTPHeaders({
    'Accept-Language': LOCALES[locale].browserLanguage,
    ...(forwardedHost && { 'x-forwarded-host': forwardedHost }),
  });
  const start = gateway.productReads.length;
  const response = await page.goto(url);
  assert.ok(response, 'Expected a document response');
  const request = response.request();
  assert.equal(request.resourceType(), 'document');
  assert.equal(request.redirectedFrom(), null);
  assert.equal(request.url(), url);
  assert.equal(page.url(), url);
  assert.match(await response.headerValue('content-type'), /^text\/html\b/);

  const reads = gateway.productReads.slice(start);
  assert.ok(reads.length > 0, 'The storefront read the product through the loopback gateway');
  for (const read of reads) {
    assert.deepEqual(read, {
      productId,
      acceptLanguage: locale,
      anonymous: true,
      status: upstreamStatus,
    });
  }
  return response;
}

async function readResponseSeo(page, response) {
  const source = await response.text();
  const head = /<head\b[^>]*>[\s\S]*?<\/head>/i.exec(source)?.[0];
  assert.ok(head, 'Expected a head element in the response');
  // Parse the actual response in an inert document. Inline scripts and the live page DOM
  // cannot supply these elements, including when React streams metadata after </head>.
  return page.evaluate(
    ({ source, head }) => {
      const read = (markup) => {
        const doc = new DOMParser().parseFromString(markup, 'text/html');
        const attributes = (selector, attribute) =>
          [...doc.querySelectorAll(selector)].map((element) => element.getAttribute(attribute));
        return {
          lang: doc.documentElement.getAttribute('lang'),
          title: doc.title,
          description: attributes('meta[name="description"]', 'content'),
          canonical: attributes('link[rel~="canonical"]', 'href'),
          alternates: [...doc.querySelectorAll('link[rel~="alternate"][hreflang]')]
            .map((link) => [link.getAttribute('hreflang'), link.getAttribute('href')])
            .sort(),
          productTitles: attributes('meta[property="og:title"]', 'content'),
          productDescriptions: attributes('meta[property="og:description"]', 'content'),
          robots: attributes('meta[name="robots"]', 'content'),
        };
      };
      return { document: read(source), head: read(head) };
    },
    { source, head },
  );
}

function assertProductSeo(seo, locale, { name, summary }, { ko, en }) {
  assert.deepEqual(seo.canonical, [locale === 'ko' ? ko : en]);
  assert.deepEqual(seo.alternates, [
    ['en', en],
    ['ko', ko],
    ['x-default', ko],
  ]);
  assert.ok(seo.title.includes(name), 'Expected the product name in the title: ' + seo.title);
  assert.deepEqual(seo.description, [summary]);
  assert.deepEqual(seo.productTitles, [name]);
  assert.deepEqual(seo.productDescriptions, [summary]);
}

function assertNoProductSeo(seo) {
  assert.deepEqual(seo.canonical, []);
  assert.deepEqual(seo.alternates, []);
  assert.deepEqual(seo.productTitles, []);
  assert.deepEqual(seo.productDescriptions, []);
  for (const { name, summary } of Object.values(PRODUCT_COPY)) {
    assert.ok(!seo.title.includes(name));
    assert.ok(seo.description.every((description) => !description?.includes(summary)));
  }
}

function hasNoindex(robots) {
  return robots.some((value) =>
    value
      ?.toLowerCase()
      .split(/[\s,]+/)
      .includes('noindex'),
  );
}

async function checkProductPages(page, origin, gateway, locale, crawler) {
  const visible = await openProduct(page, origin, gateway, locale, VISIBLE_PRODUCT_ID, 200, {
    query: QUERY,
  });
  assert.equal(visible.status(), 200);
  const visibleSeo = await readResponseSeo(page, visible);
  const urls = {
    ko: SITE_ORIGIN + '/products/' + VISIBLE_PRODUCT_ID,
    en: SITE_ORIGIN + '/en/products/' + VISIBLE_PRODUCT_ID,
  };
  assert.equal(visibleSeo.document.lang, locale);
  assertProductSeo(visibleSeo.document, locale, PRODUCT_COPY[locale], urls);
  assert.equal(hasNoindex(visibleSeo.document.robots), false, 'Expected an indexable product');
  // Next serves blocking metadata to HTML-limited bots, including Twitterbot by default.
  if (crawler) assertProductSeo(visibleSeo.head, locale, PRODUCT_COPY[locale], urls);

  const main = page.locator('main');
  const { name, summary } = PRODUCT_COPY[locale];
  await main.getByRole('heading', { level: 1, name, exact: true }).waitFor();
  await main
    .locator(':visible')
    .and(main.getByText(summary, { exact: true }))
    .waitFor();
  assert.equal(await page.locator('html').getAttribute('lang'), locale);

  const missing = await openProduct(page, origin, gateway, locale, NOT_FOUND_PRODUCT_ID, 404);
  assert.equal(missing.status(), 404);
  const missingSeo = await readResponseSeo(page, missing);
  assertNoProductSeo(missingSeo.document);
  assert.ok(
    hasNoindex(missingSeo.head.robots),
    'Expected a noindex directive on the original 404 document head',
  );

  const unavailable = await openProduct(page, origin, gateway, locale, UNAVAILABLE_PRODUCT_ID, 503);
  assert.equal(unavailable.status(), 200);
  const unavailableSeo = await readResponseSeo(page, unavailable);
  assert.equal(unavailableSeo.document.lang, locale);
  assertNoProductSeo(unavailableSeo.document);
  await main.getByText(LOCALES[locale].unavailable, { exact: true }).waitFor();
  const reload = main.getByRole('link', { name: LOCALES[locale].reload, exact: true });
  assert.equal(await reload.getAttribute('href'), productPath(locale, UNAVAILABLE_PRODUCT_ID));
}

async function withProductBrowser(t, localeHosts, exercise) {
  const scratch = await mkdtemp(join(tmpdir(), 'cf-catalog-seo-'));
  try {
    const gateway = await startCatalogProductGateway();
    t.after(() => gateway.close());
    const storefront = await buildStorefront(scratch, gateway.origin, localeHosts);
    const browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_EXECUTABLE,
      // Browser-level traffic also goes through the non-forwarding fixture.
      proxy: { server: gateway.origin, bypass: '<-loopback>' },
      timeout: 25_000,
    });
    t.after(() => browser.close());
    await withStorefront(t, storefront, (origin, logs) =>
      exercise({ browser, origin, gateway, logs }),
    );
  } finally {
    await rm(scratch, { recursive: true, force: true, maxRetries: 3 });
  }
}

test(
  'product detail sends locale-specific SEO markup in the initial HTML',
  { timeout: 240_000 },
  async (t) => {
    await withProductBrowser(t, '', async ({ browser, origin, gateway, logs }) => {
      for (const [client, userAgent] of [
        ['Chromium', undefined],
        ['Twitterbot', TWITTERBOT],
      ]) {
        await withPage(browser, gateway.origin, origin, userAgent, async (page) => {
          for (const locale of Object.keys(LOCALES)) {
            await t.test(client + ' ' + locale, async (caseTest) => {
              try {
                await checkProductPages(page, origin, gateway, locale, Boolean(userAgent));
              } catch (error) {
                caseTest.diagnostic(logs());
                throw error;
              }
            });
          }
        });
      }
    });
  },
);

test(
  'product detail keeps dedicated-host SEO URLs when an English summary falls back to Korean',
  { timeout: 240_000 },
  async (t) => {
    const { id, names, summary } = PARTIALLY_TRANSLATED_PRODUCT;
    const urls = {
      ko: 'https://' + DEDICATED_HOSTS.ko + '/products/' + id,
      en: 'https://' + DEDICATED_HOSTS.en + '/products/' + id,
    };
    const localeHosts = 'ko=' + DEDICATED_HOSTS.ko + ',en=' + DEDICATED_HOSTS.en;
    await withProductBrowser(t, localeHosts, async ({ browser, origin, gateway }) => {
      await withPage(browser, gateway.origin, origin, TWITTERBOT, async (page) => {
        for (const locale of Object.keys(DEDICATED_HOSTS)) {
          await t.test('Twitterbot ' + locale, async () => {
            // Preserve the synthetic host via the same header as the edge, on loopback HTTP.
            const response = await openProduct(page, origin, gateway, locale, id, 200, {
              query: QUERY,
              forwardedHost: DEDICATED_HOSTS[locale],
            });
            assert.equal(response.status(), 200);
            const seo = await readResponseSeo(page, response);
            const copy = { name: names[locale], summary };
            assert.equal(seo.document.lang, locale);
            assertProductSeo(seo.document, locale, copy, urls);
            assertProductSeo(seo.head, locale, copy, urls);
            assert.equal(hasNoindex(seo.document.robots), false);
          });
        }
      });
    });
  },
);
