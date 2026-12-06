// From frontend/ on POSIX with Node 24, Corepack, git and tar:
//   corepack pnpm install --frozen-lockfile
//   node --test browser-tests/localized-storefront-sitemap.test.mjs
// The two production builds use a temporary archive of HEAD and the local pnpm store.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, rm } from 'node:fs/promises';
import { get } from 'node:http';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { text } from 'node:stream/consumers';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { stripVTControlCharacters } from 'node:util';
import { JSDOM } from 'jsdom';

const LOOPBACK = '127.0.0.1';
const SHARED_HOST = 'shared.sitemap.test';
const KO_HOST = 'ko.sitemap.test';
const EN_HOST = 'en.sitemap.test';
const SITEMAP_NS = 'http://www.sitemaps.org/schemas/sitemap/0.9';
const XHTML_NS = 'http://www.w3.org/1999/xhtml';

// Home and SHOP are the only public routes registered for the sitemap.
const SHARED_PAGES = [
  { ko: `https://${SHARED_HOST}/`, en: `https://${SHARED_HOST}/en` },
  { ko: `https://${SHARED_HOST}/shop`, en: `https://${SHARED_HOST}/en/shop` },
];
const DEDICATED_PAGES = [
  { ko: `https://${KO_HOST}/`, en: `https://${EN_HOST}/` },
  { ko: `https://${KO_HOST}/shop`, en: `https://${EN_HOST}/shop` },
];

function archiveFrontend(scratch) {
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
  return join(frontend, 'apps', 'storefront');
}

async function withStorefront(t, cwd, localeHosts, exercise) {
  await rm(join(cwd, '.next'), { recursive: true, force: true });
  const env = {
    PATH: process.env.PATH,
    NODE_ENV: 'production',
    NEXT_PUBLIC_SITE_URL: `https://${SHARED_HOST}`,
    LOCALE_HOSTS: localeHosts,
    GATEWAY_URL: `http://${LOOPBACK}:1`,
    NEXT_TELEMETRY_DISABLED: '1',
    FORCE_COLOR: '0',
  };
  const build = spawn(process.execPath, ['node_modules/next/dist/bin/next', 'build'], {
    cwd,
    env,
    stdio: 'inherit',
    signal: AbortSignal.timeout(120_000),
  });
  const [code, signal] = await once(build, 'exit');
  assert.equal(code, 0, `Next build exited: ${signal ?? code}`);

  // The generated standalone server treats PORT=0 as its default port.
  const probe = createServer().listen(0, LOOPBACK);
  await once(probe, 'listening');
  const { port } = probe.address();
  const released = once(probe, 'close');
  probe.close();
  await released;

  const child = spawn(process.execPath, ['server.js'], {
    cwd: join(cwd, '.next', 'standalone', 'apps', 'storefront'),
    env: { ...env, HOSTNAME: LOOPBACK, PORT: String(port) },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  const closed = new Promise((resolve) => child.once('close', resolve));
  const timer = new AbortController();
  let output = '';
  const ready = new Promise((resolve, reject) => {
    const append = (chunk) => {
      output = (output + chunk).slice(-12_000);
      if (output.includes('Ready in')) resolve(true);
    };
    child.stdout.on('data', append);
    child.stderr.on('data', append);
    child.once('error', reject);
    child.once('exit', (code, signal) => reject(new Error(`Next exited: ${signal ?? code}`)));
  });
  try {
    assert.ok(
      await Promise.race([ready, delay(30_000, false, { signal: timer.signal })]),
      'Loopback storefront did not become ready',
    );
    await exercise(port);
  } catch (error) {
    t.diagnostic(stripVTControlCharacters(output));
    throw error;
  } finally {
    timer.abort();
    child.kill('SIGKILL');
    await closed;
  }
}

async function assertSitemap(port, headers, pages, locales) {
  const response = await new Promise((resolve, reject) => {
    // Send the synthetic host headers over loopback without resolving them or following redirects.
    get(
      {
        hostname: LOOPBACK,
        port,
        path: '/sitemap.xml',
        headers,
        signal: AbortSignal.timeout(15_000),
      },
      resolve,
    ).once('error', reject);
  });
  const xml = await text(response);
  assert.equal(response.statusCode, 200);
  assert.match(response.headers['content-type'] ?? '', /^application\/xml(?:\s*;|$)/i);

  const dom = new JSDOM(xml, { contentType: 'application/xml' });
  try {
    const root = dom.window.document.documentElement;
    assert.equal(root.localName, 'urlset');
    assert.equal(root.namespaceURI, SITEMAP_NS);
    const rows = Array.from(root.children, (row) => {
      assert.equal(row.localName, 'url');
      assert.equal(row.namespaceURI, SITEMAP_NS);
      const locations = row.getElementsByTagNameNS('*', 'loc');
      assert.equal(locations.length, 1);
      const loc = locations[0];
      assert.equal(loc.parentElement, row);
      assert.equal(loc.namespaceURI, SITEMAP_NS);

      const alternates = Array.from(row.getElementsByTagNameNS('*', 'link'), (link) => {
        assert.equal(link.parentElement, row);
        assert.equal(link.namespaceURI, XHTML_NS);
        assert.equal(link.getAttribute('rel'), 'alternate');
        return [link.getAttribute('hreflang'), link.getAttribute('href')];
      }).sort();
      return { loc: loc.textContent, alternates };
    });
    const expected = pages.flatMap((page) =>
      locales.map((locale) => ({
        loc: page[locale],
        alternates: [
          ['en', page.en],
          ['ko', page.ko],
          ['x-default', page.ko],
        ],
      })),
    );
    const byLocation = (a, b) => a.loc.localeCompare(b.loc);
    assert.deepEqual(rows.sort(byLocation), expected.sort(byLocation));
  } finally {
    dom.window.close();
  }
}

test('storefront serves localized sitemap XML', { timeout: 420_000 }, async (t) => {
  const scratch = await mkdtemp(join(tmpdir(), 'cf-localized-sitemap-'));
  t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
  const cwd = archiveFrontend(scratch);

  await t.test('shared host lists both languages for home and SHOP', async (scenario) => {
    await withStorefront(scenario, cwd, '', async (port) => {
      await assertSitemap(port, { Host: SHARED_HOST }, SHARED_PAGES, ['ko', 'en']);
    });
  });

  await t.test('dedicated hosts isolate locs and share alternates', async (scenario) => {
    await withStorefront(scenario, cwd, `ko=${KO_HOST},en=${EN_HOST}`, async (port) => {
      const korean = { Host: KO_HOST };
      const english = { Host: KO_HOST, 'X-Forwarded-Host': EN_HOST };
      await assertSitemap(port, korean, DEDICATED_PAGES, ['ko']);
      await assertSitemap(port, english, DEDICATED_PAGES, ['en']);
      await assertSitemap(port, korean, DEDICATED_PAGES, ['ko']);
    });
  });
});
