// frontend/에서 pnpm --filter @cf/storefront build 뒤 실행한다.
// NODE_PATH="<playwright-core 1.62.1이 설치된 node_modules>" CHROMIUM_PATH=/usr/bin/chromium \
//   node --test apps/storefront/src/components/product/catalog-currency.browser.mjs
// 기본 포트 3439가 사용 중이면 CF_CATALOG_CURRENCY_PORT를 지정한다.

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
const port = Number(process.env.CF_CATALOG_CURRENCY_PORT ?? 3439);
assert.ok(Number.isInteger(port) && port > 0 && port <= 65535);
const origin = 'http://localhost:' + port;
const productsApi = '/api/v1/products';
const displayApi = '/api/v1/displays/main';
const looksApi = '/api/v1/looks';
const productApi = productsApi + '/100';
const productLooksApi = productApi + '/looks';
const detailPage = '/en/products/100';
const saleStatus = { code: 'ON_SALE', name: 'Available', description: '' };

function card(currency, id = '100') {
  return {
    productId: id,
    name: 'Synthetic ' + currency + ' item ' + id,
    thumbnail: null,
    hoverImage: null,
    salePrice: { amount: currency === 'USD' ? 4200 : 39000, currency },
    listPrice: null,
    discountRate: null,
    saleStatus,
    hasOptionSurcharge: false,
    customOrder: false,
    preorder: false,
  };
}

function detail(currency, id, requested) {
  const product = card(currency, id);
  const explicitUsd = currency === 'USD' && id === '100';
  return {
    ...product,
    images: [],
    categoryPath: [],
    summary: null,
    descriptionHtml: null,
    maxQuantityPerOrder: null,
    customOrder: null,
    preorder: null,
    optionGroups: explicitUsd
      ? [
          {
            optionGroupId: '10',
            name: 'Size',
            displayOrder: 0,
            values: [
              { optionValueId: '11', name: 'Small', displayOrder: 0 },
              { optionValueId: '12', name: 'Large', displayOrder: 1 },
            ],
          },
        ]
      : [],
    skus: [
      {
        skuId: '1001',
        optionValueIds: explicitUsd ? ['11'] : [],
        salePrice: product.salePrice,
        additionalPrice: { amount: 0, currency },
        saleStatus,
        ...(requested && { soldInCurrency: true }),
      },
      ...(explicitUsd
        ? [
            {
              skuId: '1002',
              optionValueIds: ['12'],
              salePrice: null,
              additionalPrice: null,
              saleStatus,
              soldInCurrency: false,
            },
          ]
        : []),
    ],
  };
}

function look(currency) {
  return {
    lookId: '200',
    title: 'Synthetic look',
    image: { url: origin + '/synthetic-look.png', width: null, height: null, altText: '' },
    products: [card(currency, '102')],
  };
}

function display(currency) {
  return {
    sections: [
      {
        sectionId: '1',
        sectionType: { code: 'PRODUCT_PICK', name: 'Product pick', description: '' },
        title: 'Synthetic product pick',
        subtitle: null,
        body: null,
        link: null,
        items: [{ itemId: '1011', itemType: 'PRODUCT', media: null, product: card(currency) }],
      },
      {
        sectionId: '2',
        sectionType: { code: 'LOOK', name: 'Look', description: '' },
        title: null,
        subtitle: null,
        body: null,
        link: null,
        items: [],
      },
    ],
  };
}

function reply(response, dataBody, status = 200, resultCode = null) {
  response.writeHead(status, { 'Content-Type': 'application/json' });
  response.end(JSON.stringify({ dataHeader: { success: status < 400, resultCode }, dataBody }));
}

function startStorefront(standalone, gatewayOrigin) {
  const ready = Promise.withResolvers();
  const child = spawn(process.execPath, ['server.js'], {
    cwd: standalone,
    env: {
      HOSTNAME: 'localhost',
      PORT: String(port),
      GATEWAY_URL: gatewayOrigin,
      LOCALE_HOSTS: '',
      STORE_SELECTABLE_CURRENCIES: 'KRW,USD',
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
  '선택 통화가 카탈로그 조회에 유지되고 명시 통화에서는 구매 진입이 잠긴다',
  {
    timeout: 90_000,
  },
  async (t) => {
    const reads = [];
    const problems = [];
    const gateway = createServer((request, response) => {
      try {
        assert.equal(request.method, 'GET');
        const url = new URL(request.url, origin);
        const path = url.pathname;
        const requested = url.searchParams.get('currency');
        assert.ok(requested === null || requested === 'USD' || requested === 'KRW');
        const currency = requested ?? 'KRW';
        reads.push({
          path,
          requested,
          locale: request.headers['accept-language'],
          page: url.searchParams.get('page'),
          keyword: url.searchParams.get('keyword'),
        });
        if (path === displayApi) return reply(response, display(currency));
        if (path === looksApi)
          return reply(response, { contents: [look(currency)], hasNext: false });
        if (path === productLooksApi) return reply(response, { looks: [look(currency)] });
        if (path === productsApi) {
          const next = url.searchParams.get('page') === '1';
          return reply(response, {
            contents: [card(currency, next ? '101' : '100')],
            hasNext: requested === 'USD' && !next,
          });
        }
        if (path === productsApi + '/103' && requested === 'USD')
          return reply(response, null, 404, 'PRODUCT_001');
        const detailId = path.match(/^\/api\/v1\/products\/(10[0-3])$/)?.[1];
        if (detailId) return reply(response, detail(currency, detailId, requested));
        if (path === '/api/v1/categories') return reply(response, { categories: [] });
        return reply(response, null, 404, 'PRODUCT_001');
      } catch (cause) {
        problems.push(cause.message);
        return reply(response, null, 500);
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
    runtime = await mkdtemp(resolve(tmpdir(), 'cf-catalog-currency-'));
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

    const blockedWrites = [];
    async function newPage() {
      const context = await browser.newContext({
        serviceWorkers: 'block',
        viewport: { width: 1440, height: 900 },
      });
      await context.route(/^https?:\/\//, (route) => {
        const request = route.request();
        const url = new URL(request.url());
        if (url.origin !== origin) return route.abort();
        if (['GET', 'HEAD'].includes(request.method())) return route.continue();
        if (
          request.method() === 'POST' &&
          request.headers()['next-action'] &&
          !url.pathname.startsWith('/api/')
        )
          return route.continue();
        blockedWrites.push(request.method() + ' ' + url.pathname);
        return route.abort();
      });
      return context.newPage();
    }

    const page = await newPage();
    page.setDefaultTimeout(12_000);
    const selector = page.getByRole('combobox', { name: 'Display currency' });
    const lookAdd = page.getByRole('button', { name: /Add all to bag/ });
    const purchaseAdd = page.getByRole('button', { name: 'Add to bag', exact: true });

    assert.equal((await page.goto(origin + '/en')).status(), 200);
    await page.getByText('Synthetic KRW item 100', { exact: true }).first().waitFor();
    await page.getByText('₩39,000', { exact: true }).first().waitFor();
    await lookAdd.first().waitFor();
    assert.equal(await lookAdd.first().isEnabled(), true);
    assert.ok(
      reads.some(
        (read) => read.path === displayApi && read.requested === null && read.locale === 'en',
      ),
    );
    await selector.selectOption('USD');
    await page.getByRole('button', { name: 'Apply', exact: true }).click();
    await page.getByText('Synthetic USD item 100', { exact: true }).first().waitFor();
    await page
      .getByRole('region', { name: 'Synthetic look' })
      .getByText('$42.00', { exact: true })
      .waitFor();
    await lookAdd.first().waitFor();
    assert.equal(await lookAdd.first().isDisabled(), true);

    assert.equal((await page.goto(origin + '/shop')).status(), 200);
    const koreanSelector = page.getByRole('combobox', { name: '표시 통화' });
    assert.equal(await koreanSelector.inputValue(), 'USD');
    await page.getByText('Synthetic USD item 100', { exact: true }).first().waitFor();
    const nextCard = page.getByRole('link', { name: /Synthetic USD item 101/ });
    await nextCard.getByText('$42.00', { exact: true }).waitFor();
    assert.equal(await nextCard.getByRole('button').count(), 0);
    assert.equal(await page.getByRole('button', { name: /담기|구매하기/ }).count(), 0);
    assert.ok(
      reads.some(
        (read) =>
          read.path === productsApi &&
          read.locale === 'ko' &&
          read.requested === 'USD' &&
          read.page === '1',
      ),
    );

    assert.equal((await page.goto(origin + '/en/search?keyword=synthetic')).status(), 200);
    const cardLink = page.getByRole('link', { name: /Synthetic USD item 100/ });
    await cardLink.getByText('$42.00', { exact: true }).waitFor();
    assert.ok(
      reads.some(
        (read) =>
          read.path === productsApi && read.requested === 'USD' && read.keyword === 'synthetic',
      ),
    );

    await cardLink.click();
    await page.waitForURL(origin + detailPage);
    await page.getByRole('heading', { name: 'Synthetic USD item 100', exact: true }).waitFor();
    await page.getByText('$42.00', { exact: true }).first().waitFor();
    const small = page.getByRole('radio', { name: 'Small', exact: true }).first();
    await small.focus();
    await page.keyboard.press('Space');
    assert.equal(await small.isChecked(), true);
    assert.equal(
      await page
        .getByRole('radio', { name: /Large.*not sold in this currency/i })
        .first()
        .isDisabled(),
      true,
    );
    assert.equal(await purchaseAdd.first().isDisabled(), true);
    await lookAdd.first().waitFor();
    assert.equal(await lookAdd.first().isDisabled(), true);

    for (const path of [displayApi, looksApi, productApi, productLooksApi, productsApi + '/102']) {
      assert.ok(
        reads.some(
          (read) => read.path === path && read.requested === 'USD' && read.locale === 'en',
        ),
        path,
      );
    }

    await page.setViewportSize({ width: 390, height: 844 });
    assert.equal(
      await page
        .getByRole('button', { name: 'Buy now', exact: true, includeHidden: true })
        .isDisabled(),
      true,
    );
    await page.setViewportSize({ width: 1440, height: 900 });

    await page.goto(origin + '/en/products/103');
    await page
      .getByRole('heading', { name: 'This product is unavailable in the selected currency.' })
      .waitFor();
    assert.equal(await page.getByText('₩39,000', { exact: true }).count(), 0);
    assert.equal(await selector.inputValue(), 'USD');
    assert.equal((await page.goto(origin + detailPage)).status(), 200);

    const defaultPage = await newPage();
    assert.equal((await defaultPage.goto(origin + '/en')).status(), 200);
    await defaultPage.getByText('Synthetic KRW item 100', { exact: true }).first().waitFor();

    await selector.selectOption('KRW');
    await page.getByRole('button', { name: 'Apply', exact: true }).click();
    await page.getByRole('heading', { name: 'Synthetic KRW item 100', exact: true }).waitFor();
    assert.ok(reads.some((read) => read.path === productApi && read.requested === 'KRW'));
    await page.getByText('₩39,000', { exact: true }).first().waitFor();
    assert.equal(await purchaseAdd.first().isDisabled(), true);
    await lookAdd.first().waitFor();
    assert.equal(await lookAdd.first().isDisabled(), true);

    await selector.selectOption({ label: 'Store default' });
    await page.getByRole('button', { name: 'Apply', exact: true }).click();
    await page.getByRole('heading', { name: 'Synthetic KRW item 100', exact: true }).waitFor();
    await purchaseAdd.first().waitFor();
    const cutoff = Date.now() + 10_000;
    while (!(await purchaseAdd.first().isEnabled()) && Date.now() < cutoff) await delay(100);
    assert.equal(await purchaseAdd.first().isEnabled(), true);
    await lookAdd.first().waitFor();
    assert.equal(await lookAdd.first().isEnabled(), true);
    assert.equal(await page.evaluate(() => localStorage.getItem('cf_cart')), null);
    assert.deepEqual(blockedWrites, []);
  },
);
