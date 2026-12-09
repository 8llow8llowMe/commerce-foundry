// From frontend/, build both apps with GATEWAY_URL=http://127.0.0.1:1 pnpm build.
// Run with Node 24, an installed Chromium, and Playwright on NODE_PATH:
// CHROMIUM_EXECUTABLE=/usr/bin/chromium node --test browser-tests/page-builder-operator-publish-workflow.test.mjs

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { existsSync } from 'node:fs';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import {
  ADMIN_PAGE,
  ADMIN_PAGES,
  EMPTY_DOCUMENT,
  LOOK_ID,
  LOOK_TITLE,
  PAGE_ID,
  PRODUCT_ID,
  PRODUCT_NAME,
  SLUG,
  TITLE,
  operatorToken,
  startOperatorCampaignGateway,
} from './fixtures/page-builder-operator-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright');
const HOST = 'localhost';
const ENTRY = '/displays/pages';
const EDITOR = ENTRY + '/' + PAGE_ID;
const INTRO = '기획전 합성 소개';
const GROUP_COPY = '그룹의 합성 소개';
const SCREENS = [
  { width: 1440, device: 'PC', field: 'desktopSpan' },
  { width: 390, device: '모바일', field: 'mobileSpan' },
];
const LOCALES = [
  { lang: 'ko', path: '/pages/' + SLUG, missing: '준비 중이거나 없는 페이지입니다.' },
  { lang: 'en', path: '/en/pages/' + SLUG, missing: 'This page is coming soon or does not exist.' },
];
const textBlock = (text, desktopSpan, mobileSpan, marks) => ({
  type: 'text',
  desktopSpan,
  mobileSpan,
  runs: [{ text, marks }],
});
const EXPECTED = {
  schemaVersion: 1,
  blocks: [
    textBlock(INTRO, 5, 12, ['bold', 'italic']),
    {
      type: 'group',
      desktopSpan: 7,
      mobileSpan: 12,
      children: [textBlock(GROUP_COPY, 4, 9, ['italic'])],
    },
    { type: 'product', desktopSpan: 6, mobileSpan: 8, productId: PRODUCT_ID },
    { type: 'look', desktopSpan: 6, mobileSpan: 4, lookId: LOOK_ID },
  ],
};

async function availablePort() {
  const probe = createServer();
  probe.listen(0, '127.0.0.1');
  await once(probe, 'listening');
  const { port } = probe.address();
  await new Promise((resolve) => probe.close(resolve));
  return port;
}

async function launchApp(t, app, gatewayOrigin) {
  const runtime = await mkdtemp(join(tmpdir(), 'cf-operator-campaign-' + app + '-'));
  let child;
  let closed;
  let logs = '';
  t.after(async () => {
    try {
      if (child?.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
      await closed;
    } finally {
      await rm(runtime, { recursive: true, force: true, maxRetries: 3 });
    }
  });

  const next = join(import.meta.dirname, '../apps', app, '.next');
  const cwd = join(runtime, 'apps', app);
  await cp(join(next, 'standalone'), runtime, {
    recursive: true,
    verbatimSymlinks: true,
    filter: (source) => !basename(source).startsWith('.env'),
  });
  await cp(join(next, 'static'), join(cwd, '.next/static'), { recursive: true });
  if (existsSync(join(next, '../public'))) {
    await cp(join(next, '../public'), join(cwd, 'public'), { recursive: true });
  }

  const port = await availablePort();
  const ready = Promise.withResolvers();
  child = spawn(process.execPath, ['server.js'], {
    cwd,
    env: {
      HOSTNAME: HOST,
      PORT: String(port),
      NODE_OPTIONS: '--dns-result-order=ipv4first',
      GATEWAY_URL: gatewayOrigin,
      LOCALE_HOSTS: '',
      NEXT_TELEMETRY_DISABLED: '1',
      ...(app === 'storefront' ? { STOREFRONT_PUBLIC_PAGE_RENDERER_ENABLED: 'true' } : {}),
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  child.once('error', ready.reject);
  closed = new Promise((resolve) => {
    child.once('close', (code, signal) => {
      resolve();
      ready.reject(new Error(`${app} stopped (${code ?? signal})\n${logs}`));
    });
  });
  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', (chunk) => {
      logs = (logs + chunk).slice(-8000);
      if (logs.includes('Ready in')) ready.resolve();
    });
  }
  const timer = new AbortController();
  try {
    await Promise.race([
      ready.promise,
      delay(30000, undefined, { signal: timer.signal }).then(() =>
        assert.fail(`${app} startup timed out\n${logs}`),
      ),
    ]);
  } finally {
    timer.abort();
  }
  return { origin: `http://${HOST}:${port}`, logs: () => logs };
}

const button = (page, name) => page.getByRole('button', { name, exact: true });
const text = (page, value) => page.getByText(value, { exact: true });

async function openPage(t, browser, origin, role) {
  const context = await browser.newContext({ serviceWorkers: 'block' });
  t.after(() => context.close());
  await context.route(/^https?:\/\//, (route) =>
    new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
  );
  if (role) {
    await context.addCookies([
      {
        name: 'cf_admin_at',
        value: operatorToken(role),
        url: origin,
        httpOnly: true,
        sameSite: 'Lax',
      },
    ]);
  }
  const page = await context.newPage();
  page.setDefaultTimeout(12000);
  return page;
}

async function createDraft(page, adminOrigin, status) {
  assert.equal((await page.goto(adminOrigin + ENTRY)).status(), 200);
  await page.getByLabel('페이지 제목', { exact: true }).fill(TITLE);
  await page.getByLabel('공개 주소 (slug)', { exact: true }).fill(SLUG);
  const [response] = await Promise.all([
    page.waitForResponse((result) => {
      const url = new URL(result.url());
      return (
        url.origin === adminOrigin &&
        url.pathname === ADMIN_PAGES &&
        result.request().method() === 'POST'
      );
    }),
    button(page, '초안 만들고 편집하기').click(),
  ]);
  assert.equal(response.status(), status);
  return response.json();
}

async function addBlock(page, label) {
  await button(page, '블록 추가').click();
  await button(page, label + ' 추가').click();
}

async function addReference(page, type, label, id) {
  await addBlock(page, type + ' 참조');
  await button(page, type + ' 목록에서 찾기').click();
  await button(page, label + ' ID ' + id + ' · 공개').click();
  assert.equal(await page.getByLabel('추가할 ' + type + ' ID', { exact: true }).inputValue(), id);
  await button(page, type + ' 블록 추가').click();
}

function spanInput(page, block, device) {
  return page.getByRole('combobox', { name: `${block} ${device} 칸 수`, exact: true });
}

const markControl = (page, label) => page.getByRole('checkbox', { name: label, exact: true });

async function focusMarkWithTab(page, label) {
  const control = markControl(page, label);
  await page.keyboard.press('Tab');
  assert.equal(await control.evaluate((node) => node === document.activeElement), true);
  return control;
}

async function assertEmphasis(grid) {
  const intro = grid.locator(':scope > [data-block-type="text"] p');
  const nested = grid.locator(':scope > [data-block-type="group"] [data-block-type="text"] p');
  assert.equal(await intro.locator('strong').textContent(), INTRO);
  assert.equal(await intro.locator('em').textContent(), INTRO);
  assert.equal(await nested.locator('em').textContent(), GROUP_COPY);
  assert.equal(await nested.locator('strong').count(), 0);
  for (const paragraph of [intro, nested]) {
    assert.equal(
      await paragraph.evaluate((node) => {
        const size = getComputedStyle(node).fontSize;
        return [...node.querySelectorAll('strong, em')].every(
          (child) => getComputedStyle(child).fontSize === size,
        );
      }),
      true,
    );
  }
}

async function assertGrid(page, grid, groupGridSelector, field) {
  const actual = await grid.evaluate(
    (node, groupGridSelector) =>
      [...node.children].map((block) => {
        const childGrid = block.querySelector(groupGridSelector);
        const children = childGrid ? [...childGrid.children] : [];
        return [
          block.dataset.blockType,
          getComputedStyle(block).gridColumnStart,
          children.map((child) => [
            child.dataset.blockType,
            getComputedStyle(child).gridColumnStart,
          ]),
        ];
      }),
    groupGridSelector,
  );
  assert.deepEqual(
    actual,
    EXPECTED.blocks.map((block) => [
      block.type,
      'span ' + block[field],
      (block.children ?? []).map((child) => [child.type, 'span ' + child[field]]),
    ]),
  );
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
}

test(
  'an operator creates, saves and publishes one campaign for anonymous Korean and English pages',
  { timeout: 120000 },
  async (t) => {
    const gateway = await startOperatorCampaignGateway();
    t.after(() => gateway.close());
    const [admin, storefront] = await Promise.all([
      launchApp(t, 'admin', gateway.origin),
      launchApp(t, 'storefront', gateway.origin),
    ]);
    const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_EXECUTABLE });
    t.after(() => browser.close());
    try {
      const staff = await openPage(t, browser, admin.origin, 'STAFF');
      const denied = await createDraft(staff, admin.origin, 403);
      assert.equal(denied.dataHeader.resultCode, 'SECURITY_005');
      await staff
        .getByRole('alert')
        .filter({ hasText: '페이지를 만들 권한이 없습니다.' })
        .waitFor();
      assert.equal(await staff.getByLabel('페이지 제목', { exact: true }).inputValue(), TITLE);
      assert.equal(await staff.getByLabel('공개 주소 (slug)', { exact: true }).inputValue(), SLUG);

      const editor = await openPage(t, browser, admin.origin, 'ADMIN');
      const created = await createDraft(editor, admin.origin, 201);
      assert.equal(created.dataBody.pageId, PAGE_ID);
      assert.equal(created.dataBody.documentJson, EMPTY_DOCUMENT);
      await editor.waitForURL(admin.origin + EDITOR);
      await text(editor, '초안 버전 1').waitFor();

      await addBlock(editor, '텍스트');
      const introInput = editor.getByLabel('소개 문구 텍스트 1', { exact: true });
      await introInput.fill(INTRO);
      await introInput.focus();
      const introBold = await focusMarkWithTab(editor, '소개 문구 텍스트 1 굵게');
      assert.equal(await introBold.isChecked(), false);
      await editor.keyboard.press('Space');
      assert.equal(await introBold.isChecked(), true);
      const introItalic = await focusMarkWithTab(editor, '소개 문구 텍스트 1 기울임');
      assert.equal(await introItalic.isChecked(), false);
      await editor.keyboard.press('Space');
      assert.equal(await introItalic.isChecked(), true);
      await addBlock(editor, '그룹');
      const groupInput = editor.getByLabel('그룹 하위 블록 1 텍스트 1', { exact: true });
      await groupInput.fill(GROUP_COPY);
      await groupInput.focus();
      const groupBold = await focusMarkWithTab(editor, '그룹 하위 블록 1 텍스트 1 굵게');
      assert.equal(await groupBold.isChecked(), false);
      await editor.keyboard.press('Space');
      assert.equal(await groupBold.isChecked(), true);
      await editor.keyboard.press('Space');
      assert.equal(await groupBold.isChecked(), false);
      const groupItalic = await focusMarkWithTab(editor, '그룹 하위 블록 1 텍스트 1 기울임');
      await editor.keyboard.press('Space');
      assert.equal(await groupItalic.isChecked(), true);
      assert.equal(gateway.mutations.length, 2);
      await addReference(editor, '상품', PRODUCT_NAME, PRODUCT_ID);
      await addReference(editor, '룩', LOOK_TITLE, LOOK_ID);

      const draftGrid = editor.getByTestId('grid-preview-grid');
      for (const { width, device, field } of SCREENS) {
        await editor.setViewportSize({ width, height: 900 });
        await button(editor, width + ' px').click();
        for (const [index, label] of ['소개 문구', '그룹', '상품 참조', '룩 참조'].entries()) {
          await spanInput(editor, label, device).selectOption(
            String(EXPECTED.blocks[index][field]),
          );
        }
        await spanInput(editor, '그룹 하위 블록 1', device).selectOption(
          String(EXPECTED.blocks[1].children[0][field]),
        );
        await assertGrid(editor, draftGrid, '[data-testid="grid-preview-group-grid"]', field);
        await assertEmphasis(draftGrid);
      }
      await button(editor, '초안 저장').click();
      await text(editor, '초안 버전 2').waitFor();
      await button(editor, '최신 초안 조회').click();
      await text(editor, '최신 초안을 확인했습니다.').waitFor();
      await editor.reload();
      await text(editor, '초안 버전 2').waitFor();
      assert.equal(await introBold.isChecked(), true);
      assert.equal(await introItalic.isChecked(), true);
      assert.equal(await groupBold.isChecked(), false);
      assert.equal(await groupItalic.isChecked(), true);
      assert.deepEqual(
        JSON.parse(await editor.getByTestId('grid-preview-document-json').textContent()),
        EXPECTED,
      );
      assert.ok(gateway.adminReads.some(({ role, version }) => role === 'ADMIN' && version === 2));

      const customer = await openPage(t, browser, storefront.origin);
      for (const locale of LOCALES) {
        await customer.goto(storefront.origin + locale.path);
        await text(customer, locale.missing).waitFor();
        assert.equal(await customer.locator('[data-page-document-grid]').count(), 0);
        assert.equal(await text(customer, INTRO).count(), 0);
        assert.ok(
          gateway.publicReads.some(
            (read) => read.locale === locale.lang && read.documentJson === null,
          ),
        );
      }

      await button(editor, '초안 2번 게시').click();
      await text(editor, '최근 확인한 게시본 2번').waitFor();
      const published = gateway.readPublished();
      assert.equal(published.version, 2);

      for (const { lang, path } of LOCALES) {
        for (const { width, field } of SCREENS) {
          await customer.setViewportSize({ width, height: 900 });
          assert.equal((await customer.goto(storefront.origin + path)).status(), 200);
          const grid = customer.locator('[data-page-document-grid] > [data-page-document-lanes]');
          await text(grid, INTRO).waitFor();
          await text(grid, GROUP_COPY).waitFor();
          await text(grid, PRODUCT_NAME).waitFor();
          await grid.getByRole('img', { name: LOOK_TITLE }).waitFor();
          assert.equal(await customer.locator('html').getAttribute('lang'), lang);
          assert.equal(
            await grid.locator('[data-block-type="product"]').getAttribute('data-reference-id'),
            PRODUCT_ID,
          );
          assert.equal(
            await grid.locator('[data-block-type="look"]').getAttribute('data-reference-id'),
            LOOK_ID,
          );
          await assertGrid(customer, grid, '[data-page-document-lanes]', field);
          await assertEmphasis(grid);
          const productTitle = text(grid.locator('[data-block-type="product"] p'), PRODUCT_NAME);
          const titleStyle = await productTitle.evaluate((node) => {
            const style = getComputedStyle(node);
            return {
              clamp: style.webkitLineClamp,
              fontSize: style.fontSize,
              whiteSpace: style.whiteSpace,
              overflow: style.textOverflow,
            };
          });
          if (width === 1440) {
            assert.equal(titleStyle.clamp, '2');
            assert.equal(titleStyle.fontSize, '14px');
          } else {
            assert.equal(titleStyle.whiteSpace, 'nowrap');
            assert.equal(titleStyle.overflow, 'ellipsis');
            assert.equal(titleStyle.fontSize, '13px');
          }
        }
        assert.ok(
          gateway.publicReads.some(
            (read) =>
              read.locale === lang &&
              read.version === 2 &&
              read.documentJson === published.documentJson,
          ),
        );
      }
      const customerCookies = await customer.context().cookies();
      assert.equal(
        customerCookies.some(({ name }) => ['cf_admin_at', 'cf_at', 'cf_rt'].includes(name)),
        false,
      );
      const creation = {
        method: 'POST',
        path: ADMIN_PAGES,
        body: { slug: SLUG, title: TITLE, documentJson: EMPTY_DOCUMENT },
      };
      assert.deepEqual(gateway.mutations, [
        { ...creation, role: 'STAFF' },
        { ...creation, role: 'ADMIN' },
        {
          method: 'PUT',
          path: ADMIN_PAGE,
          role: 'ADMIN',
          body: {
            expectedVersion: 1,
            title: TITLE,
            documentJson: published.documentJson,
          },
        },
        {
          method: 'POST',
          path: ADMIN_PAGE + '/publication',
          role: 'ADMIN',
          body: { expectedVersion: 2 },
        },
      ]);
      assert.deepEqual(JSON.parse(published.documentJson), EXPECTED);
    } catch (error) {
      t.diagnostic(admin.logs());
      t.diagnostic(storefront.logs());
      throw error;
    }
  },
);
