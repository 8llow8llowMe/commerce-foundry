// From frontend/, build the production storefront with a loopback-only gateway:
//   LOCALE_HOSTS='' GATEWAY_URL=http://127.0.0.1:1 \
//     NEXT_PUBLIC_SITE_URL=https://order-history.test NEXT_TELEMETRY_DISABLED=1 \
//     corepack pnpm --filter @cf/storefront build
//   NODE_PATH=/path/to/external/node_modules CHROMIUM_EXECUTABLE=/path/to/chromium \
//     node --test browser-tests/english-order-history-currency.test.mjs
// Requires Playwright 1.48+ and Chromium. Runtime uses only the suite's loopback gateway.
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
import { stripVTControlCharacters } from 'node:util';
import {
  CONFIRM_API,
  CONFIRM_INPUT,
  CUSTOMER_SESSION,
  DELIVERIES_API,
  EXPIRED_SESSION,
  FORBIDDEN_MESSAGE,
  LIST_API,
  LOGIN_API,
  LOGIN_INPUT,
  NEXT_LIST_API,
  ORDERS_API,
  OTHER_CUSTOMER_SESSION,
  PAYMENT_STATUS_API,
  WRONG_ROLE_SESSION,
  detailApi,
  domesticOrder,
  internationalOrder,
  startOrderHistoryGateway,
} from './fixtures/english-order-history-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright');
const ORDERS_PAGE = '/en/mypage/orders';
const PAYMENT_RETURN = '/checkout/payment/success';
const FORMATTED_DOMESTIC_PHONE = '010-0000-0000';
const detailPage = (orderId) => ORDERS_PAGE + '/' + orderId;
const orderIds = [internationalOrder.orderId, domesticOrder.orderId];
const readPaths = new Set([
  ORDERS_PAGE,
  ORDERS_API,
  DELIVERIES_API,
  ...orderIds.flatMap((id) => [detailPage(id), detailApi(id), detailApi(id) + '/claims']),
]);

async function withStorefront(t, scratch, gatewayOrigin, exercise) {
  const next = join(import.meta.dirname, '../apps/storefront/.next');
  const standalone = join(scratch, 'standalone');
  const cwd = join(standalone, 'apps/storefront');
  await cp(join(next, 'standalone'), standalone, {
    recursive: true,
    verbatimSymlinks: true,
    // Next can copy build-time environment files into its standalone output.
    filter: (source) => !/^\.env(?:\.|$)/.test(basename(source)),
  });
  await cp(join(next, 'static'), join(cwd, '.next/static'), { recursive: true });

  // Next normalizes loopback rewrites to localhost, and its standalone entry point rejects PORT=0.
  const probe = createServer().listen(0, '127.0.0.1');
  await once(probe, 'listening');
  const { port } = probe.address();
  const released = once(probe, 'close');
  probe.close();
  await released;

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

async function withSession(
  browser,
  origin,
  gatewayOrigin,
  session,
  exercise,
  { pages = [], posts = [] } = {},
) {
  const context = await browser.newContext({
    serviceWorkers: 'block',
    proxy: { server: gatewayOrigin, bypass: '<-loopback>,' + new URL(origin).host },
  });
  const blockedWrites = [];
  try {
    // Install an opaque fixture value in the normal httpOnly storefront cookie.
    if (session) {
      await context.addCookies([{ name: 'cf_at', value: session, url: origin, httpOnly: true }]);
    }
    await context.route('**/*', (route) => {
      const request = route.request();
      const target = new URL(request.url());
      if (target.origin !== origin) return route.abort();
      if (request.method() === 'POST' && posts.includes(target.pathname)) return route.continue();
      if (
        request.method() === 'GET' &&
        (readPaths.has(target.pathname) ||
          pages.includes(target.pathname) ||
          target.pathname.startsWith('/_next/static/'))
      ) {
        return route.continue();
      }
      if (
        request.method() !== 'GET' &&
        /^\/api\/v1\/(orders|payments)(\/|$)/.test(target.pathname)
      ) {
        blockedWrites.push(request.method() + ' ' + target.pathname);
      }
      return route.abort();
    });
    await context.routeWebSocket('**/*', (route) => route.close());
    const page = await context.newPage();
    page.setDefaultTimeout(10_000);
    await exercise(page);
    assert.deepEqual(blockedWrites, []);
  } finally {
    await context.close();
  }
}

const text = (scope, value) => scope.getByText(value, { exact: true });

async function openPage(page, url, heading, locale = 'en') {
  const response = await page.goto(url);
  assert.equal(response?.status(), 200);
  assert.equal(await page.locator('html').getAttribute('lang'), locale);
  const main = page.getByRole('main');
  await main.getByRole('heading', { name: heading, exact: true }).waitFor();
  return main;
}

async function clickDetail(page, origin, main, orderId, expectedTotal) {
  const name = 'View details (Order number ' + orderId + ')';
  const detailsLink = page.getByRole('link', { name, exact: true });
  const entry = main.getByRole('listitem').filter({ has: detailsLink });
  const link = entry.getByRole('link', { name, exact: true });
  await text(entry, expectedTotal).waitFor();
  await text(entry, 'Preparing').waitFor();
  assert.equal(await link.getAttribute('href'), detailPage(orderId));
  await Promise.all([page.waitForURL(origin + detailPage(orderId)), link.click()]);
  await main.getByRole('heading', { name: 'Order details', exact: true }).waitFor();
  assert.equal(await page.locator('html').getAttribute('lang'), 'en');
  await text(main, 'Preparing').waitFor();
}

async function assertAmount(payment, label, expected) {
  const value = text(payment, label).locator('..').locator('dd');
  await value.waitFor();
  assert.equal(await value.innerText(), expected);
}

async function checkCustomer(page, origin) {
  const main = await openPage(page, origin + ORDERS_PAGE, 'Orders');
  await clickDetail(page, origin, main, internationalOrder.orderId, '$47.26');

  const items = main.getByRole('region', { name: 'Items', exact: true });
  const [swatch, pouch] = internationalOrder.items;
  for (const [item, amount] of [
    [swatch, '$0.07'],
    [pouch, '$47.19'],
  ]) {
    const row = items.getByRole('listitem').filter({ has: text(page, item.productName) });
    await text(row, amount).waitFor();
  }
  const payment = main.getByRole('region', { name: 'Payment', exact: true });
  await assertAmount(payment, 'Subtotal', '$47.26');
  await assertAmount(payment, 'Shipping', '$0.00');
  await assertAmount(payment, 'Total', '$47.26');
  // The zero base and weight fees render. A missing free-shipping threshold adds no note.
  assert.deepEqual(await payment.getByRole('listitem').allTextContents(), [
    'Base fee $0.00',
    'Weight fee $0.00 (Fixture zone)',
  ]);

  const back = main.getByRole('link', { name: '← Orders', exact: true });
  await Promise.all([page.waitForURL(origin + ORDERS_PAGE), back.click()]);
  await clickDetail(page, origin, main, domesticOrder.orderId, '₩13,000');
  await assertAmount(payment, 'Shipping', '₩2,500');
  // A domestic order's nullable weight fee adds no weight note or synthetic zero.
  assert.deepEqual(await payment.getByRole('listitem').allTextContents(), ['Base fee ₩2,500']);
}

async function checkForbidden(page, origin) {
  for (const [path, api, heading] of [
    [ORDERS_PAGE, LIST_API, 'Orders'],
    [
      detailPage(internationalOrder.orderId),
      detailApi(internationalOrder.orderId),
      'Order details',
    ],
  ]) {
    const [response, main] = await Promise.all([
      page.waitForResponse(origin + api),
      openPage(page, origin + path, heading),
    ]);
    assert.equal(response.request().method(), 'GET');
    assert.equal(response.status(), 403);
    const { dataHeader, dataBody } = await response.json();
    assert.equal(dataHeader.success, false);
    assert.equal(dataHeader.resultCode, 'SECURITY_005');
    assert.equal(dataBody, null);

    const alert = main.getByRole('alert');
    await alert.waitFor();
    assert.equal(
      await alert.innerText(),
      'We couldn’t load your orders. Please try again in a moment.',
    );
    await main.getByRole('button', { name: 'Reload', exact: true }).waitFor();
    const body = page.locator('body');
    const rendered = await body.innerText();
    assert.doesNotMatch(rendered, /\$\d|₩\d|SECURITY_005/);
    assert.ok(!rendered.includes(FORBIDDEN_MESSAGE));
    const domText = await body.textContent();
    assert.ok(!domText.includes(FORMATTED_DOMESTIC_PHONE));
    for (const order of [internationalOrder, domesticOrder]) {
      assert.ok(!rendered.includes(order.orderId));
      assert.equal(await body.locator('a[href="' + detailPage(order.orderId) + '"]').count(), 0);
      for (const value of [
        order.shippingAddress.recipientName,
        order.shippingAddress.recipientPhone,
        order.shippingAddress.addressLine1,
        ...order.items.map((item) => item.productName),
      ]) {
        assert.ok(!domText.includes(value), 'Unauthorized DOM exposed fixture text: ' + value);
      }
    }
    assert.equal(await main.getByRole('link', { name: /^View details/ }).count(), 0);
    assert.equal(
      await main.getByRole('region', { name: /^(Items|Payment|Shipping address)$/ }).count(),
      0,
    );
  }
}

async function withOrderHistory(t, exercise, options) {
  const scratch = await mkdtemp(join(tmpdir(), 'cf-order-history-'));
  t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
  const gateway = await startOrderHistoryGateway(options);
  t.after(() => gateway.close());
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_EXECUTABLE,
    proxy: { server: gateway.origin, bypass: '<-loopback>' },
    timeout: 25_000,
  });
  t.after(() => browser.close());
  await withStorefront(t, scratch, gateway.origin, (origin) => exercise(browser, origin, gateway));
}

async function signIn(page, origin, returnUrl, locale = 'en') {
  const labels =
    locale === 'ko'
      ? { signIn: '로그인', email: '이메일', password: '비밀번호' }
      : { signIn: 'Sign in', email: 'Email', password: 'Password' };
  const main = page.getByRole('main');
  await main.getByRole('heading', { name: labels.signIn, exact: true }).waitFor();
  assert.equal(await page.locator('html').getAttribute('lang'), locale);
  await main.getByLabel(labels.email, { exact: true }).fill(LOGIN_INPUT.email);
  await main.getByLabel(labels.password, { exact: true }).fill(LOGIN_INPUT.password);
  const [login] = await Promise.all([
    page.waitForResponse(origin + LOGIN_API),
    page.waitForURL(returnUrl),
    main.getByRole('button', { name: labels.signIn, exact: true }).click(),
  ]);
  assert.equal(login.status(), 200);
  assert.equal((await login.json()).dataBody, null);
  const access = (await page.context().cookies(origin)).find(({ name }) => name === 'cf_at');
  assert.equal(access?.httpOnly, true);
  assert.equal(access?.value, CUSTOMER_SESSION);
}

function paymentCallbackPath() {
  const query = new URLSearchParams({
    paymentKey: CONFIRM_INPUT.paymentKey,
    orderId: CONFIRM_INPUT.pgOrderId,
    amount: String(CONFIRM_INPUT.amount.amount),
    order: '310797', // An unrelated callback hint must not choose the detail link.
  });
  return PAYMENT_RETURN + '?' + query;
}

async function checkPaymentReturn(page, origin, labels) {
  const resumePath = paymentCallbackPath();
  const returnUrl = origin + labels.prefix + resumePath;
  if (labels.locale === 'en') {
    await page.goto(returnUrl);
    const login = new URL(page.url());
    assert.equal(login.pathname, '/en/login');
    assert.equal(login.searchParams.get('next'), resumePath);
    await signIn(page, origin, returnUrl);
  } else {
    await page.goto(returnUrl);
  }

  const main = page.getByRole('main');
  await text(main.getByRole('status'), labels.done).waitFor();
  assert.equal(await page.locator('html').getAttribute('lang'), labels.locale);
  await assertAmount(main, labels.amount, labels.total);
  const link = main.getByRole('link', { name: labels.details, exact: true });
  const path = labels.prefix + '/mypage/orders/' + domesticOrder.orderId;
  assert.equal(await link.getAttribute('href'), path);
  await Promise.all([page.waitForURL(origin + path), link.click()]);
  await main.getByRole('heading', { name: labels.details, exact: true }).waitFor();
  assert.equal(await page.locator('html').getAttribute('lang'), labels.locale);
  await assertAmount(main.getByRole('region', { name: labels.payment }), labels.sum, labels.total);
}

// If React registers the next timer after the jump, let the longest delay still elapse.
async function pollPayment(page, origin) {
  const [response] = await Promise.all([
    page.waitForResponse(origin + PAYMENT_STATUS_API, { timeout: 30_000 }),
    page.clock.fastForward(22_000),
  ]);
  assert.equal(response.request().method(), 'GET');
  assert.equal(response.request().headers()['idempotency-key'], undefined);
  return response;
}

const delayedPaymentStatuses = ['IN_PROGRESS', 'UNKNOWN', 'UNKNOWN', 'UNKNOWN', 'UNKNOWN'];
const recoveryLocales = [
  {
    locale: 'en',
    prefix: '/en',
    details: 'Order details',
    pending: 'Checking the payment result. Please wait a moment.',
    exhausted: /please don’t pay again/i,
    checkAgain: 'Check again',
    payAgain: 'Pay again',
    signIn: 'Sign in',
    expired: 'Your session has expired. Please sign in again.',
    payment: 'Payment',
    sum: 'Total',
    total: '₩13,000',
  },
  {
    locale: 'ko',
    prefix: '',
    details: '주문 상세',
    pending: '결제 결과를 확인하고 있습니다. 잠시만 기다려 주세요.',
    exhausted: /다시 결제하지 말고/,
    checkAgain: '다시 확인',
    payAgain: '다시 결제하기',
    signIn: '로그인',
    expired: '로그인이 만료되었습니다. 다시 로그인해 주세요.',
    payment: '결제 금액',
    sum: '총 결제 금액',
    total: '13,000원',
  },
];

async function checkPendingRecovery(page, origin, labels, needsSignIn) {
  await page.clock.install();
  await page.goto(origin + labels.prefix + paymentCallbackPath());
  const main = page.getByRole('main');
  await text(main, labels.pending).waitFor();
  for (const status of delayedPaymentStatuses) {
    const reply = await pollPayment(page, origin);
    assert.equal(reply.status(), 200);
    assert.equal((await reply.json()).dataBody.status.code, status);
  }
  const alert = main.getByRole('alert');
  assert.match(await alert.innerText(), labels.exhausted);
  assert.equal(await main.getByRole('link', { name: labels.payAgain, exact: true }).count(), 0);

  const orderPath = '/mypage/orders/' + domesticOrder.orderId;
  const orderUrl = origin + labels.prefix + orderPath;
  if (needsSignIn) {
    await main.getByRole('button', { name: labels.checkAgain, exact: true }).click();
    const reply = await pollPayment(page, origin);
    assert.equal(reply.status(), 401);
    await alert.filter({ hasText: labels.expired }).waitFor();
    assert.equal(await alert.innerText(), labels.expired);
    const login = main.getByRole('link', { name: labels.signIn, exact: true });
    const loginPath = labels.prefix + '/login?next=' + encodeURIComponent(orderPath);
    assert.equal(await login.getAttribute('href'), loginPath);
    await Promise.all([page.waitForURL(origin + loginPath), login.click()]);
    await signIn(page, origin, orderUrl, labels.locale);
  } else {
    const details = main.getByRole('link', { name: labels.details, exact: true });
    assert.equal(await details.getAttribute('href'), labels.prefix + orderPath);
    await Promise.all([page.waitForURL(orderUrl), details.click()]);
  }
  await main.getByRole('heading', { name: labels.details, exact: true }).waitFor();
  assert.equal(await page.locator('html').getAttribute('lang'), labels.locale);
  await assertAmount(main.getByRole('region', { name: labels.payment }), labels.sum, labels.total);
  await page.clock.fastForward(60_000);
}

async function checkExpiredUsdOrder(page, origin) {
  const api = detailApi(internationalOrder.orderId);
  const path = detailPage(internationalOrder.orderId);
  const [rejected, main] = await Promise.all([
    page.waitForResponse(origin + api),
    openPage(page, origin + path, 'Order details'),
  ]);
  assert.equal(rejected.status(), 401);
  assert.equal((await rejected.json()).dataBody, null);
  await text(main.getByRole('alert'), 'Your session has expired. Please sign in again.').waitFor();
  assert.equal(await text(main, '$47.26').count(), 0);
  const signInLink = main.getByRole('link', { name: 'Sign in', exact: true });
  const loginPath = '/en/login?next=' + encodeURIComponent(path.slice('/en'.length));
  assert.equal(await signInLink.getAttribute('href'), loginPath);
  await Promise.all([page.waitForURL(origin + loginPath), signInLink.click()]);
  await signIn(page, origin, origin + path);
  await main.getByRole('heading', { name: 'Order details', exact: true }).waitFor();
  assert.equal(await page.locator('html').getAttribute('lang'), 'en');
  await assertAmount(main.getByRole('region', { name: 'Payment' }), 'Total', '$47.26');
}

test(
  'English order history displays stored money and withholds orders on 403',
  { timeout: 90_000 },
  async (t) => {
    await withOrderHistory(t, async (browser, origin, gateway) => {
      await withSession(browser, origin, gateway.origin, CUSTOMER_SESSION, (page) =>
        checkCustomer(page, origin),
      );
      await withSession(browser, origin, gateway.origin, WRONG_ROLE_SESSION, (page) =>
        checkForbidden(page, origin),
      );
      for (const [session, paths] of [
        [CUSTOMER_SESSION, [LIST_API, ...orderIds.map(detailApi)]],
        [WRONG_ROLE_SESSION, [LIST_API, detailApi(internationalOrder.orderId)]],
      ]) {
        for (const path of paths) {
          assert.ok(
            gateway.reads.some(
              (read) =>
                read.path === path && read.authorization === 'Bearer ' + session && !read.hasCookie,
            ),
            'Expected BFF Bearer-only GET ' + path + ' for ' + session,
          );
        }
      }
    });
  },
);

const historyLocales = {
  ko: {
    lang: 'ko',
    list: '/mypage/orders',
    listHeading: '주문 내역',
    detailHeading: '주문 상세',
    more: '더 보기',
    menu: '전체 메뉴 열기',
    language: '언어 선택',
    name: '한국어',
    details: '상세 보기',
    number: '주문 번호',
    status: '상품 준비중',
    payment: '결제 금액',
    total: '총 결제 금액',
    won: '13,000원',
    empty: '아직 주문한 내역이 없습니다.',
    notFound: '주문을 찾을 수 없습니다.',
  },
  en: {
    lang: 'en',
    list: ORDERS_PAGE,
    listHeading: 'Orders',
    detailHeading: 'Order details',
    more: 'Load more',
    menu: 'Open menu',
    language: 'Language',
    name: 'English',
    details: 'View details',
    number: 'Order number',
    status: 'Preparing',
    payment: 'Payment',
    total: 'Total',
    won: '₩13,000',
    empty: 'You haven’t placed any orders yet.',
    notFound: 'We couldn’t find this order.',
  },
};
const orderPath = (labels, order) => labels.list + '/' + order.orderId;
const usdTotal = '$47.26';

async function assertHistoryLocation(page, expectedUrl, labels, heading) {
  await page.waitForURL(expectedUrl);
  const main = page.getByRole('main');
  await main.getByRole('heading', { name: heading, exact: true }).waitFor();
  assert.equal(await page.locator('html').getAttribute('lang'), labels.lang);
}

async function switchHistoryLanguage(page, origin, before, after, path) {
  const header = page.getByRole('banner');
  await header.getByRole('button', { name: before.menu, exact: true }).click();
  const language = header
    .getByRole('dialog')
    .getByRole('navigation', { name: before.language, exact: true })
    .getByRole('link', { name: after.name, exact: true });
  await language.hover();
  assert.equal(await language.getAttribute('href'), path);
  await Promise.all([page.waitForURL(origin + path), language.click()]);
}

async function assertHistoryRow(main, labels, order, total) {
  const name = labels.details + ' (' + labels.number + ' ' + order.orderId + ')';
  const link = main.getByRole('link', { name, exact: true });
  const row = link.locator('xpath=ancestor::li[1]');
  await text(row, total).waitFor();
  await text(row, labels.status).waitFor();
  assert.equal(await link.getAttribute('href'), orderPath(labels, order));
  return link;
}

async function assertHistoryDetail(page, origin, labels, order, total) {
  await assertHistoryLocation(
    page,
    origin + orderPath(labels, order),
    labels,
    labels.detailHeading,
  );
  const main = page.getByRole('main');
  await assertAmount(main, labels.number, order.orderId);
  await text(main, labels.status).waitFor();
  await assertAmount(main.getByRole('region', { name: labels.payment }), labels.total, total);
  const back = main.getByRole('link', { name: '← ' + labels.listHeading, exact: true });
  assert.equal(await back.getAttribute('href'), labels.list);
  return back;
}

async function assertFirstHistorySlice(main, labels) {
  const usdLink = await assertHistoryRow(main, labels, internationalOrder, usdTotal);
  const links = main.getByRole('link', { name: new RegExp('^' + labels.details) });
  assert.equal(await links.count(), 20);
  assert.equal(await main.locator('a[href="' + orderPath(labels, domesticOrder) + '"]').count(), 0);
  return usdLink;
}

async function loadNextHistorySlice(page, origin, main, labels) {
  const more = main.getByRole('button', { name: labels.more, exact: true });
  const [response] = await Promise.all([
    page.waitForResponse(origin + NEXT_LIST_API),
    more.click(),
  ]);
  assert.equal(response.request().method(), 'GET');
  assert.equal(response.status(), 200);
  const krwLink = await assertHistoryRow(main, labels, domesticOrder, labels.won);
  await assertHistoryRow(main, labels, internationalOrder, usdTotal);
  await more.waitFor({ state: 'hidden' });
  assert.equal(
    await main.getByRole('link', { name: new RegExp('^' + labels.details) }).count(),
    21,
  );
  return krwLink;
}

async function checkOrderHistoryNavigation(page, origin) {
  const { ko, en } = historyLocales;
  const main = await openPage(page, origin + ko.list, ko.listHeading, ko.lang);
  const usd = await assertFirstHistorySlice(main, ko);
  await usd.click();
  await assertHistoryDetail(page, origin, ko, internationalOrder, usdTotal);

  await switchHistoryLanguage(page, origin, ko, en, orderPath(en, internationalOrder));
  await assertHistoryDetail(page, origin, en, internationalOrder, usdTotal);
  await page.goBack();
  await assertHistoryDetail(page, origin, ko, internationalOrder, usdTotal);
  await page.goBack();
  await assertHistoryLocation(page, origin + ko.list, ko, ko.listHeading);
  await assertFirstHistorySlice(main, ko);

  await page.goForward();
  await assertHistoryDetail(page, origin, ko, internationalOrder, usdTotal);
  await page.goForward();
  const backEn = await assertHistoryDetail(page, origin, en, internationalOrder, usdTotal);
  await backEn.click();
  await assertHistoryLocation(page, origin + en.list, en, en.listHeading);
  await assertFirstHistorySlice(main, en);
  const krw = await loadNextHistorySlice(page, origin, main, en);
  await krw.click();
  await assertHistoryDetail(page, origin, en, domesticOrder, en.won);

  await switchHistoryLanguage(page, origin, en, ko, orderPath(ko, domesticOrder));
  const backKo = await assertHistoryDetail(page, origin, ko, domesticOrder, ko.won);
  await backKo.click();
  await assertHistoryLocation(page, origin + ko.list, ko, ko.listHeading);
  await assertFirstHistorySlice(main, ko);
  await loadNextHistorySlice(page, origin, main, ko);
}

async function checkForeignOrderHistory(page, origin) {
  const { ko, en } = historyLocales;
  const path = orderPath(ko, internationalOrder);
  const api = origin + detailApi(internationalOrder.orderId);
  const main = await openPage(page, origin + ko.list, ko.listHeading, ko.lang);
  await text(main, ko.empty).waitFor();
  const assertWithheld = async (labels) => {
    await assertHistoryLocation(
      page,
      origin + orderPath(labels, internationalOrder),
      labels,
      labels.detailHeading,
    );
    const alert = main.getByRole('alert').filter({ hasText: labels.notFound });
    await alert.waitFor();
    assert.equal(await alert.innerText(), labels.notFound);
    const rendered = await main.textContent();
    for (const value of [
      internationalOrder.orderId,
      usdTotal,
      ...internationalOrder.items.map(({ productName }) => productName),
      internationalOrder.shippingAddress.recipientName,
      internationalOrder.shippingAddress.recipientPhone,
      internationalOrder.shippingAddress.addressLine1,
    ]) {
      assert.ok(!rendered.includes(value), 'Foreign order data appeared: ' + value);
    }
    assert.equal(await main.getByRole('region', { name: labels.payment }).count(), 0);
  };
  for (const [labels, navigate] of [
    [ko, () => page.goto(origin + path)],
    [en, () => switchHistoryLanguage(page, origin, ko, en, orderPath(en, internationalOrder))],
  ]) {
    const [response] = await Promise.all([page.waitForResponse(api), navigate()]);
    const { dataHeader, dataBody } = await response.json();
    assert.equal(response.request().method(), 'GET');
    assert.equal(response.status(), 404);
    assert.equal(dataHeader.resultCode, 'ORDER_001');
    assert.equal(dataBody, null);
    await assertWithheld(labels);
  }
  await page.goBack();
  await assertWithheld(ko);
  await page.goBack();
  await assertHistoryLocation(page, origin + ko.list, ko, ko.listHeading);
  await text(main, ko.empty).waitFor();
}

test(
  'order history locale navigation keeps stored amounts, pagination and customer ownership',
  { timeout: 90_000 },
  async (t) => {
    const pages = Object.values(historyLocales).flatMap((labels) => [
      labels.list,
      ...[internationalOrder, domesticOrder].map((order) => orderPath(labels, order)),
    ]);
    await withOrderHistory(
      t,
      async (browser, origin, gateway) => {
        await withSession(
          browser,
          origin,
          gateway.origin,
          CUSTOMER_SESSION,
          (page) => checkOrderHistoryNavigation(page, origin),
          { pages },
        );
        await withSession(
          browser,
          origin,
          gateway.origin,
          OTHER_CUSTOMER_SESSION,
          (page) => checkForeignOrderHistory(page, origin),
          { pages },
        );

        for (const [session, expected] of [
          [CUSTOMER_SESSION, [LIST_API, NEXT_LIST_API, ...orderIds.map(detailApi)]],
          [OTHER_CUSTOMER_SESSION, [LIST_API, detailApi(internationalOrder.orderId)]],
        ]) {
          const reads = gateway.reads.filter(
            ({ authorization }) => authorization === 'Bearer ' + session,
          );
          const primary = reads
            .map(({ path }) => path)
            .filter((path) => path.startsWith(ORDERS_API) && !path.endsWith('/claims'));
          assert.deepEqual([...new Set(primary)].sort(), [...expected].sort());
          assert.ok(reads.every(({ hasCookie }) => !hasCookie));
          t.diagnostic(
            (session === CUSTOMER_SESSION ? 'Owner' : 'Other customer') +
              ': ' +
              reads.length +
              ' authenticated GETs, ' +
              new Set(primary).size +
              ' primary paths',
          );
        }
        assert.deepEqual(gateway.unexpectedOrderReads, []);
        assert.deepEqual(gateway.writes, []);
      },
      { historyNavigation: true },
    );
  },
);

const recoveryCopy = {
  ko: {
    error: '주문 내역을 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.',
    loading: '주문 내역을 불러오는 중입니다.',
    reload: '다시 불러오기',
    shop: '쇼핑하러 가기',
    shopPath: '/shop',
  },
  en: {
    error: 'We couldn’t load your orders. Please try again in a moment.',
    loading: 'Loading your orders.',
    reload: 'Reload',
    shop: 'Start shopping',
    shopPath: '/en/shop',
  },
};

function planOrderListReads(entries) {
  const paths = [];
  return {
    paths,
    read(path, slice) {
      const entry = entries[paths.length];
      paths.push(path);
      if (entry?.path !== path) return 503;
      return typeof entry.reply === 'function' ? entry.reply(slice) : (entry.reply ?? slice);
    },
    assertComplete() {
      assert.deepEqual(
        paths,
        entries.map(({ path }) => path),
      );
    },
  };
}

function holdListReply() {
  const started = Promise.withResolvers();
  const release = Promise.withResolvers();
  return {
    started: started.promise,
    hold() {
      started.resolve();
      return release.promise;
    },
    finish: release.resolve,
  };
}

function assertReadOnlyOrderList(gateway) {
  assert.ok(gateway.reads.length > 0);
  assert.ok(
    gateway.reads.every(
      ({ authorization, hasCookie }) =>
        authorization === 'Bearer ' + CUSTOMER_SESSION && !hasCookie,
    ),
  );
  assert.deepEqual(gateway.unexpectedOrderReads, []);
  assert.deepEqual(gateway.writes, []);
}

test(
  'localized order history distinguishes empty results from repeated first-page failures',
  { timeout: 90_000 },
  async (t) => {
    const locales = Object.values(historyLocales);
    const held = locales.map(() => holdListReply());
    const plan = planOrderListReads(
      held.flatMap(({ hold }) => [
        { path: LIST_API, reply: 503 },
        { path: LIST_API, reply: hold },
        { path: LIST_API, reply: { contents: [], hasNext: false } },
      ]),
    );
    const pages = locales.map((labels) => labels.list);

    await withOrderHistory(
      t,
      async (browser, origin, gateway) => {
        for (const [index, labels] of locales.entries()) {
          const copy = recoveryCopy[labels.lang];
          const waiting = held[index];
          await withSession(
            browser,
            origin,
            gateway.origin,
            CUSTOMER_SESSION,
            async (page) => {
              const main = await openPage(
                page,
                origin + labels.list,
                labels.listHeading,
                labels.lang,
              );
              const failure = main.getByRole('alert').filter({ hasText: copy.error });
              const reload = main.getByRole('button', { name: copy.reload, exact: true });
              await failure.waitFor();
              assert.equal(await text(main, labels.empty).count(), 0);
              assert.equal(plan.paths.length, index * 3 + 1);

              await reload.focus();
              try {
                await reload.press('Enter');
                assert.equal(
                  await reload.count(),
                  1,
                  'Reload must keep the focused control while retrying',
                );
                await waiting.started;
                assert.equal(await reload.getAttribute('aria-disabled'), 'true');
                assert.ok(await reload.evaluate((element) => element === document.activeElement));
                await main.getByRole('status').filter({ hasText: copy.loading }).waitFor();
                assert.equal(await failure.count(), 0);
                assert.equal(await text(main, labels.empty).count(), 0);
                await reload.press('Enter');
                await reload.press('Space');
                assert.equal(plan.paths.length, index * 3 + 2);

                const refused = page.waitForResponse(origin + LIST_API);
                waiting.finish(503);
                assert.equal((await refused).status(), 503);
              } finally {
                waiting.finish(503);
              }
              await reload.and(main.locator('[aria-disabled="false"]')).waitFor();
              assert.ok(await reload.evaluate((element) => element === document.activeElement));
              await failure.waitFor();
              assert.equal(
                await main.getByRole('status').filter({ hasText: copy.loading }).count(),
                0,
              );

              const [emptyReply] = await Promise.all([
                page.waitForResponse(origin + LIST_API),
                reload.press('Enter'),
              ]);
              assert.equal(emptyReply.status(), 200);
              await text(main, labels.empty).waitFor();
              assert.equal(await failure.count(), 0);
              assert.equal(await main.getByRole('listitem').count(), 0);
              assert.equal(
                await main.getByRole('link', { name: copy.shop, exact: true }).getAttribute('href'),
                copy.shopPath,
              );
            },
            { pages },
          );
        }
        plan.assertComplete();
        assertReadOnlyOrderList(gateway);
      },
      { historyNavigation: true, readOrderList: plan.read },
    );
  },
);

test(
  'order history retries the same slice and keeps page numbers isolated across browser navigation',
  { timeout: 90_000 },
  async (t) => {
    const { ko, en } = historyLocales;
    const held = holdListReply();
    const plan = planOrderListReads([
      { path: LIST_API },
      { path: NEXT_LIST_API, reply: 503 },
      { path: NEXT_LIST_API },
      { path: LIST_API },
      { path: NEXT_LIST_API, reply: (slice) => held.hold().then(() => slice) },
      { path: LIST_API },
      { path: LIST_API },
      { path: NEXT_LIST_API, reply: 503 },
      { path: NEXT_LIST_API },
    ]);
    const pages = [ko.list, en.list];

    await withOrderHistory(
      t,
      async (browser, origin, gateway) => {
        await withSession(
          browser,
          origin,
          gateway.origin,
          CUSTOMER_SESSION,
          async (page) => {
            const main = await openPage(page, origin + ko.list, ko.listHeading, ko.lang);
            const rows = () => main.getByRole('listitem').count();
            const more = (labels) => main.getByRole('button', { name: labels.more, exact: true });
            const older = (labels) =>
              main.locator('a[href="' + orderPath(labels, domesticOrder) + '"]');

            async function assertFirstSlice(labels) {
              await assertHistoryLocation(page, origin + labels.list, labels, labels.listHeading);
              await more(labels).waitFor();
              assert.equal(await rows(), 20);
              assert.equal(await older(labels).count(), 0);
              assert.equal(await main.getByRole('alert').count(), 0);
            }

            async function retrySlice(labels) {
              const button = more(labels);
              const [failure] = await Promise.all([
                page.waitForResponse(origin + NEXT_LIST_API),
                button.click(),
              ]);
              assert.equal(failure.status(), 503);
              await main
                .getByRole('alert')
                .filter({ hasText: recoveryCopy[labels.lang].error })
                .waitFor();
              assert.equal(await rows(), 20);
              assert.equal(await older(labels).count(), 0);
              const [recovered] = await Promise.all([
                page.waitForResponse(origin + NEXT_LIST_API),
                button.click(),
              ]);
              assert.equal(recovered.status(), 200);
              await older(labels).waitFor();
              await button.waitFor({ state: 'hidden' });
              assert.equal(await rows(), 21);
              assert.equal(await main.getByRole('alert').count(), 0);
            }

            await assertFirstSlice(ko);
            await retrySlice(ko);
            await switchHistoryLanguage(page, origin, ko, en, en.list);
            await assertFirstSlice(en);

            try {
              await more(en).click();
              await held.started;
              await page.goBack();
              await assertFirstSlice(ko);
            } finally {
              held.finish();
            }
            assert.equal(await older(ko).count(), 0);
            await page.goForward();
            await assertFirstSlice(en);
            await retrySlice(en);
          },
          { pages },
        );
        plan.assertComplete();
        assertReadOnlyOrderList(gateway);
      },
      { historyNavigation: true, readOrderList: plan.read },
    );
  },
);

test(
  'payment return and order sign-in keep their locale and stored amount',
  { timeout: 90_000 },
  async (t) => {
    await withOrderHistory(
      t,
      async (browser, origin, gateway) => {
        await withSession(
          browser,
          origin,
          gateway.origin,
          null,
          (page) =>
            checkPaymentReturn(page, origin, {
              locale: 'en',
              prefix: '/en',
              done: 'Payment complete',
              details: 'Order details',
              amount: 'Amount',
              total: '₩13,000',
              payment: 'Payment',
              sum: 'Total',
            }),
          { pages: ['/en' + PAYMENT_RETURN, '/en/login'], posts: [CONFIRM_API, LOGIN_API] },
        );
        await withSession(
          browser,
          origin,
          gateway.origin,
          CUSTOMER_SESSION,
          (page) =>
            checkPaymentReturn(page, origin, {
              locale: 'ko',
              prefix: '',
              done: '결제가 완료되었습니다',
              details: '주문 상세',
              amount: '결제 금액',
              total: '13,000원',
              payment: '결제 금액',
              sum: '총 결제 금액',
            }),
          {
            pages: [PAYMENT_RETURN, '/mypage/orders/' + domesticOrder.orderId],
            posts: [CONFIRM_API],
          },
        );
        await withSession(
          browser,
          origin,
          gateway.origin,
          EXPIRED_SESSION,
          (page) => checkExpiredUsdOrder(page, origin),
          { pages: ['/en/login'], posts: [LOGIN_API] },
        );

        assert.deepEqual(
          gateway.writes.map(({ path }) => path),
          [LOGIN_API, CONFIRM_API, CONFIRM_API, LOGIN_API],
        );
        assert.ok(gateway.writes.every(({ method, hasCookie }) => method === 'POST' && !hasCookie));
        assert.deepEqual(
          gateway.reads
            .filter(({ path }) => path === detailApi(internationalOrder.orderId))
            .map(({ authorization }) => authorization),
          [EXPIRED_SESSION, CUSTOMER_SESSION].map((session) => 'Bearer ' + session),
        );
      },
      { allowReturn: true },
    );
  },
);

test(
  'delayed payment recovery opens the order without repeating the approval',
  { timeout: 120_000 },
  async (t) => {
    const paymentPolls = recoveryLocales.flatMap(() => [
      ...delayedPaymentStatuses,
      ...delayedPaymentStatuses,
      401,
    ]);
    await withOrderHistory(
      t,
      async (browser, origin, gateway) => {
        for (const labels of recoveryLocales) {
          const pages = [
            labels.prefix + PAYMENT_RETURN,
            labels.prefix + '/login',
            labels.prefix + '/mypage/orders/' + domesticOrder.orderId,
            PAYMENT_STATUS_API,
          ];
          for (const needsSignIn of [false, true]) {
            await withSession(
              browser,
              origin,
              gateway.origin,
              CUSTOMER_SESSION,
              (page) => checkPendingRecovery(page, origin, labels, needsSignIn),
              { pages, posts: [CONFIRM_API, LOGIN_API] },
            );
          }
        }
        assert.deepEqual(
          gateway.writes.map(({ path }) => path),
          recoveryLocales.flatMap(() => [CONFIRM_API, CONFIRM_API, LOGIN_API]),
        );
        assert.ok(gateway.writes.every(({ method, hasCookie }) => method === 'POST' && !hasCookie));
        const polls = gateway.reads.filter(({ path }) => path === PAYMENT_STATUS_API);
        assert.equal(polls.length, paymentPolls.length);
        assert.ok(
          polls.every(
            ({ authorization, hasCookie }) =>
              authorization === 'Bearer ' + CUSTOMER_SESSION && !hasCookie,
          ),
        );
      },
      { allowReturn: true, paymentPolls },
    );
  },
);

test(
  'long pending payment retains keyboard recovery until the stored result changes',
  { timeout: 120_000 },
  async (t) => {
    const held = recoveryLocales.map(() => ({
      started: Promise.withResolvers(),
      outcome: Promise.withResolvers(),
    }));
    const terminalStates = ['DONE', 'FAILED'];
    const paymentPolls = held.flatMap(({ started, outcome }, index) => [
      ...delayedPaymentStatuses,
      () => {
        started.resolve();
        return outcome.promise;
      },
      'UNKNOWN',
      terminalStates[index],
    ]);
    const terminalMessages = {
      DONE: 'Payment complete',
      FAILED: '결제가 승인되지 않았습니다. 다시 결제해 주세요.',
    };

    await withOrderHistory(
      t,
      async (browser, origin, gateway) => {
        const statusReads = () => gateway.reads.filter(({ path }) => path === PAYMENT_STATUS_API);
        for (const [index, labels] of recoveryLocales.entries()) {
          const pages = [labels.prefix + PAYMENT_RETURN, PAYMENT_STATUS_API];
          await withSession(
            browser,
            origin,
            gateway.origin,
            CUSTOMER_SESSION,
            async (page) => {
              const before = statusReads().length;
              const initialReads = before + delayedPaymentStatuses.length;
              const terminal = terminalStates[index];
              const firstManual = held[index];
              await page.clock.install();
              await page.goto(origin + labels.prefix + paymentCallbackPath());
              const main = page.getByRole('main');
              await text(main, labels.pending).waitFor();
              for (const status of delayedPaymentStatuses) {
                const response = await pollPayment(page, origin);
                assert.equal((await response.json()).dataBody.status.code, status);
              }

              const check = main.getByRole('button', { name: labels.checkAgain, exact: true });
              const order = main.getByRole('link', { name: labels.details, exact: true });
              const longWarning = main.getByRole('alert').filter({ hasText: labels.exhausted });
              const recoveryPath = labels.prefix + '/mypage/orders/' + domesticOrder.orderId;
              await check.focus();
              await check.press('Enter');
              try {
                assert.equal(
                  await check.count(),
                  1,
                  'manual lookup must retain its focused control',
                );
                assert.equal(await check.getAttribute('aria-disabled'), 'true');
                assert.ok(await check.evaluate((button) => button === document.activeElement));
                assert.equal(await order.getAttribute('href'), recoveryPath);
                await longWarning.waitFor();
                await text(main.getByRole('status'), labels.pending).waitFor();
                const observed = page.waitForResponse(origin + PAYMENT_STATUS_API);
                await Promise.all([firstManual.started.promise, page.clock.fastForward(22_000)]);
                await check.press('Enter');
                await check.press('Space');
                await page.clock.fastForward(60_000);
                assert.equal(statusReads().length, initialReads + 1);
                assert.ok(await check.evaluate((button) => button === document.activeElement));

                firstManual.outcome.resolve(503);
                assert.equal((await observed).status(), 503);
                const pending = await pollPayment(page, origin);
                assert.equal((await pending.json()).dataBody.status.code, 'UNKNOWN');
                assert.equal(await order.getAttribute('href'), recoveryPath);
                assert.equal(await check.getAttribute('aria-disabled'), 'true');

                if (terminal === 'FAILED') {
                  await page.getByRole('button', { name: '전체 메뉴 열기', exact: true }).focus();
                }
                const settled = await pollPayment(page, origin);
                assert.equal((await settled.json()).dataBody.status.code, terminal);
              } finally {
                firstManual.outcome.resolve(503);
              }

              const outcome = text(main, terminalMessages[terminal]);
              await outcome.waitFor();
              assert.equal(await check.count(), 0);
              assert.equal(await longWarning.count(), 0);
              if (terminal === 'DONE') {
                await outcome.and(page.locator(':focus')).waitFor();
                assert.equal(await order.getAttribute('href'), recoveryPath);
                assert.equal(await main.getByRole('link', { name: labels.payAgain }).count(), 0);
              } else {
                const payAgain = main.getByRole('link', { name: labels.payAgain, exact: true });
                assert.equal(
                  await payAgain.getAttribute('href'),
                  labels.prefix + '/checkout/payment?orderId=' + domesticOrder.orderId,
                );
                assert.equal(await order.count(), 0);
              }
              await page.clock.fastForward(60_000);
              if (terminal === 'FAILED') {
                assert.equal(
                  await page.locator(':focus').getAttribute('aria-label'),
                  '전체 메뉴 열기',
                );
              }
              assert.equal(statusReads().length, initialReads + 3);
            },
            { pages, posts: [CONFIRM_API] },
          );
        }
        assert.deepEqual(
          gateway.writes.map(({ method, path }) => [method, path]),
          recoveryLocales.map(() => ['POST', CONFIRM_API]),
        );
        assert.equal(statusReads().length, paymentPolls.length);
      },
      { allowReturn: true, paymentPolls },
    );
  },
);
