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
const cartApi = '/api/v1/carts/me';
const addressesApi = '/api/v1/members/me/shipping-addresses';
const quotesApi = '/api/v1/orders/quotes';
const orderOrPaymentApi = /^\/api\/v1\/(?:orders|payments)(?:\/|$)/;
const detailPage = '/en/products/100';
const saleStatus = { code: 'ON_SALE', name: 'Available', description: '' };
const memberToken = 'synthetic-checkout-member';

function krw(amount) {
  return { amount, currency: 'KRW' };
}

const cartLine = {
  itemId: '301',
  skuId: '1001',
  productId: '100',
  productName: 'Synthetic KRW item 100',
  optionName: '',
  quantity: 2,
  unitPrice: krw(39_000),
  lineAmount: krw(78_000),
  status: saleStatus,
  maxQuantityPerOrder: null,
  customOrder: false,
  customOptions: [],
  quantityExceeded: false,
};
const savedAddress = {
  addressId: '401',
  label: 'Synthetic address',
  recipientName: 'Synthetic recipient',
  recipientPhone: '01000000000',
  countryCode: 'KR',
  postalCode: '01234',
  addressLine1: 'Synthetic address line',
  addressLine2: null,
  city: null,
  stateProvince: null,
  isDefault: true,
};
const quoteRequest = {
  items: [{ skuId: cartLine.skuId, quantity: cartLine.quantity }],
  destination: { countryCode: savedAddress.countryCode, postalCode: savedAddress.postalCode },
};
// 견적은 장바구니에 표시된 가격과 달라야 주문서가 서버 견적을 쓰는지 확인할 수 있다.
const quote = {
  currency: 'KRW',
  items: [
    {
      orderItemId: null,
      skuId: cartLine.skuId,
      productId: cartLine.productId,
      productName: cartLine.productName,
      optionName: '',
      unitPrice: krw(40_123),
      quantity: cartLine.quantity,
      canceledQuantity: null,
      lineAmount: krw(80_246),
      customOrder: false,
      customOptions: [],
    },
  ],
  amounts: { itemsAmount: krw(80_246), shippingFee: krw(3_210), totalAmount: krw(83_456) },
  shipping: {
    scope: 'DOMESTIC',
    baseFee: krw(3_210),
    freeShippingApplied: false,
    remoteAreaSurcharge: krw(0),
    remoteAreaName: null,
    freeShippingThreshold: null,
    weightFee: null,
    shippingZoneName: null,
  },
};

const checkoutCases = {
  ko: {
    prefix: '',
    displayCurrency: '표시 통화',
    apply: '적용',
    cart: '장바구니',
    cartAmount: '78,000원',
    checkoutLink: '주문하기',
    checkoutHeading: '주문서',
    items: '주문 상품',
    lineAmount: '80,246원',
    quoteSummary: '결제 금액',
    amounts: [
      ['상품 합계', '80,246원'],
      ['배송비', '3,210원'],
      ['총 결제 금액', '83,456원'],
    ],
  },
  en: {
    prefix: '/en',
    displayCurrency: 'Display currency',
    apply: 'Apply',
    cart: 'Bag',
    cartAmount: '₩78,000',
    checkoutLink: 'Checkout',
    checkoutHeading: 'Checkout',
    items: 'Items',
    lineAmount: '₩80,246',
    quoteSummary: 'Order total',
    amounts: [
      ['Subtotal', '₩80,246'],
      ['Shipping', '₩3,210'],
      ['Total', '₩83,456'],
    ],
  },
};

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
    timeout: 120_000,
  },
  async (t) => {
    const reads = [];
    const quotes = [];
    const problems = [];
    const blockedRequests = [];
    const gateway = createServer(async (request, response) => {
      try {
        const url = new URL(request.url, origin);
        const path = url.pathname;
        if (path === quotesApi) {
          assert.equal(request.method, 'POST');
          assert.equal(request.headers.authorization, 'Bearer ' + memberToken);
          request.setEncoding('utf8');
          let body = '';
          for await (const chunk of request) body += chunk;
          quotes.push({ query: url.search, body: JSON.parse(body) });
          return reply(response, quote);
        }
        assert.doesNotMatch(path, orderOrPaymentApi);
        assert.equal(request.method, 'GET');
        if (path === cartApi || path === addressesApi) {
          assert.equal(request.headers.authorization, 'Bearer ' + memberToken);
          assert.equal(url.search, '');
          return path === cartApi
            ? reply(response, {
                items: [cartLine],
                totalAmount: cartLine.lineAmount,
                purchasableCount: 1,
              })
            : reply(response, { addresses: [savedAddress], maxCount: 10 });
        }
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
            assert.deepEqual(blockedRequests, [], 'Unexpected browser checkout or write requests');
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

    async function newPage({ member = false } = {}) {
      const context = await browser.newContext({
        serviceWorkers: 'block',
        viewport: { width: 1440, height: 900 },
      });
      if (member) {
        await context.addCookies([
          { url: origin, name: 'cf_at', value: memberToken, httpOnly: true, sameSite: 'Lax' },
        ]);
      }
      await context.route(/^https?:\/\//, (route) => {
        const request = route.request();
        const url = new URL(request.url());
        if (orderOrPaymentApi.test(url.pathname)) {
          if (
            member &&
            url.origin === origin &&
            url.pathname === quotesApi &&
            request.method() === 'POST'
          )
            return route.continue();
          blockedRequests.push(request.method() + ' ' + url.href);
          return route.abort();
        }
        if (url.origin !== origin) return route.abort();
        if (['GET', 'HEAD'].includes(request.method())) return route.continue();
        if (
          request.method() === 'POST' &&
          request.headers()['next-action'] &&
          !url.pathname.startsWith('/api/')
        )
          return route.continue();
        blockedRequests.push(request.method() + ' ' + url.pathname);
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

    for (const [locale, labels] of Object.entries(checkoutCases)) {
      await t.test(`${locale} 주문서는 USD 표시 선택과 관계없이 KRW로 견적한다`, async () => {
        const previousQuotes = quotes.length;
        const checkoutPage = await newPage({ member: true });
        checkoutPage.setDefaultTimeout(12_000);
        try {
          await checkoutPage.goto(origin + (labels.prefix || '/'));
          await checkoutPage
            .getByRole('combobox', { name: labels.displayCurrency })
            .selectOption('USD');
          await checkoutPage.getByRole('button', { name: labels.apply, exact: true }).click();
          await checkoutPage.getByText('Synthetic USD item 100', { exact: true }).first().waitFor();
          await checkoutPage.getByText('$42.00', { exact: true }).first().waitFor();

          await checkoutPage.getByRole('link', { name: labels.cart, exact: true }).click();
          await checkoutPage.waitForURL(origin + labels.prefix + '/cart');
          const main = checkoutPage.getByRole('main');
          await main.getByText(cartLine.productName, { exact: true }).waitFor();
          await main.getByText(labels.cartAmount, { exact: true }).first().waitFor();

          const [response] = await Promise.all([
            checkoutPage.waitForResponse(
              (response) => new URL(response.url()).pathname === quotesApi,
            ),
            main.getByRole('link', { name: labels.checkoutLink, exact: true }).click(),
          ]);
          await checkoutPage.waitForURL(origin + labels.prefix + '/checkout');
          await main.getByRole('heading', { name: labels.checkoutHeading, level: 1 }).waitFor();
          const cookies = await checkoutPage.context().cookies(origin);
          assert.equal(
            cookies.find((cookie) => cookie.name === 'cf_catalog_currency')?.value,
            'USD',
          );

          assert.equal(response.url(), origin + quotesApi);
          assert.equal(response.request().method(), 'POST');
          assert.deepEqual(response.request().postDataJSON(), quoteRequest);
          assert.equal(response.status(), 200);
          assert.deepEqual((await response.json()).dataBody, quote);

          const items = main.getByRole('region', { name: labels.items, exact: true });
          await items.getByText(cartLine.productName, { exact: true }).waitFor();
          await items.getByText(labels.lineAmount, { exact: true }).waitFor();
          const summary = main.getByRole('complementary', {
            name: labels.quoteSummary,
            exact: true,
          });
          for (const [label, amount] of labels.amounts) {
            await summary
              .getByText(label, { exact: true })
              .locator('..')
              .getByText(amount, { exact: true })
              .waitFor();
          }
          assert.doesNotMatch(await items.innerText(), /\$/);
          assert.doesNotMatch(await summary.innerText(), /\$/);
          assert.deepEqual(quotes.slice(previousQuotes), [{ query: '', body: quoteRequest }]);
        } finally {
          await checkoutPage.context().close();
        }
      });
    }
  },
);
