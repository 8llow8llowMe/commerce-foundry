// From frontend/ on POSIX with Node 24 and external Playwright 1.48+:
//   corepack pnpm install --frozen-lockfile
//   GATEWAY_URL=http://127.0.0.1:9 NEXT_PUBLIC_SITE_URL=http://localhost LOCALE_HOSTS='' \
//     NEXT_TELEMETRY_DISABLED=1 corepack pnpm build --filter=@cf/storefront
//   NODE_PATH=/path/to/external/node_modules CHROMIUM_EXECUTABLE=/path/to/chromium \
//     node --test browser-tests/public-page-grid-responsive-contract.test.mjs
// The runner copies the standalone build and serves it with a loopback-only gateway.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { stripVTControlCharacters } from 'node:util';

const { chromium } = createRequire(import.meta.url)('playwright');

const GATEWAY_HOST = '127.0.0.1';
// Match the standalone origin that Next uses for internal locale rewrites.
const APP_HOST = 'localhost';
const SITE_ORIGIN = 'http://localhost';
const HTML_ONLY_BOT = 'Twitterbot/1.0';
const PAGE_PATH = '/api/v1/pages/';
const PRODUCT_ID = '9007199254740993';
const PRODUCT_PATH = '/api/v1/products/' + PRODUCT_ID;
const PUBLISHED_SLUG = 'published-grid';
const COMPATIBILITY_SLUG = 'published-grid-with-extra-fields';
const LONG_COPY = 'FixtureDocumentCopyWithoutBreaks'.repeat(24);
const LONG_PRODUCT_NAME = 'FixtureProductNameWithoutBreaks'.repeat(3);
const BOLD_TEXT = 'Fixture introduction';
const ITALIC_TEXT = 'fixture editorial phrase';
const LAST_TEXT = 'Fixture closing copy';
const UNKNOWN_TEXT = 'fixture-unknown-block-content';
const DRAFT_TEXT = 'fixture-private-draft';
const SEO_TITLE = 'fixture-uncontracted-page-title';
const SEO_DESCRIPTION = 'fixture-uncontracted-page-description';
const ERROR_TEXT = 'fixture-private-gateway-detail';
const CUSTOMER_COOKIE = 'fixture-customer-session';

const LOCALES = {
  ko: { prefix: '', notFound: '준비 중이거나 없는 페이지입니다.', home: '메인으로' },
  en: {
    prefix: '/en',
    notFound: 'This page is coming soon or does not exist.',
    home: 'Back to home',
  },
};

const PAGE_FAILURES = {
  'unpublished-grid': { status: 404, code: 'PAGE_DOCUMENT_001' },
  'absent-grid': { status: 404, code: 'PAGE_DOCUMENT_001' },
  'upstream-missing': { status: 404, code: 'GATEWAY_001' },
  'upstream-unauthorized': { status: 401, code: 'SECURITY_001' },
  'upstream-forbidden': { status: 403, code: 'SECURITY_005' },
  'upstream-unavailable': { status: 503, code: 'COMMON_000' },
};

const PUBLISHED_BLOCKS = [
  {
    type: 'text',
    desktopSpan: 5,
    mobileSpan: 12,
    runs: [
      { text: BOLD_TEXT, marks: ['bold'] },
      { text: ' ', marks: [] },
      { text: ITALIC_TEXT, marks: ['italic'] },
      { text: ' ' + LONG_COPY, marks: [] },
    ],
  },
  // The product block uses the ID and spans saved by the authoring contract.
  { type: 'product', desktopSpan: 7, mobileSpan: 10, productId: PRODUCT_ID },
  { type: 'text', desktopSpan: 12, mobileSpan: 12, runs: [{ text: LAST_TEXT, marks: [] }] },
];

const UNSUPPORTED_STYLE = {
  borderRadius: '36px',
  boxShadow: '0 0 20px blue',
  backgroundImage: 'linear-gradient(red, blue)',
};
const COMPATIBILITY_BLOCKS = [
  { ...PUBLISHED_BLOCKS[0], style: UNSUPPORTED_STYLE, className: 'fixture-unsupported-class' },
  {
    type: 'fixture-unknown-block',
    desktopSpan: 12,
    mobileSpan: 12,
    runs: [{ text: UNKNOWN_TEXT, marks: [] }],
  },
  { ...PUBLISHED_BLOCKS[1], style: UNSUPPORTED_STYLE, href: '/fixture-unsupported-link' },
  PUBLISHED_BLOCKS[2],
];

const EMPTY_DOCUMENTS = {
  'empty-grid': JSON.stringify({ schemaVersion: 1, blocks: [] }),
  'unsupported-grid': JSON.stringify({ schemaVersion: 1, blocks: [COMPATIBILITY_BLOCKS[1]] }),
  'malformed-grid': '{',
  'unresolved-grid': JSON.stringify({
    schemaVersion: 1,
    blocks: [{ type: 'product', desktopSpan: 12, mobileSpan: 12, productId: '7' }],
  }),
};

function productFor(locale) {
  const salePrice = { amount: 1200, currency: locale === 'en' ? 'USD' : 'KRW' };
  const saleStatus = {
    code: 'ON_SALE',
    name: locale === 'en' ? 'On sale' : '판매중',
    description: locale === 'en' ? 'Available for purchase.' : '구매할 수 있습니다.',
  };
  return {
    productId: PRODUCT_ID,
    name: LONG_PRODUCT_NAME,
    summary: null,
    categoryPath: [],
    thumbnail: null,
    images: [],
    descriptionHtml: null,
    salePrice,
    listPrice: null,
    discountRate: null,
    saleStatus,
    maxQuantityPerOrder: null,
    optionGroups: [],
    skus: [
      {
        skuId: '9007199254740994',
        optionValueIds: [],
        additionalPrice: { amount: 0, currency: salePrice.currency },
        salePrice,
        saleStatus,
      },
    ],
    customOrder: null,
    preorder: null,
    contentBlocks: [],
  };
}

function send(response, status, { code = null, message = null, body = null } = {}) {
  response.writeHead(status, {
    'content-type': 'application/json',
    'cache-control': 'no-store',
    vary: 'Accept-Language',
  });
  response.end(
    JSON.stringify({
      dataHeader: {
        success: status < 400,
        resultCode: code,
        resultMessage: message,
        fieldErrors: null,
      },
      dataBody: body,
    }),
  );
}

async function startGateway(t) {
  const reads = [];
  const server = createServer((request, response) => {
    const { method, url: path, headers } = request;
    if (!path.startsWith('/')) return send(response, 404);
    // Public layout lookups fall back independently of the page document.
    if (
      method === 'GET' &&
      (/^\/api\/v1\/store\/(?:profile|footer|navigation|brand-assets)(?:\?|$)/.test(path) ||
        path === '/api/v1/categories/availability?market=KR')
    ) {
      return send(response, 404);
    }
    const locale = headers['accept-language'];
    reads.push({
      method,
      path,
      locale,
      anonymous: headers.authorization === undefined && headers.cookie === undefined,
    });

    if (method === 'GET' && path === PRODUCT_PATH) {
      return send(response, 200, { body: productFor(locale) });
    }
    if (method === 'GET' && path.startsWith(PAGE_PATH)) {
      const slug = path.slice(PAGE_PATH.length);
      if (slug === PUBLISHED_SLUG || slug === COMPATIBILITY_SLUG) {
        const blocks = slug === PUBLISHED_SLUG ? PUBLISHED_BLOCKS : COMPATIBILITY_BLOCKS;
        const extra =
          slug === COMPATIBILITY_SLUG
            ? {
                draft: DRAFT_TEXT,
                title: SEO_TITLE,
                description: SEO_DESCRIPTION,
                locales: ['ko', 'en'],
              }
            : {};
        const documentJson = JSON.stringify({ schemaVersion: 1, blocks, ...extra });
        return send(response, 200, { body: { documentJson, ...extra } });
      }
      if (Object.hasOwn(EMPTY_DOCUMENTS, slug)) {
        return send(response, 200, { body: { documentJson: EMPTY_DOCUMENTS[slug] } });
      }
      if (slug === 'invalid-envelope') {
        response.writeHead(200, { 'content-type': 'application/json' });
        return response.end(JSON.stringify({ documentJson: ERROR_TEXT }));
      }
      if (Object.hasOwn(PAGE_FAILURES, slug)) {
        const { status, code } = PAGE_FAILURES[slug];
        return send(response, status, { code, message: ERROR_TEXT });
      }
    }
    return send(response, 404, { code: 'FIXTURE_ROUTE_NOT_FOUND' });
  });
  // The browser also uses this server as a proxy that never forwards traffic.
  server.on('connect', (_request, socket) => socket.destroy());
  server.listen(0, GATEWAY_HOST);
  t.after(async () => {
    const closed = once(server, 'close');
    server.close();
    server.closeAllConnections();
    await closed;
  });
  await once(server, 'listening');
  return { origin: 'http://' + GATEWAY_HOST + ':' + server.address().port, reads };
}

async function availablePort() {
  // Standalone falls back to its default port when given PORT=0.
  const probe = createServer().listen(0, APP_HOST);
  await once(probe, 'listening');
  const { port } = probe.address();
  const closed = once(probe, 'close');
  probe.close();
  await closed;
  return port;
}

async function withStorefront(t, app, gateway, flag, exercise) {
  const port = await availablePort();
  const origin = 'http://' + APP_HOST + ':' + port;
  const child = spawn(process.execPath, ['server.js'], {
    cwd: app,
    env: {
      PATH: process.env.PATH,
      NODE_OPTIONS: '--dns-result-order=ipv4first',
      HOSTNAME: APP_HOST,
      PORT: String(port),
      GATEWAY_URL: gateway.origin,
      LOCALE_HOSTS: '',
      NEXT_TELEMETRY_DISABLED: '1',
      FORCE_COLOR: '0',
      STOREFRONT_PUBLIC_PAGE_RENDERER_ENABLED: flag,
    },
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
      await Promise.race([ready, delay(25_000, false, { signal: timer.signal })]),
      'Standalone storefront did not start',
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

async function withPage(
  browser,
  gateway,
  origin,
  javaScriptEnabled,
  exercise,
  { allowRsc = false, userAgent } = {},
) {
  const context = await browser.newContext({
    javaScriptEnabled,
    userAgent,
    serviceWorkers: 'block',
    proxy: { server: gateway.origin, bypass: '<-loopback>,' + new URL(origin).host },
  });
  try {
    await context.route('**/*', (route) => {
      const { origin: requestOrigin, pathname } = new URL(route.request().url());
      return requestOrigin === origin &&
        (route.request().isNavigationRequest() ||
          pathname.startsWith('/_next/static/') ||
          (allowRsc && route.request().headers().rsc === '1'))
        ? route.continue()
        : route.abort();
    });
    const page = await context.newPage();
    page.setDefaultTimeout(8_000);
    await exercise(page, context);
  } finally {
    await context.close();
  }
}

async function openPage(page, origin, locale, slug, query = '') {
  const url = origin + LOCALES[locale].prefix + '/pages/' + slug + query;
  const response = await page.goto(url);
  assert.ok(response, url);
  assert.equal(response.request().resourceType(), 'document', url);
  assert.equal(response.request().redirectedFrom(), null, url);
  assert.equal(response.url(), url);
  assert.equal(page.url(), url);
  assert.match(await response.headerValue('content-type'), /^text\/html\b/);
  return response;
}

function assertReads(gateway, start, locale, paths) {
  assert.deepEqual(
    gateway.reads.slice(start),
    paths.map((path) => ({ method: 'GET', path, locale, anonymous: true })),
  );
}

async function readResponseSeo(page, source) {
  const head = /<head\b[^>]*>[\s\S]*?<\/head>/i.exec(source)?.[0];
  assert.ok(head, 'Expected a head in the original response');
  // Parse the served HTML without running its scripts or using the live DOM.
  return page.evaluate(
    ({ source, head }) => {
      const read = (html) => {
        const doc = new DOMParser().parseFromString(html, 'text/html');
        const attrs = (selector, attribute) =>
          [...doc.querySelectorAll(selector)].map((element) => element.getAttribute(attribute));
        return {
          title: doc.title,
          description: attrs('meta[name="description"]', 'content'),
          canonical: attrs('link[rel~="canonical"]', 'href'),
          alternates: attrs('link[hreflang]', 'hreflang'),
          openGraphCopy: attrs(
            'meta[property="og:title"], meta[property="og:description"]',
            'content',
          ),
          robots: attrs('meta[name="robots"]', 'content').flatMap((value) =>
            value.toLowerCase().split(/[\s,]+/),
          ),
        };
      };
      return { document: read(source), head: read(head) };
    },
    { source, head },
  );
}

function assertPublishedSeo(seo, locale, slug) {
  assert.deepEqual(seo.canonical, [SITE_ORIGIN + LOCALES[locale].prefix + '/pages/' + slug]);
  assert.deepEqual(seo.alternates, []);
  assert.deepEqual(seo.openGraphCopy, []);
  assert.ok(seo.title);
  assert.equal(seo.description.length, 1);
  assert.ok(seo.description[0]);
  for (const marker of [
    slug,
    BOLD_TEXT,
    LONG_PRODUCT_NAME,
    DRAFT_TEXT,
    SEO_TITLE,
    SEO_DESCRIPTION,
  ]) {
    assert.ok(!seo.title.includes(marker) && !seo.description[0].includes(marker), marker);
  }
  assert.ok(!seo.robots.includes('noindex'));
}

function assertNoPageSeo(seo) {
  assert.deepEqual(seo.canonical, []);
  assert.deepEqual(seo.alternates, []);
  assert.deepEqual(seo.openGraphCopy, []);
  assert.ok(!seo.robots.includes('index'));
}

async function assertLayout(grid, width) {
  const layout = await grid.evaluate(async (node) => {
    await document.fonts.ready;
    const lanes = node.querySelector('[data-page-document-lanes]');
    const blocks = [...lanes.children];
    const gridBounds = node.getBoundingClientRect();
    const copy = document.createRange();
    copy.selectNodeContents(blocks[0].querySelector('p'));
    const copyBounds = copy.getBoundingClientRect();
    const bounds = (element) => {
      const { left, right, top, bottom } = element.getBoundingClientRect();
      return { left, right, top, bottom };
    };
    return {
      windowWidth: window.innerWidth,
      contentWidth: gridBounds.width,
      documentOverflow: document.documentElement.scrollWidth - document.documentElement.clientWidth,
      gridOverflow: node.scrollWidth - node.clientWidth,
      laneOverflow: lanes.scrollWidth - lanes.clientWidth,
      tracks: getComputedStyle(lanes).gridTemplateColumns.split(' ').length,
      spans: blocks.map((block) => getComputedStyle(block).gridColumnStart),
      rectangles: blocks.map(bounds),
      copy: { right: copyBounds.right, left: copyBounds.left, lines: copy.getClientRects().length },
      overflowingElements: [...lanes.querySelectorAll('*')]
        .filter((element) => {
          const { left, right } = bounds(element);
          const block = element.closest('[data-block-type]');
          const column = bounds(block);
          return left < column.left - 1 || right > column.right + 1;
        })
        .map((element) => element.tagName),
      decoratedElements: [node, lanes, ...lanes.querySelectorAll('*')]
        .filter((element) => {
          const style = getComputedStyle(element);
          return (
            style.borderRadius !== '0px' ||
            style.boxShadow !== 'none' ||
            style.backgroundImage.includes('gradient(')
          );
        })
        .map((element) => element.tagName),
    };
  });
  const detail = width + 'px: ' + JSON.stringify(layout);
  const desktop = width === 1440;
  assert.equal(layout.windowWidth, width, detail);
  assert.equal(layout.contentWidth >= 768, desktop, detail);
  assert.equal(layout.tracks, 12, detail);
  assert.deepEqual(
    layout.spans,
    desktop ? ['span 5', 'span 7', 'span 12'] : ['span 12', 'span 10', 'span 12'],
    detail,
  );
  assert.deepEqual(
    [layout.documentOverflow, layout.gridOverflow, layout.laneOverflow],
    [0, 0, 0],
    detail,
  );
  assert.deepEqual(layout.overflowingElements, [], detail);
  assert.deepEqual(layout.decoratedElements, [], detail);
  const [intro, product, ending] = layout.rectangles;
  assert.ok(layout.copy.left >= intro.left - 1 && layout.copy.right <= intro.right + 1, detail);
  assert.ok(layout.copy.lines > 3, detail);
  if (desktop) {
    assert.equal(intro.top, product.top, detail);
    assert.ok(intro.right < product.left, detail);
  } else {
    assert.ok(intro.bottom < product.top, detail);
  }
  assert.ok(product.bottom < ending.top, detail);
  return layout.contentWidth;
}

async function assertPublished(t, page, origin, gateway, locale, slug, width) {
  const start = gateway.reads.length;
  await page.setViewportSize({ width, height: 900 });
  const response = await openPage(page, origin, locale, slug);
  assert.equal(response.status(), 200);
  assert.equal(
    await response.request().headerValue('cookie'),
    slug === COMPATIBILITY_SLUG ? 'cf_at=' + CUSTOMER_COOKIE : null,
    'Expected the fixture cookie only on the signed-in navigation',
  );
  assert.equal(await page.locator('html').getAttribute('lang'), locale);
  const grid = page.locator('main [data-page-document-grid]');
  await grid.waitFor();
  const blocks = grid.locator('[data-page-document-lanes] > [data-block-type]');
  assert.deepEqual(
    await blocks.evaluateAll((nodes) => nodes.map((node) => node.dataset.blockType)),
    ['text', 'product', 'text'],
  );
  const intro = blocks.nth(0);
  assert.equal(
    await intro.locator('p').textContent(),
    [BOLD_TEXT, ITALIC_TEXT, LONG_COPY].join(' '),
  );
  assert.equal(await intro.locator('p > strong').textContent(), BOLD_TEXT);
  assert.equal(await intro.locator('p > em').textContent(), ITALIC_TEXT);
  assert.equal(await blocks.nth(2).innerText(), LAST_TEXT);
  const product = blocks.nth(1);
  assert.equal(await product.getAttribute('data-reference-id'), PRODUCT_ID);
  const link = product.getByRole('link');
  assert.equal(await link.getAttribute('href'), LOCALES[locale].prefix + '/products/' + PRODUCT_ID);
  assert.ok(
    (await link.textContent()).includes(LONG_PRODUCT_NAME),
    'Expected the full fixture product name',
  );
  assert.equal(await grid.locator('.fixture-unsupported-class').count(), 0);
  const source = await response.text();
  const seo = await readResponseSeo(page, source);
  assertPublishedSeo(seo.document, locale, slug);
  for (const marker of [
    UNKNOWN_TEXT,
    DRAFT_TEXT,
    SEO_TITLE,
    SEO_DESCRIPTION,
    '/fixture-unsupported-link',
    CUSTOMER_COOKIE,
  ]) {
    assert.ok(!source.includes(marker), 'Published HTML exposed ' + marker);
  }
  const contentWidth = await assertLayout(grid, width);
  assertReads(gateway, start, locale, [PAGE_PATH + slug, PRODUCT_PATH]);
  t.diagnostic(locale + ' ' + slug + ': ' + width + 'px viewport, ' + contentWidth + 'px grid');
}

async function assertFailure(t, page, origin, gateway, locale, slug, { closed = false, missing }) {
  const start = gateway.reads.length;
  const response = await openPage(page, origin, locale, slug);
  const copy = LOCALES[locale];
  const notFound = page.getByRole('heading', { name: copy.notFound, exact: true });
  if (missing) {
    assert.equal(response.status(), 404, slug);
    await notFound.waitFor();
    assert.equal(
      await page.getByRole('link', { name: copy.home, exact: true }).getAttribute('href'),
      copy.prefix || '/',
    );
  } else {
    assert.equal(response.status(), 500, slug);
    await page.getByRole('heading', { name: 'This page couldn’t load', exact: true }).waitFor();
    assert.equal(await notFound.count(), 0);
  }
  assert.equal(page.url(), response.url());
  assert.equal(await page.locator('[data-page-document-grid]').count(), 0);
  const source = await response.text();
  for (const marker of [LONG_PRODUCT_NAME, BOLD_TEXT, DRAFT_TEXT, ERROR_TEXT, CUSTOMER_COOKIE]) {
    assert.ok(!source.includes(marker), slug + ' HTML exposed ' + marker);
  }
  const seo = await readResponseSeo(page, source);
  assertNoPageSeo(seo.document);
  assertNoPageSeo(seo.head);
  if (missing) assert.ok(seo.head.robots.includes('noindex'), slug + ' 404 head must be noindex');
  assertReads(gateway, start, locale, closed ? [] : [PAGE_PATH + slug]);
  t.diagnostic(locale + ' ' + slug + ': HTTP ' + response.status());
}

async function assertClientNavigation(page, origin) {
  const response = await openPage(page, origin, 'en', PUBLISHED_SLUG);
  assert.equal(response.status(), 200);
  const grid = page.locator('main [data-page-document-grid]');
  await grid.waitFor();
  const canonical = page.locator('head link[rel~="canonical"]');
  const pageCanonical = SITE_ORIGIN + '/en/pages/' + PUBLISHED_SLUG;
  const productPath = '/en/products/' + PRODUCT_ID;
  const productCanonical = SITE_ORIGIN + productPath;
  assert.deepEqual(await canonical.evaluateAll((links) => links.map((link) => link.href)), [
    pageCanonical,
  ]);
  await page.evaluate(() => {
    window.fixtureDocumentIdentity = true;
  });
  await grid.getByRole('link').click();
  await page.waitForURL(origin + productPath);
  await page
    .locator(`head link[rel~="canonical"][href="${productCanonical}"]`)
    .waitFor({ state: 'attached' });
  assert.equal(await page.evaluate(() => window.fixtureDocumentIdentity), true);
  assert.deepEqual(await canonical.evaluateAll((links) => links.map((link) => link.href)), [
    productCanonical,
  ]);

  await page.goBack();
  await grid.waitFor();
  await page
    .locator(`head link[rel~="canonical"][href="${pageCanonical}"]`)
    .waitFor({ state: 'attached' });
  assert.equal(await page.evaluate(() => window.fixtureDocumentIdentity), true);
  assert.deepEqual(await canonical.evaluateAll((links) => links.map((link) => link.href)), [
    pageCanonical,
  ]);
}

async function assertPublishedLanguageSwitch(page, origin, gateway) {
  const query = '?utm_source=locale-switch';
  const response = await openPage(page, origin, 'ko', PUBLISHED_SLUG, query);
  assert.equal(response.status(), 200);
  const grid = page.locator('main [data-page-document-grid]');
  await grid.waitFor();

  for (const [target, menu, navigation, language] of [
    ['en', '전체 메뉴 열기', '언어 선택', 'English'],
    ['ko', 'Open menu', 'Language', '한국어'],
  ]) {
    await page.getByRole('banner').getByRole('button', { name: menu, exact: true }).click();
    const switcher = page
      .getByRole('dialog')
      .getByRole('navigation', { name: navigation, exact: true });
    const option = switcher.getByRole('link', { name: language, exact: true });
    await option.hover();
    const url = origin + LOCALES[target].prefix + '/pages/' + PUBLISHED_SLUG + query;
    assert.equal(new URL(await option.getAttribute('href'), origin).href, url);
    const before = gateway.reads.length;
    const [switched] = await Promise.all([
      page.waitForResponse(
        (result) => result.url() === url && result.request().isNavigationRequest(),
      ),
      option.click(),
    ]);
    assert.equal(switched.status(), 200);
    assert.equal(switched.request().redirectedFrom(), null);
    await page.waitForURL(url);
    assert.equal(await page.locator('html').getAttribute('lang'), target);
    await grid.waitFor();
    assert.equal(
      await grid.getByRole('link').getAttribute('href'),
      LOCALES[target].prefix + '/products/' + PRODUCT_ID,
    );
    const seo = await readResponseSeo(page, await switched.text());
    assertPublishedSeo(seo.document, target, PUBLISHED_SLUG);
    assertReads(gateway, before, target, [PAGE_PATH + PUBLISHED_SLUG, PRODUCT_PATH]);
  }
}

async function assertCrawlerPages(page, origin, gateway) {
  const descriptions = [];
  for (const locale of Object.keys(LOCALES)) {
    const start = gateway.reads.length;
    const response = await openPage(
      page,
      origin,
      locale,
      COMPATIBILITY_SLUG,
      '?utm_source=page-seo',
    );
    assert.equal(response.status(), 200);
    const seo = await readResponseSeo(page, await response.text());
    assertPublishedSeo(seo.head, locale, COMPATIBILITY_SLUG);
    descriptions.push(seo.head.description[0]);
    assertReads(gateway, start, locale, [PAGE_PATH + COMPATIBILITY_SLUG, PRODUCT_PATH]);
  }
  assert.notEqual(descriptions[0], descriptions[1]);

  for (const slug of Object.keys(EMPTY_DOCUMENTS)) {
    const start = gateway.reads.length;
    const response = await openPage(page, origin, 'en', slug);
    assert.equal(response.status(), 200, slug);
    assert.equal(await page.locator('main [data-page-document-grid]').count(), 0, slug);
    const seo = await readResponseSeo(page, await response.text());
    assertNoPageSeo(seo.document);
    assert.ok(seo.head.robots.includes('noindex'), slug + ' initial HTML head must be noindex');
    const paths = [PAGE_PATH + slug];
    if (slug === 'unresolved-grid') paths.push('/api/v1/products/7');
    assertReads(gateway, start, 'en', paths);
  }
}

test(
  'public page renders the published grid with locale metadata and handles upstream failures',
  { timeout: 120_000 },
  async (t) => {
    const build = join(import.meta.dirname, '../apps/storefront/.next');
    const scratch = await mkdtemp(join(tmpdir(), 'cf-public-page-grid-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    await cp(join(build, 'standalone'), scratch, { recursive: true, verbatimSymlinks: true });
    const app = join(scratch, 'apps/storefront');
    await cp(join(build, 'static'), join(app, '.next/static'), { recursive: true });

    const gateway = await startGateway(t);
    const browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_EXECUTABLE,
      proxy: { server: gateway.origin, bypass: '<-loopback>' },
      timeout: 20_000,
    });
    t.after(() => browser.close());

    await withStorefront(t, app, gateway, 'true', async (origin) => {
      await withPage(browser, gateway, origin, false, async (page, context) => {
        assert.deepEqual(await context.cookies(), []);
        for (const [locale, width] of [
          ['ko', 1440],
          ['en', 768],
          ['en', 390],
        ]) {
          await assertPublished(t, page, origin, gateway, locale, PUBLISHED_SLUG, width);
        }
        await context.addCookies([
          { name: 'cf_at', value: CUSTOMER_COOKIE, url: origin, httpOnly: true },
        ]);
        await assertPublished(t, page, origin, gateway, 'en', COMPATIBILITY_SLUG, 390);
      });
      await withPage(
        browser,
        gateway,
        origin,
        false,
        (page) => assertCrawlerPages(page, origin, gateway),
        { userAgent: HTML_ONLY_BOT },
      );
      // Next reveals the streamed not-found UI and generic error boundary in the browser.
      await withPage(browser, gateway, origin, true, async (page) => {
        await assertFailure(t, page, origin, gateway, 'ko', 'unpublished-grid', { missing: true });
        await assertFailure(t, page, origin, gateway, 'en', 'absent-grid', { missing: true });
        await assertFailure(t, page, origin, gateway, 'en', 'Invalid-Grid', {
          closed: true,
          missing: true,
        });
        for (const slug of [
          'upstream-missing',
          'upstream-unauthorized',
          'upstream-forbidden',
          'upstream-unavailable',
          'invalid-envelope',
        ]) {
          await assertFailure(t, page, origin, gateway, 'en', slug, { missing: false });
        }
      });
      await withPage(browser, gateway, origin, true, (page) =>
        assertPublishedLanguageSwitch(page, origin, gateway),
      );
      await withPage(
        browser,
        gateway,
        origin,
        true,
        (page) => assertClientNavigation(page, origin),
        {
          allowRsc: true,
        },
      );
    });

    await withStorefront(t, app, gateway, 'false', (origin) =>
      withPage(browser, gateway, origin, true, (page) =>
        assertFailure(t, page, origin, gateway, 'en', PUBLISHED_SLUG, {
          closed: true,
          missing: true,
        }),
      ),
    );
  },
);
