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
  INVALID_POSTAL_CODE,
  PRODUCT,
  QUOTES,
  SESSION,
  SKU,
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

test(
  'a fresh overseas address recovers its USD quote after postal validation in both languages',
  {
    timeout: 90_000,
  },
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
        await t.test(labels.locale, async () => {
          const context = await browser.newContext({
            serviceWorkers: 'block',
            proxy: { server: gateway.origin, bypass: '<-loopback>,' + new URL(origin).host },
          });
          const blockedBusinessCalls = [];
          try {
            await context.addCookies([
              { name: 'cf_at', value: SESSION, url: origin, httpOnly: true },
            ]);
            const pages = new Set([labels.prefix + '/cart', labels.prefix + '/checkout']);
            await context.route('**/*', (route) => {
              const request = route.request();
              const target = new URL(request.url());
              const method = request.method();
              if (target.origin === origin) {
                if (method === 'POST' && target.pathname === QUOTES) return route.continue();
                if (
                  method === 'GET' &&
                  (pages.has(target.pathname) ||
                    [CART, ADDRESSES].includes(target.pathname) ||
                    target.pathname.startsWith('/_next/static/'))
                ) {
                  return route.continue();
                }
                if (
                  method !== 'GET' ||
                  target.pathname.startsWith(labels.prefix + '/checkout/payment') ||
                  target.pathname.startsWith('/api/v1/orders') ||
                  target.pathname.startsWith('/api/v1/payments')
                ) {
                  blockedBusinessCalls.push(method + ' ' + target.pathname);
                }
              }
              return route.abort();
            });
            await context.routeWebSocket('**/*', (route) => route.close());
            const page = await context.newPage();
            page.setDefaultTimeout(10_000);
            await checkRecovery(page, origin, gateway, labels);
            assert.deepEqual(blockedBusinessCalls, []);
          } finally {
            await context.close();
          }
        });
      }
    });
    assert.deepEqual(gateway.unexpected, []);
    assert.equal(gateway.quotes.length, 4);
  },
);
