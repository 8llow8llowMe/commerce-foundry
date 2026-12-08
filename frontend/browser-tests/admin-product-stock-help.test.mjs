// frontend/에서 의존성을 설치한 뒤 NODE_PATH에 playwright-core를 지정해 실행한다.
// CHROMIUM_PATH=/usr/bin/chromium node --test browser-tests/admin-product-stock-help.test.mjs
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { resolve } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { adminProduct } from '../apps/admin/src/lib/product/test-fixtures.ts';

const require = createRequire(resolve(import.meta.dirname, '../apps/admin/package.json'));
const { chromium } = require('playwright-core');
const host = '127.0.0.1';
const product = adminProduct({ images: [] });
const baseProduct = adminProduct({
  productId: '104',
  name: '합성 기본 상품',
  visible: true,
  optionGroups: [],
  skus: [{ ...product.skus[0], optionValueIds: [] }],
  images: [],
});
const products = [product, baseProduct];
const api = '/api/v1/admin';
const onboarding = api + '/onboarding/me';
const onboardingProduct = onboarding + '/tours/product-new';

async function startApp(t, gatewayUrl) {
  const child = spawn(
    process.execPath,
    [require.resolve('next/dist/bin/next'), 'dev', '-H', host, '-p', '0'],
    {
      cwd: resolve(import.meta.dirname, '../apps/admin'),
      env: {
        ...process.env,
        GATEWAY_URL: gatewayUrl,
        STOREFRONT_ORIGIN: 'https://storefront.example.test',
        NEXT_TELEMETRY_DISABLED: '1',
        FORCE_COLOR: '0',
      },
      stdio: ['ignore', 'pipe', 'pipe'],
    },
  );
  const ready = Promise.withResolvers();
  const closed = once(child, 'exit');
  let logs = '';
  closed.then(() => ready.reject(new Error(logs)), ready.reject);
  t.after(async () => {
    if (child.exitCode === null && child.signalCode === null) child.kill('SIGTERM');
    await closed;
  });
  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', (chunk) => {
      logs = (logs + chunk).slice(-8_000);
      const origin = /Local:\s+(http:\/\/127\.0\.0\.1:\d+)/.exec(logs)?.[1];
      if (origin && logs.includes('Ready in')) ready.resolve(origin);
    });
  }
  return Promise.race([
    ready.promise,
    delay(30_000, null, { ref: false }).then(() => assert.fail(logs)),
  ]);
}

async function checkGuide(page, title, snippets) {
  const summary = page.locator('summary').filter({ hasText: title });
  const details = summary.locator('..');
  assert.equal(await details.getAttribute('open'), null);
  await summary.press('Enter');
  for (const snippet of snippets) await details.getByText(snippet).waitFor();
  assert.equal(await details.locator('button, input, a').count(), 0);
  assert.equal(await summary.evaluate((element) => document.activeElement === element), true);
  await summary.press('Enter');
  assert.equal(await details.getAttribute('open'), null);
}

test('상품·카테고리·재고 안내의 실제 화면과 쓰기 미실행', { timeout: 120_000 }, async (t) => {
  const gatewayWrites = [];
  const progressWrites = [];
  let productGuideStatus = 'COMPLETED';
  const gateway = createServer(async (request, response) => {
    const path = new URL(request.url, 'http://localhost').pathname;
    let body;
    if (path === onboardingProduct && request.method === 'PATCH') {
      let json = '';
      for await (const chunk of request) json += chunk;
      const update = JSON.parse(json);
      productGuideStatus = update.status;
      progressWrites.push(update);
      response.writeHead(200, { 'content-type': 'application/json' });
      response.end(JSON.stringify({ dataHeader: { success: true }, dataBody: null }));
      return;
    }
    if (request.method !== 'GET') gatewayWrites.push([request.method, path]);
    else if (path === api + '/categories') body = { categories: [] };
    else if (path.startsWith(api + '/products/')) {
      body = products.find(({ productId }) => path === api + '/products/' + productId);
    } else if (path === api + '/stocks') {
      const ids = new URL(request.url, 'http://localhost').searchParams.get('skuIds').split(',');
      body = {
        stocks: ids.map((skuId) => ({
          skuId,
          stockManaged: skuId !== '402',
          availableQuantity: skuId === '401' ? 3 : 0,
          reservedQuantity: skuId === '401' ? 1 : 0,
          updatedAt: null,
        })),
      };
    } else if (path === onboarding) {
      body = {
        tours: [
          { guideKey: 'console', guideVersion: 1, status: { code: 'COMPLETED' } },
          { guideKey: 'product-new', guideVersion: 2, status: { code: productGuideStatus } },
        ],
        tasks: [
          {
            taskKey: 'PRODUCT_REGISTERED',
            storeStatus: { code: 'NOT_READY' },
            myStatus: { code: 'NOT_COMPLETED' },
          },
        ],
      };
    } else if (path === api + '/notifications') body = { contents: [], totalPages: 0 };
    else if (path === api + '/notifications/unread-count') body = { unreadCount: 0 };

    const status = body ? 200 : request.method === 'GET' ? 404 : 405;
    response.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
    response.end(
      JSON.stringify({
        dataHeader: { success: status === 200, resultCode: status === 404 ? 'COMMON_001' : null },
        dataBody: body ?? null,
      }),
    );
  });
  gateway.listen(0, host);
  await once(gateway, 'listening');
  t.after(() => {
    gateway.closeAllConnections();
    gateway.close();
  });
  const origin = await startApp(t, `http://${host}:${gateway.address().port}`);
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
  });
  t.after(() => browser.close());
  const blocked = [];

  async function operator(subtest, role, run) {
    const context = await browser.newContext({
      viewport: { width: 390, height: 800 },
      reducedMotion: 'reduce',
      serviceWorkers: 'block',
    });
    subtest.after(() => context.close());
    await context.route(/^https?:\/\//, (route) => {
      const { origin: target, pathname } = new URL(route.request().url());
      const method = route.request().method();
      if (
        target === origin &&
        (['GET', 'HEAD'].includes(method) ||
          (role === 'OWNER' && pathname === onboardingProduct && method === 'PATCH'))
      )
        return route.continue();
      blocked.push([method, target, pathname]);
      return route.abort();
    });
    const claim = Buffer.from(JSON.stringify({ sub: '42', role })).toString('base64url');
    await context.addCookies([
      { name: 'cf_admin_at', value: `e30.${claim}.synthetic`, url: origin, httpOnly: true },
    ]);
    // Other routes use their existing local acknowledgement; product-new is stored by the fixture.
    await context.addInitScript(() => {
      localStorage.setItem(
        'cf_admin_tour_seen',
        JSON.stringify(['product-detail-v1', 'stock-detail-v1']),
      );
    });
    const page = await context.newPage();
    page.setDefaultTimeout(15_000);
    await run(page);
  }

  await t.test('상품 등록 가이드와 기존 여섯 단계에서 상품·이미지를 쓰지 않는다', (subtest) =>
    operator(subtest, 'OWNER', async (page) => {
      await page.goto(origin + '/products/new');
      await page.getByRole('heading', { name: '옵션 조합(SKU) 1개' }).waitFor();
      await checkGuide(page, '상품 등록 가이드', [
        /필수인 대표 카테고리를 선택/,
        /KRW 또는 USD/,
        /기본 SKU 하나/,
        /SKU별 재고를 봅니다/,
      ]);

      assert.deepEqual(progressWrites, []);
      const help = page.getByRole('button', { name: '도움말', exact: true });
      await help.press('Enter');
      const panel = page.getByRole('region', { name: '도움말' });
      const start = panel.getByRole('button', { name: /^이 화면 안내 (시작|다시 보기)$/ });
      await start.press('Enter');
      const popover = page.locator('.driver-popover');
      const expected = [
        ['기본 정보', 'product-basic'],
        ['이미지', 'product-images'],
        ['통화 · 가격', 'product-price'],
        ['옵션', 'product-options'],
        ['옵션 조합(SKU)', 'product-skus'],
        ['등록', 'product-submit'],
      ];
      for (const [index, [step, target]] of expected.entries()) {
        if (index > 0) {
          await popover.getByRole('button', { name: '다음', exact: true }).press('Enter');
        }
        const dialog = page.getByRole('dialog', { name: step, exact: true });
        await dialog.waitFor();
        assert.equal(
          await page.locator('.driver-active-element').getAttribute('data-tour'),
          target,
        );
        await dialog.evaluate(
          () =>
            new Promise((done) => {
              requestAnimationFrame(() => requestAnimationFrame(done));
            }),
        );
      }
      await popover.getByText(/이 안내를 끝까지 보는 것만으로는 완료되지 않습니다/).waitFor();
      const completed = page.waitForResponse(
        (response) =>
          response.url() === origin + onboardingProduct &&
          response.request().method() === 'PATCH' &&
          response.request().postDataJSON()?.status === 'COMPLETED',
      );
      await popover.getByRole('button', { name: '마치기', exact: true }).press('Enter');
      assert.equal((await completed).status(), 200);
      assert.deepEqual(progressWrites.at(-1), {
        guideVersion: 2,
        status: 'COMPLETED',
        currentStep: 5,
      });
      const state = await (await page.request.get(origin + onboarding)).json();
      assert.equal(state.dataBody.tasks[0].myStatus.code, 'NOT_COMPLETED');
      await popover.waitFor({ state: 'detached' });
      assert.equal(await help.evaluate((element) => document.activeElement === element), true);
      assert.equal(new URL(page.url()).pathname, '/products/new');
    }),
  );

  await t.test('숨김 상품과 재고, 카테고리 빈 목록의 업무 경로를 확인한다', (subtest) =>
    operator(subtest, 'MANAGER', async (page) => {
      await page.goto(origin + '/products/' + product.productId);
      await page.getByRole('heading', { name: product.name, exact: true }).waitFor();
      await checkGuide(page, '상품 상세 확인 가이드', [
        /판매 상태와 노출을 각각 확인/,
        /옵션 · SKU 수정/,
        /메뉴마다 필요한 권한/,
      ]);
      assert.equal(await page.getByRole('link', { name: /고객 화면에서 보기/ }).count(), 0);
      await page.getByRole('link', { name: '재고 →', exact: true }).click();
      await page.waitForURL('**/stocks/' + product.productId);
      await checkGuide(page, '재고 확인 가이드', [
        /결제 대기 선점분이 이미 빠져/,
        /재고 관리 권한이 있으면/,
        /품절 임박 SKU/,
      ]);
      assert.equal(await page.getByRole('row', { name: /쪽빛.*3.*1/ }).count(), 1);
      const unlimited = page.getByRole('row').filter({ hasText: '무제한' });
      assert.equal(await unlimited.getByRole('cell', { name: '—', exact: true }).count(), 1);

      await page.goto(origin + '/products/' + baseProduct.productId);
      assert.equal(
        await page.getByRole('link', { name: '고객 화면에서 보기 (새 탭)' }).getAttribute('href'),
        'https://storefront.example.test/products/' + baseProduct.productId,
      );
      await page.goto(origin + '/stocks/' + baseProduct.productId);
      await page.getByRole('cell', { name: '기본', exact: true }).waitFor();
      await checkGuide(page, '재고 확인 가이드', [/옵션 조합별 판매 상태/]);

      await page.goto(origin + '/categories');
      await page.getByText(/아직 카테고리가 없습니다/).waitFor();
      await checkGuide(page, '카테고리 업무 가이드', [/최상위 추가/, /함께 진열할 카테고리/]);
    }),
  );

  await t.test('재고 조회 권한이 없는 역할에는 재고 안내와 업무 화면이 없다', (subtest) =>
    operator(subtest, 'STAFF', async (page) => {
      await page.goto(origin + '/stocks/' + product.productId);
      await page.getByText('이 기능을 사용할 권한이 없습니다.', { exact: true }).waitFor();
      assert.equal(await page.getByText('재고 확인 가이드', { exact: true }).count(), 0);
      assert.equal(await page.getByRole('table').count(), 0);
    }),
  );
  assert.deepEqual(blocked, []);
  assert.deepEqual(gatewayWrites, []);
});
