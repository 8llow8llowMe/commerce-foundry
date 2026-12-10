// From frontend/, with Playwright 1.48+ and Chromium installed separately:
//   LOCALE_HOSTS='' GATEWAY_URL=http://127.0.0.1:1 NEXT_TELEMETRY_DISABLED=1 \
//     corepack pnpm --filter @cf/storefront build
//   NODE_PATH=/path/to/external/node_modules CHROMIUM_EXECUTABLE=/path/to/chromium \
//     node --test browser-tests/english-checkout-address-recovery.test.mjs
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import {
  ADDRESSES,
  CART,
  DELIVERIES,
  INVALID_POSTAL_CODE,
  LOGIN,
  OTHER_EMAIL,
  OTHER_SESSION,
  OWNER_EMAIL,
  ORDERS,
  PASSWORD,
  PAYMENTS,
  PRODUCT,
  QUOTES,
  RESUMED_SESSION,
  SESSION,
  SKU,
  STORED_USD_ORDER_API,
  STORED_USD_ORDER_ID,
  VALID_POSTAL_CODE,
  startCheckoutGateway,
} from './fixtures/checkout-address-recovery-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright');
const languages = [
  {
    locale: 'en',
    prefix: '/en',
    cart: 'Bag',
    enter: 'Checkout',
    checkout: 'Checkout',
    use: 'Use this address',
    edit: 'Edit',
    order: 'Place order',
    issue: 'The postal code format is not valid.',
    pending: 'Calculating your total…',
    amounts: ['Subtotal', 'Shipping', 'Total'],
    defaultCountry: 'US',
  },
  {
    locale: 'ko',
    prefix: '',
    cart: '장바구니',
    enter: '주문하기',
    checkout: '주문서',
    use: '이 배송지 사용',
    edit: '수정',
    order: '주문하기',
    issue: '우편번호 형식이 올바르지 않습니다. 국내는 숫자 5자리입니다.',
    pending: '금액을 계산하는 중입니다.',
    amounts: ['상품 합계', '배송비', '총 결제 금액'],
    defaultCountry: 'KR',
  },
];

async function withStorefront(t, gatewayOrigin, exercise) {
  const scratch = await mkdtemp(join(tmpdir(), 'cf-checkout-address-'));
  t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
  const next = join(import.meta.dirname, '../apps/storefront/.next');
  const standalone = join(scratch, 'standalone');
  const cwd = join(standalone, 'apps/storefront');
  await cp(join(next, 'standalone'), standalone, {
    recursive: true,
    verbatimSymlinks: true,
    filter: (source) => !/^\.env(?:\.|$)/.test(basename(source)),
  });
  await cp(join(next, 'static'), join(cwd, '.next/static'), { recursive: true });

  const probe = createServer().listen(0, '127.0.0.1');
  await once(probe, 'listening');
  const { port } = probe.address();
  await new Promise((resolve) => probe.close(resolve));
  // Next normalizes loopback rewrites to localhost.
  const origin = 'http://localhost:' + port;
  const child = spawn(process.execPath, ['server.js'], {
    cwd,
    env: {
      PATH: process.env.PATH,
      NODE_OPTIONS: '--dns-result-order=ipv4first',
      NEXT_TELEMETRY_DISABLED: '1',
      LOCALE_HOSTS: '',
      GATEWAY_URL: gatewayOrigin,
      HOSTNAME: 'localhost',
      PORT: String(port),
    },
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
    child.once('exit', (code, signal) => reject(new Error('Next exited: ' + (signal ?? code))));
  });
  try {
    assert.ok(await Promise.race([ready, delay(30_000, false, { signal: timer.signal })]));
    await exercise(origin);
  } catch (error) {
    t.diagnostic(output);
    throw error;
  } finally {
    timer.abort();
    child.kill('SIGKILL');
    await closed;
  }
}

const exact = (scope, value) => scope.getByText(value, { exact: true });
const button = (scope, name) => scope.getByRole('button', { name, exact: true });
const input = (form, name) => form.locator(`[name="${name}"]`);

async function checkRecovery(page, origin, gateway, labels) {
  const cartPath = labels.prefix + '/cart';
  const checkoutPath = labels.prefix + '/checkout';
  const main = page.getByRole('main');
  assert.equal((await page.goto(origin + cartPath))?.status(), 200);
  assert.equal(await page.locator('html').getAttribute('lang'), labels.locale);
  await main.getByRole('heading', { name: labels.cart, exact: true }).waitFor();
  await exact(main, PRODUCT).waitFor();
  await exact(main, '$32.40').first().waitFor();
  const checkoutLink = main.getByRole('link', { name: labels.enter, exact: true });
  assert.equal(await checkoutLink.getAttribute('href'), checkoutPath);
  await Promise.all([page.waitForURL(origin + checkoutPath), checkoutLink.click()]);
  await main.getByRole('heading', { name: labels.checkout, exact: true }).waitFor();
  assert.equal(await page.locator('html').getAttribute('lang'), labels.locale);

  const form = main.locator('form');
  const placeOrder = button(main, labels.order);
  const amounts = main.locator('aside dl');
  const assertLocked = async () => {
    assert.ok(await placeOrder.isDisabled());
    assert.equal(await amounts.count(), 0);
  };
  const fields = {
    recipientName: 'Fixture recipient',
    recipientPhone: '+12025550123',
    addressLine1: 'Fixture street',
    city: 'Fixture city',
  };
  await form.waitFor();
  await assertLocked();
  const country = input(form, 'countryCode');
  assert.equal(await country.inputValue(), labels.defaultCountry);
  if (labels.defaultCountry !== 'US') await country.selectOption('US');
  const before = gateway.quotes.length;
  for (const [name, value] of Object.entries(fields)) await input(form, name).fill(value);
  await input(form, 'postalCode').fill(INVALID_POSTAL_CODE);
  const submit = button(form, labels.use);
  const [rejected] = await Promise.all([page.waitForResponse(origin + QUOTES), submit.click()]);
  assert.equal(rejected.status(), 400);
  const { dataHeader } = await rejected.json();
  assert.equal(dataHeader.resultCode, 'ORDER_124');
  assert.equal(dataHeader.fieldErrors[0].field, 'destination.postalCode');
  const alert = main.getByRole('alert').filter({ hasText: labels.issue });
  await alert.waitFor();
  assert.equal(await alert.innerText(), labels.issue);
  await assertLocked();

  await button(main, labels.edit).click();
  await form.waitFor();
  assert.equal(await alert.innerText(), labels.issue);
  for (const [name, value] of Object.entries({ ...fields, countryCode: 'US' })) {
    assert.equal(await input(form, name).inputValue(), value, name);
  }
  assert.equal(await input(form, 'postalCode').inputValue(), INVALID_POSTAL_CODE);
  await input(form, 'postalCode').fill(VALID_POSTAL_CODE);
  await assertLocked();
  assert.equal(gateway.quotes.length, before + 1);

  const [[finishQuote]] = await Promise.all([gateway.waitForCorrectedQuote(), submit.click()]);
  await exact(main, labels.pending).waitFor();
  await assertLocked();
  assert.deepEqual(
    gateway.quotes.slice(before),
    [INVALID_POSTAL_CODE, VALID_POSTAL_CODE].map((postalCode) => ({
      items: [{ skuId: SKU, quantity: 1 }],
      destination: { countryCode: 'US', postalCode },
    })),
  );
  const accepted = page.waitForResponse(origin + QUOTES);
  finishQuote();
  assert.equal((await accepted).status(), 200);

  await placeOrder.and(main.locator('button:enabled')).waitFor();
  await alert.waitFor({ state: 'detached' });
  for (const [index, value] of ['$32.17', '$5.08', '$37.25'].entries()) {
    const rowValue = exact(amounts, labels.amounts[index]).locator('..').locator('dd').first();
    assert.equal(await rowValue.innerText(), value);
  }
  assert.equal(page.url(), origin + checkoutPath);
}

async function withCheckoutPage(browser, origin, gateway, { reads, writes }, exercise) {
  const context = await browser.newContext({
    serviceWorkers: 'block',
    proxy: { server: gateway.origin, bypass: '<-loopback>,' + new URL(origin).host },
  });
  const blockedBusinessCalls = [];
  try {
    await context.addCookies([{ name: 'cf_at', value: SESSION, url: origin, httpOnly: true }]);
    await context.route('**/*', (route) => {
      const request = route.request();
      const target = new URL(request.url());
      const method = request.method();
      if (target.origin === origin) {
        if (method === 'POST' && writes.includes(target.pathname)) return route.continue();
        if (
          method === 'GET' &&
          (reads.includes(target.pathname) || target.pathname.startsWith('/_next/static/'))
        ) {
          return route.continue();
        }
        if (
          method !== 'GET' ||
          target.pathname.includes('/checkout/payment') ||
          target.pathname.startsWith(ORDERS) ||
          target.pathname === DELIVERIES ||
          target.pathname.startsWith(PAYMENTS)
        ) {
          blockedBusinessCalls.push(method + ' ' + target.pathname);
        }
      } else if (/toss|paypal/i.test(target.hostname) || method !== 'GET') {
        blockedBusinessCalls.push(method + ' ' + target.origin);
      }
      return route.abort();
    });
    await context.routeWebSocket('**/*', (route) => route.close());
    const page = await context.newPage();
    page.setDefaultTimeout(10_000);
    await exercise(page);
    assert.deepEqual(blockedBusinessCalls, []);
  } finally {
    await context.close();
  }
}

async function restoreUsdQuote(page, origin, gateway, action) {
  const response = page.waitForResponse(origin + QUOTES);
  const [[release]] = await Promise.all([gateway.waitForCorrectedQuote(), action()]);
  release();
  assert.equal((await response).status(), 200);
  await exact(page.getByRole('complementary', { name: 'Order total' }), '$37.25').waitFor();
}

async function enterEnglishCheckout(page, origin) {
  const main = page.getByRole('main');
  assert.equal((await page.goto(origin + '/cart'))?.status(), 200);
  assert.equal(await page.locator('html').getAttribute('lang'), 'ko');
  await main.getByRole('heading', { name: '장바구니', exact: true }).waitFor();
  await exact(main, PRODUCT).waitFor();
  const header = page.getByRole('banner');
  await button(header, '전체 메뉴 열기').click();
  const english = header
    .getByRole('dialog')
    .getByRole('navigation', { name: '언어 선택', exact: true })
    .getByRole('link', { name: 'English', exact: true });
  await english.hover();
  assert.equal(await english.getAttribute('href'), '/en/cart');
  await Promise.all([page.waitForURL(origin + '/en/cart'), english.click()]);
  assert.equal(await page.locator('html').getAttribute('lang'), 'en');
  await main.getByRole('heading', { name: 'Bag', exact: true }).waitFor();
  await exact(main, PRODUCT).waitFor();
  await exact(main, '$32.40').first().waitFor();
  const checkout = main.getByRole('link', { name: 'Checkout', exact: true });
  assert.equal(await checkout.getAttribute('href'), '/en/checkout');
  await Promise.all([page.waitForURL(origin + '/en/checkout'), checkout.click()]);
  assert.equal(await page.locator('html').getAttribute('lang'), 'en');
  await main.getByRole('heading', { name: 'Checkout', exact: true }).waitFor();
}

async function checkUsdCheckoutGuard(page, origin, gateway) {
  const checkout = origin + '/en/checkout';
  const shippingAddress = {
    recipientName: 'Synthetic recipient',
    recipientPhone: '+12025550123',
    countryCode: 'US',
    postalCode: VALID_POSTAL_CODE,
    addressLine1: 'Synthetic main street',
    addressLine2: 'Synthetic suite',
    city: 'Synthetic city',
    stateProvince: 'Synthetic state',
  };
  const main = page.getByRole('main');
  const form = main.locator('form');
  await form.waitFor();
  assert.equal(await input(form, 'countryCode').inputValue(), shippingAddress.countryCode);
  for (const [name, value] of Object.entries(shippingAddress)) {
    if (name !== 'countryCode') await input(form, name).fill(value);
  }

  await restoreUsdQuote(page, origin, gateway, () => button(form, 'Use this address').click());
  const preparationCount = gateway.paymentPreparations.length;
  const [rejected] = await Promise.all([
    page.waitForResponse(origin + ORDERS),
    button(main, 'Place order').click(),
  ]);
  assert.equal(rejected.status(), 409);
  assert.equal((await rejected.json()).dataHeader.resultCode, 'ORDER_065');
  assert.equal(await rejected.request().headerValue('authorization'), null);
  assert.equal(gateway.orderAttempts.length, 1);
  const [attempt] = gateway.orderAttempts;
  assert.match(attempt.idempotencyKey, /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i);
  assert.deepEqual(attempt.body, {
    items: [{ skuId: SKU, quantity: 1 }],
    shippingAddress,
    expectedTotalAmount: { amount: 3725, currency: 'USD' },
  });
  const alert = main.getByRole('alert').filter({ hasText: 'USD orders aren’t available yet.' });
  await alert.waitFor();
  assert.equal(await alert.innerText(), 'USD orders aren’t available yet.');
  await exact(main.locator('aside'), '$37.25').waitFor();

  await button(main, 'Edit').click();
  await form.waitFor();
  for (const [name, value] of Object.entries(shippingAddress)) {
    assert.equal(await input(form, name).inputValue(), value, name);
  }
  await input(form, 'addressLine1').fill('Discarded edit');
  await restoreUsdQuote(page, origin, gateway, () => button(form, 'Cancel').click());
  await button(main, 'Edit').click();
  assert.equal(await input(form, 'addressLine1').inputValue(), shippingAddress.addressLine1);
  assert.equal(page.url(), checkout);
  assert.equal(await page.locator('html').getAttribute('lang'), 'en');
  assert.equal(gateway.orderAttempts.length, 1);
  assert.equal(gateway.paymentPreparations.length, preparationCount);
  const storage = await page.evaluate(() =>
    JSON.stringify([...Object.entries(localStorage), ...Object.entries(sessionStorage)]),
  );
  assert.ok(!storage.includes(shippingAddress.recipientPhone));
  assert.ok(!storage.includes(shippingAddress.addressLine1));
}

const failurePath = '/en/checkout/payment/fail';
const retryPath = '/en/checkout/payment';
const storedPaymentPath = retryPath + '?orderId=' + STORED_USD_ORDER_ID;
const accountPath = '/en/mypage';
const historyPath = accountPath + '/orders';
const orderPath = historyPath + '/' + STORED_USD_ORDER_ID;
const untrustedMessage = 'Synthetic arbitrary gateway instructions';
const storedOrderReads = [
  retryPath,
  accountPath,
  historyPath,
  orderPath,
  ORDERS,
  STORED_USD_ORDER_API,
  STORED_USD_ORDER_API + '/claims',
  DELIVERIES,
];

async function assertPrivateMetadata(page) {
  await page.waitForFunction(() =>
    [...document.querySelectorAll('meta[name="robots"]')].some((tag) =>
      tag.content.split(/[\s,]+/).includes('noindex'),
    ),
  );
  assert.equal(await page.locator('link[rel~="canonical"], link[hreflang]').count(), 0);
}

async function checkStoredOrder(page, origin, gateway) {
  const main = page.getByRole('main');
  const before = gateway.orderReads.length;
  await page.getByRole('banner').getByRole('link', { name: 'My account', exact: true }).click();
  await page.waitForURL(origin + accountPath);
  await main
    .getByRole('link', { name: 'Orders Check order and payment status.', exact: true })
    .click();
  await page.waitForURL(origin + historyPath);

  const detail = page.getByRole('link', {
    name: 'View details (Order number ' + STORED_USD_ORDER_ID + ')',
    exact: true,
  });
  const entry = main.getByRole('listitem').filter({ has: detail });
  await exact(entry, '$28.12').waitFor();
  assert.equal(await detail.getAttribute('href'), orderPath);
  await detail.click();
  await page.waitForURL(origin + orderPath);
  await main.getByRole('heading', { name: 'Order details', exact: true }).waitFor();
  await exact(main, STORED_USD_ORDER_ID).waitFor();
  assert.equal(await page.locator('html').getAttribute('lang'), 'en');
  await exact(main, 'Awaiting payment').waitFor();
  await exact(main.getByRole('region', { name: 'Items', exact: true }), PRODUCT).waitFor();

  const amounts = main.getByRole('region', { name: 'Payment', exact: true });
  for (const [label, value] of [
    ['Subtotal', '$23.07'],
    ['Shipping', '$5.05'],
    ['Total', '$28.12'],
  ]) {
    assert.equal(await exact(amounts, label).locator('..').locator('dd').innerText(), value);
  }
  const continuePayment = main.getByRole('link', { name: 'Continue to payment', exact: true });
  assert.equal(await continuePayment.getAttribute('href'), storedPaymentPath);
  await assertPrivateMetadata(page);
  assert.deepEqual(
    gateway.orderReads
      .slice(before)
      .filter((path) => path === STORED_USD_ORDER_API || path.startsWith(ORDERS + '?')),
    [ORDERS + '?page=0&size=20', STORED_USD_ORDER_API],
  );
  return continuePayment;
}

async function checkBlockedPayment(page, origin, gateway, link) {
  const main = page.getByRole('main');
  const preparationsBefore = gateway.paymentPreparations.length;
  assert.equal(await link.getAttribute('href'), storedPaymentPath);
  const [rejected] = await Promise.all([
    page.waitForResponse(
      (response) => response.url() === origin + PAYMENTS && response.request().method() === 'POST',
    ),
    link.click(),
  ]);
  assert.equal(rejected.status(), 409);
  assert.equal((await rejected.json()).dataHeader.resultCode, 'PAYMENT_005');
  assert.deepEqual(gateway.paymentPreparations.slice(preparationsBefore), [
    { orderId: STORED_USD_ORDER_ID },
  ]);
  assert.equal(page.url(), origin + storedPaymentPath);
  assert.equal(await page.locator('html').getAttribute('lang'), 'en');
  const unavailable = main.getByRole('alert').filter({ hasText: 'Payments in this currency' });
  await unavailable.waitFor();
  assert.equal(await unavailable.innerText(), 'Payments in this currency aren’t available yet.');
  assert.equal(
    await main.getByRole('link', { name: 'Back to bag', exact: true }).getAttribute('href'),
    '/en/cart',
  );
  assert.equal(await button(main, 'Pay').count(), 0);
  assert.equal(await main.getByRole('button', { name: /PayPal|Pay now/i }).count(), 0);
  assert.equal(await main.locator('[id*="-payment-methods-"]').count(), 0);
  await assertPrivateMetadata(page);
}

async function checkFailureReturn(page, origin, gateway, code, message) {
  const url = new URL(failurePath, origin);
  url.search = new URLSearchParams({
    order: STORED_USD_ORDER_ID,
    orderId: 'synthetic-pg-order-not-our-id',
    code,
    message: untrustedMessage,
  });
  const preparationsBefore = gateway.paymentPreparations.length;
  assert.equal((await page.goto(url.href))?.status(), 200);
  assert.equal(await page.locator('html').getAttribute('lang'), 'en');
  const main = page.getByRole('main');
  await main.getByRole('heading', { name: 'Payment failed', exact: true }).waitFor();
  assert.equal(await main.getByRole('alert').innerText(), message);
  assert.equal(await exact(main, untrustedMessage).count(), 0);
  await assertPrivateMetadata(page);
  assert.equal(gateway.paymentPreparations.length, preparationsBefore);

  await checkBlockedPayment(
    page,
    origin,
    gateway,
    main.getByRole('link', { name: 'Pay again', exact: true }),
  );
  // The failure screen retries the payment; the existing account menu leads back to order details.
  await checkStoredOrder(page, origin, gateway);
  assert.equal(gateway.paymentPreparations.length, preparationsBefore + 1);
}

test(
  'overseas checkout recovery and the English USD order and payment guards',
  { timeout: 100_000 },
  async (t) => {
    const gateway = await startCheckoutGateway();
    t.after(() => gateway.close());
    const browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_EXECUTABLE,
      args: ['--disable-background-networking'],
    });
    t.after(() => browser.close());

    await withStorefront(t, gateway.origin, async (origin) => {
      for (const labels of languages) {
        await t.test(labels.locale + ' postal validation and USD quote recovery', () =>
          withCheckoutPage(
            browser,
            origin,
            gateway,
            {
              reads: [labels.prefix + '/cart', labels.prefix + '/checkout', CART, ADDRESSES],
              writes: [QUOTES],
            },
            (page) => checkRecovery(page, origin, gateway, labels),
          ),
        );
      }
      await t.test(
        'the language link leads to USD checkout and the stored order payment entry stays gated',
        () =>
          withCheckoutPage(
            browser,
            origin,
            gateway,
            {
              reads: ['/cart', '/en/cart', '/en/checkout', CART, ADDRESSES, ...storedOrderReads],
              writes: [QUOTES, ORDERS, PAYMENTS],
            },
            async (page) => {
              await enterEnglishCheckout(page, origin);
              await checkUsdCheckoutGuard(page, origin, gateway);
              // Continue from an already stored order after checkout returns ORDER_065.
              const continuePayment = await checkStoredOrder(page, origin, gateway);
              await checkBlockedPayment(page, origin, gateway, continuePayment);
            },
          ),
      );

      // These returns refer to a separately seeded USD order. No provider or successful prepare.
      for (const [code, message] of [
        ['PAY_PROCESS_CANCELED', 'You canceled the payment.'],
        ['PAY_PROCESS_ABORTED', 'The payment could not be completed.'],
      ]) {
        await t.test('English payment return keeps the same order for ' + code, () =>
          withCheckoutPage(
            browser,
            origin,
            gateway,
            {
              reads: [failurePath, ...storedOrderReads],
              writes: [PAYMENTS],
            },
            (page) => checkFailureReturn(page, origin, gateway, code, message),
          ),
        );
      }
    });
    assert.deepEqual(gateway.unexpected, []);
    assert.equal(gateway.orderAttempts.length, 1);
    assert.equal(gateway.paymentPreparations.length, 3);
    assert.equal(gateway.quotes.length, 6);
  },
);

const checkoutPath = '/en/checkout';
const loginPath = '/en/login';
const expiredMessage = 'Your session has expired. Please sign in again.';

async function switchCheckoutLocale(page, origin, { from, to, path }) {
  const header = page.getByRole('banner');
  await button(header, from === 'ko' ? '전체 메뉴 열기' : 'Open menu').click();
  const link = header
    .getByRole('dialog')
    .getByRole('navigation', { name: from === 'ko' ? '언어 선택' : 'Language', exact: true })
    .getByRole('link', { name: to === 'en' ? 'English' : '한국어', exact: true });
  await link.hover();
  assert.equal(await link.getAttribute('href'), path);
  await Promise.all([page.waitForURL(origin + path), link.click()]);
  assert.equal(await page.locator('html').getAttribute('lang'), to);
}

test(
  'checkout locale switch and cart return use the same saved addresses and currency rules',
  { timeout: 100_000 },
  async (t) => {
    const gateway = await startCheckoutGateway({ cartReturn: true });
    t.after(() => gateway.close());
    const browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_EXECUTABLE,
      args: ['--disable-background-networking'],
    });
    t.after(() => browser.close());

    await withStorefront(t, gateway.origin, (origin) =>
      withCheckoutPage(
        browser,
        origin,
        gateway,
        {
          reads: ['/cart', '/en/cart', '/checkout', '/en/checkout', CART, ADDRESSES],
          writes: [QUOTES],
        },
        async (page) => {
          const main = page.getByRole('main');
          assert.equal((await page.goto(origin + '/cart'))?.status(), 200);
          await exact(main, '품절 · 합계에서 빠집니다.').waitFor();
          const subtotal = (label) => exact(main, label).locator('..');
          await exact(subtotal('상품 합계'), '$32.40').waitFor();
          await switchCheckoutLocale(page, origin, { from: 'ko', to: 'en', path: '/en/cart' });
          await exact(subtotal('Subtotal'), '$32.40').waitFor();
          await exact(main, 'Sold out · Excluded from the subtotal.').waitFor();
          await switchCheckoutLocale(page, origin, { from: 'en', to: 'ko', path: '/cart' });
          const enter = main.getByRole('link', { name: '주문하기', exact: true });
          await Promise.all([page.waitForURL(origin + '/checkout'), enter.click()]);

          for (const labels of [
            {
              locale: 'ko',
              currencyError:
                '이 스토어의 통화로는 이 배송지에 배송할 수 없습니다. 다른 배송지를 골라 주세요.',
              country: '미국',
              placeOrder: '주문하기',
              summary: '결제 금액',
              back: '장바구니로 돌아가기',
              cart: '/cart',
            },
            {
              locale: 'en',
              currencyError:
                "This address cannot be shipped in this store's currency. Please choose another address.",
              country: 'United States',
              placeOrder: 'Place order',
              summary: 'Order total',
              back: 'Back to bag',
              cart: '/en/cart',
            },
          ]) {
            if (labels.locale === 'en') {
              await switchCheckoutLocale(page, origin, {
                from: 'ko',
                to: 'en',
                path: '/en/checkout',
              });
            }
            await main.getByRole('alert').filter({ hasText: labels.currencyError }).waitFor();
            const domestic = main.getByRole('radio', { name: /Synthetic domestic address/ });
            const overseas = main.getByRole('radio', { name: /Synthetic overseas address/ });
            assert.equal(await domestic.isChecked(), true);
            await exact(main, 'Washington, DC, ' + labels.country).waitFor();
            const place = button(main, labels.placeOrder);
            assert.equal(await place.isDisabled(), true);
            assert.equal(await exact(main, '$37.25').count(), 0);
            assert.equal(
              await main.getByRole('link', { name: labels.back, exact: true }).getAttribute('href'),
              labels.cart,
            );
            await overseas.check();
            await exact(
              main.getByRole('complementary', { name: labels.summary }),
              '$37.25',
            ).waitFor();
            assert.equal(await place.isEnabled(), true);
            assert.equal(await main.getByRole('alert').count(), 0);
          }

          gateway.stopCartSales();
          await switchCheckoutLocale(page, origin, { from: 'en', to: 'ko', path: '/checkout' });
          await exact(main, '주문할 수 있는 상품이 없습니다.').waitFor();
          await main.getByText('상품 2개는 주문서에서 빠졌습니다.').waitFor();
          const back = main.getByRole('link', { name: '장바구니로 돌아가기', exact: true });
          assert.equal(await back.count(), 1);
          await Promise.all([page.waitForURL(origin + '/cart'), back.click()]);
          await exact(main, '판매 중지 · 합계에서 빠집니다.').waitFor();
          assert.equal(await button(main, '주문하기').isDisabled(), true);
          await exact(subtotal('상품 합계'), '—').waitFor();

          await switchCheckoutLocale(page, origin, { from: 'ko', to: 'en', path: '/en/cart' });
          await exact(main, 'Sold out · Excluded from the subtotal.').waitFor();
          await exact(main, 'Not for sale · Excluded from the subtotal.').waitFor();
          assert.equal(await button(main, 'Checkout').isDisabled(), true);
          await exact(subtotal('Subtotal'), '—').waitFor();
          assert.deepEqual(
            gateway.quotes.map(({ destination }) => destination),
            [
              { countryCode: 'KR', postalCode: '04524' },
              { countryCode: 'US', postalCode: VALID_POSTAL_CODE },
              { countryCode: 'KR', postalCode: '04524' },
              { countryCode: 'US', postalCode: VALID_POSTAL_CODE },
            ],
          );
          assert.deepEqual(gateway.orderAttempts, []);
          assert.deepEqual(gateway.paymentPreparations, []);
          assert.deepEqual(gateway.unexpected, []);
        },
      ),
    );
  },
);

function waitForApi(page, origin, path, method) {
  return page.waitForResponse(
    (response) => response.url() === origin + path && response.request().method() === method,
  );
}

async function openResumeLogin(page, origin, returnPath) {
  const login = page.getByRole('main').getByRole('link', { name: 'Sign in', exact: true });
  const expected = loginPath + '?next=' + encodeURIComponent(returnPath);
  assert.equal(await login.getAttribute('href'), expected);
  await Promise.all([page.waitForURL(origin + expected), login.click()]);
}

async function submitResumeLogin(page, origin, email) {
  const main = page.getByRole('main');
  await main.getByLabel('Email', { exact: true }).fill(email);
  await main.getByLabel('Password', { exact: true }).fill(PASSWORD);
  const [response] = await Promise.all([
    waitForApi(page, origin, LOGIN, 'POST'),
    button(main, 'Sign in').click(),
  ]);
  assert.equal(response.status(), 200);
  assert.equal((await response.json()).dataBody, null);
}

async function checkCheckoutSessionResume(page, origin, gateway) {
  const main = page.getByRole('main');
  await restoreUsdQuote(page, origin, gateway, () => page.goto(origin + checkoutPath));
  const placeOrder = button(main, 'Place order');
  const totals = main.getByRole('complementary', { name: 'Order total' });
  await placeOrder.and(main.locator('button:enabled')).waitFor();

  gateway.expireSession(SESSION);
  const denied = waitForApi(page, origin, CART, 'GET');
  await page.reload();
  const rejection = await denied;
  assert.equal(rejection.status(), 401);
  assert.equal((await rejection.json()).dataHeader.resultCode, 'SECURITY_002');
  await exact(main.getByRole('alert'), expiredMessage).waitFor();
  assert.equal(await placeOrder.count(), 0);
  assert.equal(await exact(totals, '$37.25').count(), 0);
  assert.equal(gateway.quotes.length, 1);
  await openResumeLogin(page, origin, '/checkout');

  const freshQuote = waitForApi(page, origin, QUOTES, 'POST');
  const [[release]] = await Promise.all([
    gateway.waitForCorrectedQuote(),
    submitResumeLogin(page, origin, OWNER_EMAIL),
  ]);
  try {
    await page.waitForURL(origin + checkoutPath);
    await exact(main, 'Calculating your total…').waitFor();
    assert.ok(await placeOrder.isDisabled());
    assert.equal(await main.locator('aside dl').count(), 0);
    assert.equal(await page.locator('html').getAttribute('lang'), 'en');
  } finally {
    release();
  }
  const response = await freshQuote;
  assert.equal(response.status(), 200);
  assert.deepEqual((await response.json()).dataBody.amounts.totalAmount, {
    amount: 3925,
    currency: 'USD',
  });
  await exact(totals, '$39.25').waitFor();
  await placeOrder.and(main.locator('button:enabled')).waitFor();
  assert.equal(await exact(totals, '$37.25').count(), 0);
  assert.deepEqual(
    gateway.quotes,
    Array.from({ length: 2 }, () => ({
      items: [{ skuId: SKU, quantity: 1 }],
      destination: { countryCode: 'US', postalCode: VALID_POSTAL_CODE },
    })),
  );
}

async function checkOrderSessionResume(page, origin, gateway) {
  const main = page.getByRole('main');
  const continuePayment = await checkStoredOrder(page, origin, gateway);
  await continuePayment.waitFor();

  const historyLink = main.getByRole('link', { name: '← Orders', exact: true });
  const [history] = await Promise.all([
    waitForApi(page, origin, ORDERS + '?page=0&size=20', 'GET'),
    page.waitForURL(origin + historyPath),
    historyLink.click(),
  ]);
  assert.equal(history.status(), 200);
  await exact(main, '$28.12').waitFor();
  gateway.expireSession(RESUMED_SESSION);
  const assertOrderHidden = async () => {
    assert.equal(await continuePayment.count(), 0);
    assert.equal(await exact(main, '$28.12').count(), 0);
  };
  const denied = waitForApi(page, origin, STORED_USD_ORDER_API, 'GET');
  const [[releaseExpired]] = await Promise.all([gateway.waitForOrderRecheck(), page.goBack()]);
  try {
    await page.waitForURL(origin + orderPath);
    await assertOrderHidden();
  } finally {
    releaseExpired();
  }
  const rejection = await denied;
  assert.equal(rejection.status(), 401);
  assert.equal((await rejection.json()).dataHeader.resultCode, 'SECURITY_002');
  await exact(main.getByRole('alert'), expiredMessage).waitFor();
  await assertOrderHidden();

  // The failed refresh cleared the expired cookies. A direct payment entry must stay at login.
  const paymentPage = await page.context().newPage();
  try {
    await paymentPage.goto(origin + storedPaymentPath);
    await paymentPage.waitForURL(
      origin + loginPath + '?next=' + encodeURIComponent(storedPaymentPath.slice('/en'.length)),
      { timeout: 10_000 },
    );
    await paymentPage.getByRole('heading', { name: 'Sign in', exact: true }).waitFor();
  } finally {
    await paymentPage.close();
  }

  await openResumeLogin(page, origin, orderPath.slice('/en'.length));
  const rechecked = waitForApi(page, origin, STORED_USD_ORDER_API, 'GET');
  const [[releaseOther]] = await Promise.all([
    gateway.waitForOrderRecheck(),
    submitResumeLogin(page, origin, OTHER_EMAIL),
  ]);
  try {
    await page.waitForURL(origin + orderPath);
    await assertOrderHidden();
  } finally {
    releaseOther();
  }
  const response = await rechecked;
  assert.equal(response.status(), 404);
  assert.equal((await response.json()).dataHeader.resultCode, 'ORDER_001');
  await exact(main.getByRole('alert'), 'We couldn’t find this order.').waitFor();
  await assertOrderHidden();
  assert.equal(await page.locator('html').getAttribute('lang'), 'en');
}

test(
  'English checkout and payment entry revalidate after session expiry',
  { timeout: 90_000 },
  async (t) => {
    const gateway = await startCheckoutGateway({ sessionResume: true });
    t.after(() => gateway.close());
    const browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_EXECUTABLE,
      args: ['--disable-background-networking'],
    });
    t.after(() => browser.close());

    await withStorefront(t, gateway.origin, (origin) =>
      withCheckoutPage(
        browser,
        origin,
        gateway,
        {
          reads: [checkoutPath, loginPath, CART, ADDRESSES, ...storedOrderReads],
          writes: [QUOTES, LOGIN],
        },
        async (page) => {
          await checkCheckoutSessionResume(page, origin, gateway);
          await checkOrderSessionResume(page, origin, gateway);
        },
      ),
    );

    const sessionsFor = (path) =>
      gateway.sessionRequests
        .filter((request) => request.path === path)
        .map(({ session }) => session);
    assert.deepEqual(sessionsFor(QUOTES), [SESSION, RESUMED_SESSION]);
    assert.deepEqual(sessionsFor(STORED_USD_ORDER_API), [
      RESUMED_SESSION,
      RESUMED_SESSION,
      OTHER_SESSION,
    ]);
    assert.deepEqual(
      gateway.sessionRequests.filter(({ method, path }) => method === 'POST' && path !== QUOTES),
      [],
    );
    assert.deepEqual(gateway.unexpected, []);
  },
);
