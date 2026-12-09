// frontend/에서 의존성을 설치한 뒤 NODE_PATH에 playwright-core를 지정해 실행한다.
// CHROMIUM_PATH=/usr/bin/chromium node --test browser-tests/admin-stock-cost-size-chart-context-help.test.mjs
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { resolve } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import {
  CALCULATED_AT,
  PAGE_PATH,
  SETTING_TARGET,
  setting,
  snapshot,
} from '../apps/admin/src/components/stock/reorder-suggestions-browser-gateway.mjs';
import { adminProduct } from '../apps/admin/src/lib/product/test-fixtures.ts';
import { packagingItem } from '../apps/admin/src/lib/sku-cost/test-fixtures.ts';

const require = createRequire(resolve(import.meta.dirname, '../apps/admin/package.json'));
const { chromium } = require('playwright-core');
const host = '127.0.0.1';
const api = '/api/v1/admin';
const product = adminProduct({ images: [] });
const productPath = '/products/' + product.productId;
const skuId = product.skus[0].skuId;
const costPath = '/skus/' + skuId + '/costs';
const template = {
  templateId: '5',
  name: '합성 상의 치수',
  baseUnit: { code: 'CM', name: '센티미터(cm)', description: 'cm' },
  columns: [{ columnId: '8', name: '총장', description: null, displayOrder: 0 }],
};

function list(contents = []) {
  return {
    page: 0,
    size: 20,
    contents,
    totalElements: contents.length,
    totalPages: contents.length ? 1 : 0,
  };
}

async function startApp(t, gatewayUrl) {
  const child = spawn(
    process.execPath,
    [require.resolve('next/dist/bin/next'), 'dev', '-H', host, '-p', '0'],
    {
      cwd: resolve(import.meta.dirname, '../apps/admin'),
      env: {
        ...process.env,
        GATEWAY_URL: gatewayUrl,
        NEXT_TELEMETRY_DISABLED: '1',
        FORCE_COLOR: '0',
      },
      stdio: ['ignore', 'pipe', 'pipe'],
    },
  );
  const closed = once(child, 'exit');
  const ready = Promise.withResolvers();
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

function guideToggle(page, title) {
  return page.getByText(title, { exact: true }).and(page.locator('summary'));
}

async function checkGuide(page, title, snippets) {
  const summary = guideToggle(page, title);
  const guide = summary.locator('..');
  await summary.waitFor();
  assert.equal(await guide.getAttribute('open'), null);
  await summary.press('Enter');
  assert.deepEqual(await guide.locator('dt').allTextContents(), [
    '화면의 용도',
    '해야 할 일',
    '결과 확인 위치',
    '자주 막히는 상황',
  ]);
  for (const snippet of snippets) await guide.locator('dd').getByText(snippet).waitFor();
  assert.equal(await guide.locator('button, input, a').count(), 0);
  assert.equal(await summary.evaluate((element) => document.activeElement === element), true);
  await summary.press('Enter');
  assert.equal(await guide.getAttribute('open'), null);
}

test('재주문·원가·사이즈표 도움말의 실제 어드민 경로', { timeout: 120_000 }, async (t) => {
  const writes = [];
  const blocked = [];
  let suggestions = snapshot();
  let costDenied = false;
  let chart = null;
  let chartDenied = false;
  let templates = [];
  const gateway = createServer((request, response) => {
    const { pathname, searchParams } = new URL(request.url, 'http://localhost');
    const path = pathname.slice(api.length);
    let status = 200;
    let dataBody = null;
    if (!['GET', 'HEAD'].includes(request.method)) {
      writes.push([request.method, path]);
      status = 405;
    } else if (path === '/stocks/reorder-suggestions') dataBody = suggestions;
    else if (api + path === SETTING_TARGET) dataBody = setting(9, null, CALCULATED_AT);
    else if (path === '/products') {
      const matches = product.name.includes(searchParams.get('keyword') ?? '');
      dataBody = list(
        matches
          ? [
              {
                productId: product.productId,
                name: product.name,
                visible: product.visible,
                availability: { code: product.saleStatus.code, name: product.saleStatus.name },
                skuCount: product.skus.length,
              },
            ]
          : [],
      );
    } else if (path === productPath) dataBody = product;
    else if (path === productPath + '/size-chart') {
      if (chartDenied) status = 403;
      else dataBody = chart;
    } else if (path === costPath) {
      if (costDenied) status = 403;
      else dataBody = { skuId, costs: [packagingItem()] };
    } else if (path === costPath + '/histories') {
      dataBody = list(searchParams.get('costType') === 'GOODS' ? [] : [packagingItem()]);
    } else if (path === '/size-chart-templates') dataBody = list(templates);
    else if (path === '/size-chart-templates/' + template.templateId) dataBody = template;
    else if (path === '/onboarding/me') {
      dataBody = {
        tours: [{ guideKey: 'console', guideVersion: 1, status: { code: 'COMPLETED' } }],
        tasks: [],
      };
    } else if (path === '/notifications/unread-count') dataBody = { unreadCount: 0 };
    else if (['/notifications', '/size-chart-drafts'].includes(path)) dataBody = list();
    else status = 404;
    response.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
    response.end(
      JSON.stringify({
        dataHeader: { success: status === 200, resultCode: status === 403 ? 'SECURITY_005' : null },
        dataBody,
      }),
    );
  });
  const listening = once(gateway, 'listening');
  gateway.listen(0, host);
  await listening;
  t.after(async () => {
    const closed = once(gateway, 'close');
    gateway.close();
    gateway.closeAllConnections();
    await closed;
  });
  const origin = await startApp(t, `http://${host}:${gateway.address().port}`);
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
  });
  t.after(() => browser.close());

  async function operator(subtest, role, width, run) {
    const context = await browser.newContext({
      viewport: { width, height: 860 },
      reducedMotion: 'reduce',
      serviceWorkers: 'block',
    });
    subtest.after(() => context.close());
    await context.route(/^https?:\/\//, (route) => {
      const { origin: target, pathname } = new URL(route.request().url());
      const method = route.request().method();
      if (target === origin && ['GET', 'HEAD'].includes(method)) return route.continue();
      blocked.push([method, target, pathname]);
      return route.abort();
    });
    const claim = Buffer.from(JSON.stringify({ sub: '42', role })).toString('base64url');
    await context.addCookies([
      { name: 'cf_admin_at', value: `e30.${claim}.synthetic`, url: origin, httpOnly: true },
    ]);
    await context.addInitScript(() => {
      localStorage.setItem(
        'cf_admin_tour_seen',
        JSON.stringify(['size-charts-v1', 'size-chart-editor-v2']),
      );
    });
    const page = await context.newPage();
    page.setDefaultTimeout(15_000);
    await run(page);
  }

  const denied = '이 기능을 사용할 권한이 없습니다.';

  await t.test('매니저는 재주문 추천과 설정을 읽고 첫 계산 대기와 구분한다', (subtest) =>
    operator(subtest, 'MANAGER', 390, async (page) => {
      await page.goto(origin + PAGE_PATH);
      const guide = guideToggle(page, '재주문 추천 업무 가이드');
      await guide.waitFor();
      await page.getByRole('button', { name: '새로 고침', exact: true }).focus();
      await page.keyboard.press('Tab');
      assert.equal(await guide.evaluate((element) => document.activeElement === element), true);
      await checkGuide(page, '재주문 추천 업무 가이드', [
        /발주는 실행되지/,
        /입고 예정 수량/,
        /마지막 계산/,
      ]);
      await page.getByText('마지막 계산', { exact: true }).waitFor();
      await page
        .getByRole('row', { name: /합성 파우치/ })
        .getByRole('button', { name: '재주문 설정' })
        .click();
      await page.getByText('재주문 설정을 바꾸는 일은 대표 관리자만 할 수 있습니다.').waitFor();
      assert.equal(await page.getByRole('button', { name: '저장', exact: true }).count(), 0);

      suggestions = { ...snapshot([]), calculatedAt: null };
      await page.reload();
      await page.getByText('아직 계산 전입니다.', { exact: true }).waitFor();
      await page.getByText(/재주문 설정은 추천 행에서 엽니다/).waitFor();
      await checkGuide(page, '재주문 추천 업무 가이드', [/첫 계산 전에는 추천 행이 없습니다/]);
    }),
  );

  await t.test(
    '대표 관리자는 원가의 0과 미입력을 구분하고 조회 제한을 받으면 안내가 닫힌다',
    (subtest) =>
      operator(subtest, 'OWNER', 1440, async (page) => {
        await page.goto(origin + '/sku-costs');
        await checkGuide(page, '원가 상품 선택 가이드', [/상품명을 검색/, /원가 보기를 엽니다/]);
        await page.getByRole('link', { name: new RegExp(product.name) }).click();
        await checkGuide(page, 'SKU 원가 업무 가이드', [
          /원가 유형, 금액, 통화, 적용 시작과 변경 사유/,
          /0은 입력한 금액/,
        ]);
        const showCost = page.getByRole('button', { name: 'M / 쪽빛 원가', exact: true });
        await showCost.click();
        const current = page.getByRole('region', { name: '현재 원가' });
        await current.getByText('미입력', { exact: true }).waitFor();
        await current.getByText('0원', { exact: true }).waitFor();
        const history = page.getByRole('region', { name: '원가 이력' });
        await history.getByRole('cell', { name: '0원', exact: true }).waitFor();
        await history.getByLabel('유형', { exact: true }).selectOption('GOODS');
        await history.getByText('원가 이력이 없습니다.', { exact: true }).waitFor();
        await page.getByLabel('원가 유형', { exact: true }).waitFor();
        await page.getByLabel(/변경 사유/).waitFor();
        await page.getByRole('button', { name: '원가 추가', exact: true }).waitFor();

        costDenied = true;
        await page.reload();
        await showCost.click();
        await page.getByText(denied, { exact: true }).waitFor();
        assert.equal(await guideToggle(page, 'SKU 원가 업무 가이드').count(), 0);
      }),
  );

  await t.test('매니저는 원가 접근이 제한되고 사이즈표의 미등록 결과를 읽는다', (subtest) =>
    operator(subtest, 'MANAGER', 390, async (page) => {
      await page.goto(origin + '/sku-costs');
      await page.getByText(denied, { exact: true }).waitFor();
      assert.equal(await guideToggle(page, '원가 상품 선택 가이드').count(), 0);

      await page.goto(origin + '/size-charts');
      await checkGuide(page, '사이즈표 상품 선택 가이드', [/매니저·스태프도 조회/]);
      await page.getByRole('link', { name: new RegExp(product.name) }).click();
      await page.getByText(/아직 사이즈표가 없습니다/).waitFor();
      await page.getByText(/템플릿이 없습니다/).waitFor();
      await checkGuide(page, '상품 사이즈표 업무 가이드', [
        /저장이나 템플릿 관리는 대표 관리자/,
        /측정 항목과 단위/,
        /스토어 상품 상세의 사이즈 가이드/,
      ]);
      assert.equal(
        await page.getByRole('link', { name: '템플릿 관리', exact: true }).getAttribute('href'),
        '/size-chart-templates',
      );
      templates = [
        {
          templateId: template.templateId,
          name: template.name,
          baseUnit: template.baseUnit,
          columnCount: template.columns.length,
        },
      ];
      await page.reload();
      await page.getByLabel('템플릿', { exact: true }).selectOption(template.templateId);
      await page.getByRole('heading', { name: '치수 (센티미터(cm))', exact: true }).waitFor();
      await page.getByLabel('1번째 줄 사이즈 이름', { exact: true }).waitFor();
      await page.getByLabel('1번째 줄 총장', { exact: true }).waitFor();

      chart = {
        productId: product.productId,
        templateId: template.templateId,
        templateName: template.name,
        baseUnit: template.baseUnit,
        columns: template.columns,
        note: null,
        rows: [{ sizeLabel: 'M', displayOrder: 0, cells: [{ columnId: '8', value: 52.5 }] }],
      };
      await page.reload();
      await page.getByText(/저장된 사이즈표를 고칩니다/).waitFor();
      assert.equal(await page.getByLabel('M 총장', { exact: true }).inputValue(), '52.5');

      chartDenied = true;
      await page.reload();
      await page.getByText(denied, { exact: true }).waitFor();
      assert.equal(await guideToggle(page, '상품 사이즈표 업무 가이드').count(), 0);
    }),
  );

  await t.test('스태프는 재주문 추천과 업무 안내에 접근할 수 없다', (subtest) =>
    operator(subtest, 'STAFF', 1440, async (page) => {
      await page.goto(origin + PAGE_PATH);
      await page.getByText(denied, { exact: true }).waitFor();
      assert.equal(await guideToggle(page, '재주문 추천 업무 가이드').count(), 0);
    }),
  );

  assert.deepEqual(blocked, []);
  assert.deepEqual(writes, []);
});
