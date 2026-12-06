// From frontend/ on POSIX with Node 24, Corepack, git, tar and OpenSSL:
//   corepack pnpm install --frozen-lockfile
//   NODE_PATH=/path/to/renderer/node_modules CHROMIUM_EXECUTABLE=/path/to/chromium \
//     node --test browser-tests/split-host-language-switch.test.mjs
// Uses external Playwright 1.48+ and Chromium and builds an archive of HEAD offline.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, readFile, rm } from 'node:fs/promises';
import { get } from 'node:http';
import { createServer as createHttpsServer } from 'node:https';
import { createRequire } from 'node:module';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { stripVTControlCharacters } from 'node:util';
import {
  CATEGORY,
  PRODUCT,
  startSplitHostLanguageGateway,
} from './fixtures/split-host-language-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright');

const LOOPBACK = '127.0.0.1';
const APP_HOST = 'localhost';
const LOCALES = {
  ko: {
    host: 'ko.split-host-language.test',
    name: '한국어',
    menu: '전체 메뉴 열기',
    language: '언어 선택',
    categories: '카테고리',
    sort: '정렬',
    selectedSort: '낮은 가격순',
    price: '129,000원',
  },
  en: {
    host: 'en.split-host-language.test',
    name: 'English',
    menu: 'Open menu',
    language: 'Language',
    categories: 'Categories',
    sort: 'Sort',
    selectedSort: 'Price: low to high',
    price: '₩129,000',
  },
};
const HOSTS = Object.values(LOCALES).map(({ host }) => host);
const ORIGINS = HOSTS.map((host) => 'https://' + host);
const SHOP_PATH = '/shop?category=' + CATEGORY.id + '&sort=PRICE_ASC';
const SHOP_FRAGMENT = '#catalog';
const PRODUCT_SEARCH = '?categoryId=' + CATEGORY.id + '&sortType=PRICE_ASC&page=0&size=24';

function shopUrl(locale) {
  return 'https://' + LOCALES[locale].host + SHOP_PATH;
}

async function buildStorefront(scratch, gatewayOrigin) {
  // An archived checkout excludes local env files and prior build artifacts.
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
  const env = {
    PATH: process.env.PATH,
    NODE_OPTIONS: '--dns-result-order=ipv4first',
    NEXT_PUBLIC_SITE_URL: 'https://' + LOCALES.ko.host,
    LOCALE_HOSTS: Object.entries(LOCALES)
      .map(([locale, { host }]) => locale + '=' + host)
      .join(','),
    GATEWAY_URL: gatewayOrigin,
    NEXT_TELEMETRY_DISABLED: '1',
    FORCE_COLOR: '0',
  };
  // Static generation can call the fixture on this event loop.
  const build = spawn(process.execPath, ['node_modules/next/dist/bin/next', 'build'], {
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
  // The standalone server interprets PORT=0 as its default port.
  const probe = createServer().listen(0, LOOPBACK);
  await once(probe, 'listening');
  const { port } = probe.address();
  const released = once(probe, 'close');
  probe.close();
  await released;

  const origin = 'http://' + APP_HOST + ':' + port;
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

function isCatalogPath(pathname) {
  return pathname === '/shop' || pathname.startsWith('/_next/static/');
}

async function startHttpsEdge(t, scratch, storefrontOrigin) {
  const key = join(scratch, 'edge-key.pem');
  const cert = join(scratch, 'edge-cert.pem');
  execFileSync(
    'openssl',
    [
      'req',
      '-x509',
      '-newkey',
      'rsa:2048',
      '-nodes',
      '-days',
      '1',
      '-subj',
      '/CN=' + HOSTS[0],
      '-addext',
      'subjectAltName=' + HOSTS.map((host) => 'DNS:' + host).join(','),
      '-keyout',
      key,
      '-out',
      cert,
    ],
    { timeout: 15_000, stdio: 'pipe' },
  );

  const server = createHttpsServer(
    { key: await readFile(key), cert: await readFile(cert) },
    (req, res) => {
      const host = req.headers.host;
      const pathname = req.url.split('?')[0];
      if (req.method !== 'GET' || !HOSTS.includes(host) || !isCatalogPath(pathname)) {
        res.writeHead(404).end();
        return;
      }
      // Next rewrites internally; the original TLS virtual host determines the locale.
      const upstream = get(
        storefrontOrigin + req.url,
        {
          headers: {
            ...req.headers,
            host: new URL(storefrontOrigin).host,
            'x-forwarded-host': host,
            'x-forwarded-proto': 'https',
          },
          signal: AbortSignal.timeout(15_000),
        },
        (response) => {
          res.writeHead(response.statusCode, response.headers);
          response.pipe(res);
          response.on('error', (error) => res.destroy(error));
        },
      );
      upstream.on('error', (error) => {
        if (res.headersSent) res.destroy(error);
        else res.writeHead(502).end();
      });
    },
  );
  server.listen(0, LOOPBACK);
  await once(server, 'listening');
  t.after(async () => {
    const closed = once(server, 'close');
    server.close();
    server.closeAllConnections();
    await closed;
  });
  return server.address().port;
}

function assertDocument(response, url) {
  assert.ok(response, 'Expected a new document for ' + url);
  assert.equal(response.url(), url);
  assert.equal(response.status(), 200, url);
  assert.match(response.headers()['content-type'] ?? '', /^text\/html(?:;|$)/i);
  assert.equal(response.request().redirectedFrom(), null);
}

async function assertCatalog(page, locale) {
  const labels = LOCALES[locale];
  assert.equal(await page.locator('html').getAttribute('lang'), locale);
  const main = page.getByRole('main');
  const categoryName = CATEGORY.name[locale];
  await main.getByRole('heading', { level: 1, name: categoryName, exact: true }).waitFor();
  const category = main
    .getByRole('navigation', { name: labels.categories, exact: true })
    .getByRole('link', { name: categoryName, exact: true });
  const sort = main
    .getByRole('navigation', { name: labels.sort, exact: true })
    .getByRole('link', { name: labels.selectedSort, exact: true });
  assert.equal(await category.getAttribute('aria-current'), 'page');
  assert.equal(await sort.getAttribute('aria-current'), 'true');

  const card = main.getByRole('link').filter({ hasText: PRODUCT.name[locale] });
  await card.getByText(labels.price, { exact: true }).waitFor();
}

async function switchLanguage(page, from, to) {
  assert.equal(page.url(), shopUrl(from) + SHOP_FRAGMENT);
  const header = page.getByRole('banner');
  await header.getByRole('button', { name: LOCALES[from].menu, exact: true }).click();
  const link = header
    .getByRole('dialog')
    .getByRole('navigation', { name: LOCALES[from].language, exact: true })
    .getByRole('link', { name: LOCALES[to].name, exact: true });

  const destination = shopUrl(to);
  // Hover updates the shareable link from its server-rendered home URL.
  await link.hover();
  assert.equal(await link.getAttribute('href'), destination);
  const [response] = await Promise.all([
    page.waitForResponse((candidate) => {
      const request = candidate.request();
      return (
        request.isNavigationRequest() &&
        request.resourceType() === 'document' &&
        request.frame() === page.mainFrame()
      );
    }),
    link.click(),
  ]);
  assertDocument(response, destination);
  // A language link keeps the path and query. The source document's fragment is dropped.
  await page.waitForURL(destination, { waitUntil: 'domcontentloaded' });
  assert.equal(page.url(), destination);
}

test(
  'the SHOP language picker navigates between dedicated Korean and English HTTPS hosts',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-split-host-language-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const gateway = await startSplitHostLanguageGateway();
    t.after(() => gateway.close());
    const storefront = await buildStorefront(scratch, gateway.origin);

    await withStorefront(t, storefront, async (origin) => {
      const edgePort = await startHttpsEdge(t, scratch, origin);
      const resolverRules = HOSTS.map((host) => 'MAP ' + host + ' ' + LOOPBACK + ':' + edgePort);
      const browser = await chromium.launch({
        executablePath: process.env.CHROMIUM_EXECUTABLE,
        args: [
          '--no-proxy-server',
          '--host-resolver-rules=' + [...resolverRules, 'MAP * ~NOTFOUND'].join(','),
        ],
        timeout: 25_000,
      });
      try {
        const context = await browser.newContext({
          ignoreHTTPSErrors: true,
          serviceWorkers: 'block',
          viewport: { width: 1280, height: 900 },
        });
        await context.route('**/*', (route) => {
          const request = route.request();
          const { origin: target, pathname } = new URL(request.url());
          if (request.method() === 'GET' && ORIGINS.includes(target) && isCatalogPath(pathname)) {
            return route.continue();
          }
          return route.abort();
        });
        await context.routeWebSocket('**/*', (route) => route.close());
        const page = await context.newPage();
        page.setDefaultTimeout(10_000);
        const checkDocument = async (locale, navigate) => {
          const firstRead = gateway.productReads.length;
          await navigate();
          await assertCatalog(page, locale);
          assert.ok(
            gateway.productReads
              .slice(firstRead)
              .some(
                (read) =>
                  read.search === PRODUCT_SEARCH && read.locale === locale && read.anonymous,
              ),
            'Expected an anonymous ' + locale + ' gateway read for ' + PRODUCT_SEARCH,
          );
        };

        await checkDocument('ko', async () => {
          const source = shopUrl('ko') + SHOP_FRAGMENT;
          const response = await page.goto(source);
          assertDocument(response, shopUrl('ko'));
        });
        await checkDocument('en', () => switchLanguage(page, 'ko', 'en'));

        const response = await page.goto(shopUrl('en') + SHOP_FRAGMENT);
        assert.equal(response, null, 'Expected a fragment-only navigation');
        await checkDocument('ko', () => switchLanguage(page, 'en', 'ko'));
      } finally {
        await browser.close();
      }
    });
  },
);
