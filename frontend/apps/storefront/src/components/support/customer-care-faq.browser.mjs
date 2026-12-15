// frontend/ 에서 pnpm --filter @cf/storefront build 뒤 실행한다.
// tools_dir=$(mktemp -d)
// npm install --prefix "$tools_dir" --no-save playwright-core@1.62.1
// NODE_PATH="$tools_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//   node --test apps/storefront/src/components/support/customer-care-faq.browser.mjs
// 기본 포트 3424가 사용 중이면 CF_FAQ_BROWSER_PORT를 지정한다.

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { basename, resolve } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const loopback = '127.0.0.1';
const storefrontHost = 'localhost';
const port = Number(process.env.CF_FAQ_BROWSER_PORT ?? 3424);
assert.ok(Number.isInteger(port) && port > 0 && port <= 65535, 'Invalid CF_FAQ_BROWSER_PORT');
const origin = 'http://' + storefrontHost + ':' + port;
const carePath = '/en/customer-care';
const faqAnchor = '#customer-care-faq';
const faqApi = '/api/v1/support/faqs';
const profile = {
  storeName: 'Synthetic store',
  companyName: 'Synthetic company',
  representativeName: 'Synthetic',
  countryCode: 'KR',
  businessRegistrationNumber: '000-00-00000',
  address: 'Synthetic address',
  customerServiceEmail: 'support@example.test',
};
const guideText = 'Synthetic delivery guide';
const allPage = 'locale=EN&page=1&size=10';
const sizeFirst = 'category=SIZE&locale=EN&page=0&size=10';
const sizeSecond = 'category=SIZE&locale=EN&page=1&size=10';
const faqPages = new Map([
  [allPage, faqPage('1', 'SHIPPING', 'Synthetic shipping FAQ', 1, 12)],
  [sizeFirst, faqPage('2', 'SIZE', 'Synthetic sizing FAQ on page one', 0, 11)],
  [sizeSecond, faqPage('3', 'SIZE', 'Synthetic sizing FAQ on page two', 1, 11)],
]);

function faqPage(documentId, code, question, page, totalElements) {
  return {
    contents: [
      {
        documentId,
        revisionNumber: 1,
        category: { code, name: code },
        question,
        answer: 'Synthetic answer for ' + question,
      },
    ],
    page,
    size: 10,
    totalPages: 2,
    totalElements,
  };
}

function reply(response, dataBody, status = 200) {
  response.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
  response.end(JSON.stringify({ dataHeader: { success: status < 400 }, dataBody }));
}

function startStorefront(standalone, gatewayOrigin) {
  const ready = Promise.withResolvers();
  const child = spawn(process.execPath, ['server.js'], {
    cwd: standalone,
    env: {
      HOSTNAME: storefrontHost,
      PORT: String(port),
      GATEWAY_URL: gatewayOrigin,
      STOREFRONT_SUPPORT_WIDGET_ENABLED: 'false',
      STOREFRONT_SUPPORT_REALTIME_ENABLED: 'false',
      VISIT_ANALYTICS_ENABLED: 'false',
      LOCALE_HOSTS: '',
      NEXT_TELEMETRY_DISABLED: '1',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  let logs = '';
  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', (chunk) => {
      logs = (logs + chunk).slice(-8_000);
      if (logs.includes('Ready in')) ready.resolve();
    });
  }
  child.once('error', ready.reject);
  const closed = new Promise((done) => {
    child.once('close', (code, signal) => {
      done();
      ready.reject(new Error('Next exited (' + (code ?? signal) + ')\n' + logs));
    });
  });
  return {
    ready: () =>
      Promise.race([
        ready.promise,
        delay(30_000, null, { ref: false }).then(() =>
          assert.fail('Next startup timed out\n' + logs),
        ),
      ]),
    async close() {
      if (child.exitCode === null && child.signalCode === null) child.kill('SIGTERM');
      await Promise.race([closed, delay(5_000, null, { ref: false })]);
      if (child.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
      await closed;
    },
  };
}

test(
  '영문 FAQ 카테고리와 페이지 링크가 범위를 유지하고 뒤로 가기로 복원된다',
  {
    timeout: 60_000,
  },
  async (t) => {
    const reads = [];
    const problems = [];
    const gateway = createServer((request, response) => {
      try {
        assert.equal(request.method, 'GET');
        const url = new URL(request.url, origin);
        if (url.pathname === '/api/v1/store/profile') return reply(response, profile);
        if (url.pathname === '/api/v1/store/customer-care-guides') {
          assert.equal(url.searchParams.get('locale'), 'en');
          return reply(response, {
            locale: 'en',
            publishedAt: '2026-12-01T00:00:00Z',
            deliveryPeriodText: guideText,
            exchangeReturnText: null,
          });
        }
        if (url.pathname === faqApi) {
          assert.equal(request.headers.authorization, undefined);
          url.searchParams.sort();
          const query = url.searchParams.toString();
          reads.push(query);
          assert.ok(faqPages.has(query), 'Unexpected FAQ query: ' + query);
          return reply(response, faqPages.get(query));
        }
        return reply(response, null, 404);
      } catch (error) {
        problems.push(error.message);
        reply(response, null, 500);
      }
    });
    gateway.listen(0, loopback);
    let runtime;
    let storefront;
    let browser;
    t.after(async () => {
      try {
        await browser?.close();
      } finally {
        try {
          await storefront?.close();
        } finally {
          try {
            const closed = once(gateway, 'close');
            gateway.close();
            gateway.closeAllConnections();
            await closed;
            assert.deepEqual(problems, [], 'Unexpected synthetic gateway traffic');
          } finally {
            if (runtime) await rm(runtime, { recursive: true, force: true });
          }
        }
      }
    });
    await once(gateway, 'listening');

    const app = resolve(import.meta.dirname, '../../..');
    runtime = await mkdtemp(resolve(tmpdir(), 'cf-customer-care-faq-'));
    await cp(resolve(app, '.next/standalone'), runtime, {
      recursive: true,
      verbatimSymlinks: true,
      filter: (source) => !/^\.env(?:\.|$)/.test(basename(source)),
    });
    const standalone = resolve(runtime, 'apps/storefront');
    await cp(resolve(app, '.next/static'), resolve(standalone, '.next/static'), {
      recursive: true,
    });
    storefront = startStorefront(standalone, 'http://' + loopback + ':' + gateway.address().port);
    await storefront.ready();
    browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
      args: [
        '--no-proxy-server',
        '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE localhost, EXCLUDE 127.0.0.1',
      ],
    });

    const context = await browser.newContext({ serviceWorkers: 'block' });
    await context.route(/^https?:\/\//, (route) => {
      const request = route.request();
      const url = new URL(request.url());
      if (url.origin !== origin || !['GET', 'HEAD'].includes(request.method())) {
        return route.abort();
      }
      const headers = request.headers();
      // 클릭 전 Next의 선행 조회가 합성 응답을 채우지 않게 한다.
      if (
        url.pathname === carePath &&
        (headers['next-router-prefetch'] || headers['next-router-segment-prefetch'])
      ) {
        return route.abort();
      }
      return route.continue();
    });
    const page = await context.newPage();
    page.setDefaultTimeout(12_000);
    const faq = page.getByRole('region', { name: 'Frequently asked questions', exact: true });
    const filters = faq.getByRole('navigation', { name: 'FAQ categories', exact: true });
    const pages = faq.getByRole('navigation', { name: 'FAQ pages', exact: true });
    const sizing = filters.getByRole('link', { name: 'Sizing', exact: true });
    const queryUrl = (query) => origin + carePath + '?' + query + faqAnchor;
    const item = (key) => faq.getByText(faqPages.get(key).contents[0].question, { exact: true });

    assert.equal((await page.goto(queryUrl('faqPage=2'), { waitUntil: 'commit' })).status(), 200);
    assert.equal(await page.locator('html').getAttribute('lang'), 'en');
    await item(allPage).waitFor();
    await pages.getByText('Page 2 of 2', { exact: true }).waitFor();
    assert.equal(
      await filters.getByRole('link', { name: 'All', exact: true }).getAttribute('aria-current'),
      'page',
    );
    assert.deepEqual([...new Set(reads)], [allPage]);
    const deliveryHeading = page.locator('#delivery-period');
    const guide = page.getByText(guideText, { exact: true });
    await deliveryHeading.waitFor();
    await guide.waitFor();
    const deliveryLink = page.getByRole('link', { name: 'Delivery times', exact: true });
    assert.equal(await deliveryLink.getAttribute('href'), '#delivery-period');

    await sizing.click();
    const firstUrl = queryUrl('faqCategory=SIZE');
    await page.waitForURL(firstUrl);
    await item(sizeFirst).waitFor();
    await pages.getByText('Page 1 of 2', { exact: true }).waitFor();
    assert.equal(await sizing.getAttribute('aria-current'), 'page');
    assert.equal(await item(allPage).count(), 0);
    assert.deepEqual([...new Set(reads)], [allPage, sizeFirst]);

    await pages.getByRole('link', { name: 'Next', exact: true }).click();
    await page.waitForURL(queryUrl('faqCategory=SIZE&faqPage=2'));
    await item(sizeSecond).waitFor();
    await pages.getByText('Page 2 of 2', { exact: true }).waitFor();
    assert.equal(await sizing.getAttribute('aria-current'), 'page');
    assert.equal(await item(sizeFirst).count(), 0);
    assert.ok(reads.includes(sizeSecond));

    await page.goBack();
    await page.waitForURL(firstUrl);
    await item(sizeFirst).waitFor();
    await pages.getByText('Page 1 of 2', { exact: true }).waitFor();
    assert.equal(await sizing.getAttribute('aria-current'), 'page');
    assert.equal(await item(sizeSecond).count(), 0);
    assert.equal(await page.locator('html').getAttribute('lang'), 'en');
    assert.equal(await deliveryLink.getAttribute('href'), '#delivery-period');
    await deliveryHeading.waitFor();
    await guide.waitFor();
    assert.deepEqual([...new Set(reads)], [allPage, sizeFirst, sizeSecond]);
  },
);
