// From frontend/ with dependencies installed and external Playwright Core available:
// NODE_PATH=/path/to/node_modules CHROMIUM_PATH=/usr/bin/chromium node --test browser-tests/restock-subscription-lifecycle.test.mjs
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createRequire } from 'node:module';
import { resolve } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { test } from 'node:test';
import {
  CUSTOMER,
  EXPIRED,
  LOGIN_API,
  LOGIN_INPUT,
  OPERATOR,
  OTHER_API,
  OTHER_SKU,
  PRODUCT_PATH,
  RESTOCK_API,
  TARGET_API,
  TARGET_SKU,
  startRestockGateway,
} from './fixtures/restock-subscription-gateway.mjs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const nextBin = require.resolve('next/dist/bin/next');
const labels = {
  ko: {
    prefix: '',
    title: '재입고 알림',
    guest: '로그인하고 재입고 알림 신청',
    login: '로그인',
    email: '이메일',
    password: '비밀번호',
    option: '크림',
    other: '검정',
    small: '소형',
    large: '대형',
    saving: '처리 중…',
    subscribe: '알림 신청',
    cancel: '알림 해제',
    active: '재입고 알림을 신청했습니다.',
    cancelled: '재입고 알림을 해제했습니다.',
    readError: '재입고 알림 신청을 불러오지 못했습니다.',
    retry: '신청 상태 다시 불러오기',
    cancelError: '알림을 해제하지 못했습니다. 다시 시도해 주세요.',
    unlisted: '판매 목록에서 내려간 옵션',
    unavailable: '이 옵션은 현재 알림을 신청할 수 없습니다.',
  },
  en: {
    prefix: '/en',
    title: 'Restock alerts',
    guest: 'Sign in for a restock alert',
    login: 'Sign in',
    email: 'Email',
    password: 'Password',
    option: 'Cream',
    other: 'Black',
    small: 'Small',
    large: 'Large',
    saving: 'Saving…',
    subscribe: 'Notify me',
    cancel: 'Cancel alert',
    active: 'Your restock alert is active.',
    cancelled: 'Your restock alert was cancelled.',
    readError: 'We could not load your restock alerts.',
    retry: 'Reload restock alerts',
    cancelError: 'We could not cancel this alert. Please try again.',
    unlisted: 'Unlisted option',
    unavailable: 'This option is unavailable for restock alerts.',
  },
};

function startStorefront(gatewayOrigin) {
  const child = spawn(process.execPath, [nextBin, 'dev', '-H', 'localhost', '-p', '0'], {
    cwd: resolve(import.meta.dirname, '../apps/storefront'),
    env: {
      PATH: process.env.PATH,
      NODE_ENV: 'development',
      NODE_OPTIONS: '--dns-result-order=ipv4first',
      GATEWAY_URL: gatewayOrigin,
      LOCALE_HOSTS: '',
      NEXT_PUBLIC_SITE_URL: 'https://restock-fixture.test',
      NEXT_TELEMETRY_DISABLED: '1',
      FORCE_COLOR: '0',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  const ready = Promise.withResolvers();
  let logs = '';
  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', (chunk) => {
      logs = (logs + chunk).slice(-10_000);
      const origin = logs.match(/Local:\s+(http:\/\/localhost:\d+)/)?.[1];
      if (origin && /Ready in/.test(logs)) ready.resolve(origin);
    });
  }
  const closed = new Promise((done) =>
    child.once('close', (code, signal) => {
      ready.reject(new Error('Next exited: ' + (code ?? signal)));
      done();
    }),
  );
  child.once('error', ready.reject);
  return {
    logs: () => logs,
    origin: () =>
      Promise.race([
        ready.promise,
        delay(30_000, null, { ref: false }).then(() =>
          assert.fail('Storefront did not become ready'),
        ),
      ]),
    async close() {
      child.kill('SIGTERM');
      await Promise.race([closed, delay(5_000, null, { ref: false })]);
      if (child.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
      await closed;
    },
  };
}

async function expectRequest(page, origin, method, path, status, action) {
  const [response] = await Promise.all([
    page.waitForResponse(
      (response) => response.url() === origin + path && response.request().method() === method,
    ),
    action(),
  ]);
  assert.equal(response.status(), status, method + ' ' + path);
  assert.equal(await response.request().headerValue('authorization'), null);
  if (method === 'PUT' || method === 'DELETE') assert.equal(response.request().postData(), null);
  return response;
}

async function expectRestockLifecycle(page, origin, gateway, locale) {
  const copy = labels[locale];
  const detail = origin + copy.prefix + PRODUCT_PATH;
  const resume = PRODUCT_PATH + '#restock-alerts';
  const section = page.getByRole('region', { name: copy.title, exact: true });
  const option = section.getByRole('listitem').filter({
    has: page.getByText(copy.option, { exact: true }),
  });
  const action = (name) => option.getByRole('button', { name, exact: true });
  const enter = () => page.goto(detail);
  const get = (trigger) => expectRequest(page, origin, 'GET', RESTOCK_API, 200, trigger);
  await enter();
  assert.equal(await page.locator('html').getAttribute('lang'), locale);
  const link = section.getByRole('link', { name: copy.guest, exact: true });
  await link.waitFor();
  assert.equal(gateway.calls.length, 0);
  assert.equal(
    await link.getAttribute('href'),
    copy.prefix + '/login?next=' + encodeURIComponent(resume),
  );
  await link.click();
  const main = page.getByRole('main');
  await main.getByLabel(copy.email, { exact: true }).fill(LOGIN_INPUT.email);
  await main.getByLabel(copy.password, { exact: true }).fill(LOGIN_INPUT.password);
  gateway.failReads(true);
  const login = await expectRequest(page, origin, 'POST', LOGIN_API, 200, async () => {
    await Promise.all([
      page.waitForURL(detail + '#restock-alerts'),
      main.getByRole('button', { name: copy.login, exact: true }).click(),
    ]);
  });
  assert.equal((await login.json()).dataBody, null);
  const access = (await page.context().cookies(origin)).find(({ name }) => name === 'cf_at');
  assert.equal(access?.httpOnly, true);
  assert.equal(access?.value, CUSTOMER);
  await section.getByRole('alert').getByText(copy.readError, { exact: true }).waitFor();
  assert.equal(await action(copy.subscribe).count(), 0);
  gateway.failReads(false);
  const firstRead = await get(() => section.getByRole('button', { name: copy.retry }).click());
  assert.deepEqual((await firstRead.json()).dataBody.subscriptions, []);
  assert.equal(await section.getByText(copy.other, { exact: true }).count(), 0);

  await expectRequest(page, origin, 'PUT', TARGET_API, 200, () => action(copy.subscribe).click());
  await section.getByRole('status').getByText(copy.active, { exact: true }).waitFor();
  gateway.setAvailable(true);
  const restored = await get(() => page.reload());
  assert.equal((await restored.json()).dataBody.subscriptions.length, 1);
  await action(copy.cancel).waitFor();
  assert.equal(await action(copy.subscribe).count(), 0);

  let cancelAction = action(copy.cancel);
  if (locale === 'ko') {
    gateway.retireOption(true);
    await get(() => page.reload());
    const unlisted = section.getByRole('listitem').filter({
      has: page.getByText(copy.unlisted + ' (' + TARGET_SKU + ')', { exact: true }),
    });
    cancelAction = unlisted.getByRole('button', { name: copy.cancel, exact: true });
    await cancelAction.waitFor();
  }

  gateway.failDeletes(true);
  await expectRequest(page, origin, 'DELETE', TARGET_API, 503, () => cancelAction.click());
  await section.getByRole('alert').getByText(copy.cancelError, { exact: true }).waitFor();
  await cancelAction.waitFor();
  gateway.failDeletes(false);
  const cancelled = await expectRequest(page, origin, 'DELETE', TARGET_API, 200, () =>
    cancelAction.click(),
  );
  assert.equal((await cancelled.json()).dataBody, null);
  await section.getByRole('status').getByText(copy.cancelled, { exact: true }).waitFor();

  const heading = section.getByRole('heading', { name: copy.title });
  await heading.and(page.locator(':focus')).waitFor();
  await page.goto(origin + copy.prefix + '/login');
  const revisit = await get(enter);
  assert.deepEqual((await revisit.json()).dataBody.subscriptions, []);
  await section.waitFor({ state: 'hidden' });

  gateway.retireOption(false);
  gateway.setAvailable(false);
  await get(() => page.reload());
  gateway.setAvailable(true);
  await expectRequest(page, origin, 'PUT', TARGET_API, 409, () => action(copy.subscribe).click());
  await section.getByRole('alert').getByText(copy.unavailable, { exact: true }).waitFor();
  assert.equal(await action(copy.cancel).count(), 0);
  gateway.setAvailable(false);
  await get(() => page.reload());
  await expectRequest(page, origin, 'PUT', TARGET_API, 200, () => action(copy.subscribe).click());
  await action(copy.cancel).waitFor();
  assert.ok(gateway.calls.every(({ customer }) => customer));
  assert.deepEqual(
    gateway.calls
      .filter(({ method }) => method !== 'GET')
      .map(({ method, status }) => [method, status]),
    [
      ['PUT', 200],
      ['DELETE', 503],
      ['DELETE', 200],
      ['PUT', 409],
      ['PUT', 200],
    ],
  );
}

async function expectVariantIsolation(page, origin, gateway, locale) {
  const copy = labels[locale];
  await page
    .context()
    .addCookies([{ name: 'cf_at', url: origin, value: CUSTOMER, httpOnly: true }]);
  const section = page.getByRole('region', { name: copy.title, exact: true });
  const row = (color) =>
    section.getByRole('listitem').filter({
      has: page.getByText(color + ' / ' + copy.small, { exact: true }),
    });
  const cream = row(copy.option);
  const black = row(copy.other);
  async function selectOption(name) {
    const option = page.getByRole('radio', { name, exact: true });
    await option.press('Space');
    assert.ok(await option.isChecked(), name);
  }
  // 같은 색상에서 대형은 구매 가능하고 소형은 품절이므로 각 UI의 실제 조작 경계를 함께 검증한다.
  const initialRead = gateway.holdResponse('GET', RESTOCK_API);
  const read = await expectRequest(page, origin, 'GET', RESTOCK_API, 200, async () => {
    try {
      const navigation = page.goto(origin + copy.prefix + PRODUCT_PATH);
      const [, status] = await Promise.all([navigation, initialRead.waitForArrival()]);
      assert.equal(status, 200);
      await selectOption(copy.large);
      await selectOption(copy.other);
      await selectOption(copy.option);
      assert.equal(await section.getByRole('listitem').count(), 0);
    } finally {
      initialRead.release();
    }
  });
  assert.deepEqual(
    (await read.json()).dataBody.subscriptions.map(({ skuId }) => skuId),
    [OTHER_SKU],
  );
  await cream.getByRole('button', { name: copy.subscribe, exact: true }).waitFor();
  const blackCancel = black.getByRole('button', { name: copy.cancel, exact: true });
  await blackCancel.waitFor();

  await selectOption(copy.other);
  const pendingPut = gateway.holdResponse('PUT', TARGET_API);
  const put = await expectRequest(page, origin, 'PUT', TARGET_API, 200, async () => {
    try {
      await cream.getByRole('button', { name: copy.subscribe, exact: true }).click();
      assert.equal(await pendingPut.waitForArrival(), 200);
      await selectOption(copy.option);
      await selectOption(copy.other);
      await cream.getByRole('button', { name: copy.saving, exact: true }).waitFor();
      assert.ok(await blackCancel.isDisabled());
    } finally {
      pendingPut.release();
    }
  });
  assert.equal((await put.json()).dataBody.skuId, TARGET_SKU);
  const creamCancel = cream.getByRole('button', { name: copy.cancel, exact: true });
  await creamCancel.waitFor();
  assert.ok(await blackCancel.isEnabled());
  assert.ok(await page.getByRole('radio', { name: copy.other, exact: true }).isChecked());
  assert.ok(await page.getByRole('radio', { name: copy.large, exact: true }).isChecked());

  await expectRequest(page, origin, 'DELETE', OTHER_API, 200, () => blackCancel.click());
  await black.getByRole('button', { name: copy.subscribe, exact: true }).waitFor();
  assert.ok(await creamCancel.isEnabled());
  assert.deepEqual(
    gateway.calls.map(({ method, url, status, customer }) => [method, url, status, customer]),
    [
      ['GET', RESTOCK_API, 200, true],
      ['PUT', TARGET_API, 200, true],
      ['DELETE', OTHER_API, 200, true],
    ],
  );
}

test(
  'Customer restock subscription lifecycle on the localized product page',
  { timeout: 150_000 },
  async (t) => {
    const gateway = await startRestockGateway();
    const store = startStorefront(gateway.origin);
    let browser;
    t.after(async () => {
      try {
        await browser?.close();
      } finally {
        try {
          await store.close();
        } finally {
          await gateway.close();
        }
      }
    });

    try {
      const origin = await store.origin();
      browser = await chromium.launch({
        executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
        args: [
          '--no-proxy-server',
          '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE localhost, EXCLUDE 127.0.0.1',
        ],
      });
      async function withPage(exercise) {
        const context = await browser.newContext({ serviceWorkers: 'block' });
        const unexpected = [];
        await context.route(/^https?:\/\//, (route) => {
          const request = route.request();
          const url = new URL(request.url());
          const method = request.method();
          if (
            url.origin === origin &&
            (method === 'GET' ||
              method === 'HEAD' ||
              (url.pathname === LOGIN_API && method === 'POST') ||
              ([TARGET_API, OTHER_API].includes(url.pathname) &&
                ['PUT', 'DELETE'].includes(method)))
          ) {
            return route.continue();
          }
          unexpected.push(method + ' ' + url.origin + url.pathname);
          return route.abort();
        });
        try {
          const page = await context.newPage();
          page.setDefaultTimeout(15_000);
          await exercise(page);
          assert.deepEqual(unexpected, []);
        } finally {
          await context.close();
        }
      }
      for (const locale of ['ko', 'en']) {
        await t.test(locale + ' sign in, subscribe, restore, cancel and revisit', async () => {
          gateway.reset();
          await withPage((page) => expectRestockLifecycle(page, origin, gateway, locale));
        });
      }
      for (const locale of ['ko', 'en']) {
        await t.test(locale + ' delayed responses stay with their restock SKU', async () => {
          gateway.reset();
          gateway.useTwoRestockOptions();
          await withPage((page) => expectVariantIsolation(page, origin, gateway, locale));
        });
      }
      await t.test('403 and expired sessions never become an empty customer list', async () => {
        gateway.reset();
        gateway.setAvailable(true);
        for (const [token, status] of [
          [OPERATOR, 403],
          [EXPIRED, 401],
        ]) {
          await withPage(async (page) => {
            await page
              .context()
              .addCookies([{ name: 'cf_at', url: origin, value: token, httpOnly: true }]);
            await expectRequest(page, origin, 'GET', RESTOCK_API, status, () =>
              page.goto(origin + '/en' + PRODUCT_PATH),
            );
            const section = page.getByRole('region', { name: labels.en.title });
            if (status === 403) {
              await section
                .getByRole('alert')
                .getByText('Restock alerts are available to customer accounts.')
                .waitFor();
            } else {
              await section
                .getByRole('link', { name: 'Sign in again to check your alerts' })
                .waitFor();
            }
            assert.equal(
              await section.getByRole('button', { name: labels.en.subscribe }).count(),
              0,
            );
          });
        }
        assert.ok(gateway.calls.every(({ method, customer }) => method === 'GET' && !customer));
      });
    } catch (error) {
      t.diagnostic(store.logs());
      throw error;
    }
  },
);
