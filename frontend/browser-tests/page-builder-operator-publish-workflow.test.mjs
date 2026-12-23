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
  FIRST_OPERATOR_ID,
  LOOK_ID,
  LOOK_MEDIA_PATH,
  LOOK_TITLE,
  PAGE_ID,
  PRODUCT_ID,
  PRODUCT_NAME,
  REPLACEMENT_PRODUCT_ID,
  REPLACEMENT_PRODUCT_NAME,
  SECOND_OPERATOR_ID,
  SLUG,
  TITLE,
  operatorToken,
  startOperatorCampaignGateway,
} from './fixtures/page-builder-operator-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright');
const LOOK_PNG = Buffer.from(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGOQCKoAAAFoAOO891ZxAAAAAElFTkSuQmCC',
  'base64',
);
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
const REORDERED = {
  ...EXPECTED,
  blocks: [...EXPECTED.blocks.slice(0, 2), EXPECTED.blocks[3], EXPECTED.blocks[2]],
};

async function availablePort() {
  const probe = createServer();
  probe.listen(0, '127.0.0.1');
  await once(probe, 'listening');
  const { port } = probe.address();
  await new Promise((resolve) => probe.close(resolve));
  return port;
}

async function launchApp(t, app, gatewayOrigin, env = {}) {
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
      ...env,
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
const shownDocument = async (page) =>
  JSON.parse(await page.getByTestId('grid-preview-document-json').textContent());
const assertFocused = (page, locator) => locator.and(page.locator(':focus')).waitFor();

async function moveLookWithKeyboard(page, direction, position, endKey) {
  const handle = button(page, '룩 참조 순서 바꾸기');
  const status = (value) => text(page, '‘룩 참조’ 블록' + value).waitFor({ state: 'attached' });
  assert.equal(await handle.evaluate((element) => element.tabIndex), 0);
  await handle.focus();
  await page.keyboard.press('Space');
  await status('을 집었습니다.');
  await page.keyboard.press(direction);
  await status(`을 ${position}번째 위치로 이동 중입니다.`);
  await page.keyboard.press(endKey);
  await status(endKey === 'Escape' ? ' 이동을 취소했습니다.' : `을 ${position}번째로 옮겼습니다.`);
  await assertFocused(page, handle);
}

async function openPage(t, browser, origin, role, memberId) {
  const context = await browser.newContext({ serviceWorkers: 'block' });
  t.after(() => context.close());
  await context.route(/^https?:\/\//, (route) =>
    new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
  );
  await context.route(origin + LOOK_MEDIA_PATH, (route) =>
    route.fulfill({ status: 200, contentType: 'image/png', body: LOOK_PNG }),
  );
  if (role) {
    await context.addCookies([
      {
        name: 'cf_admin_at',
        value: operatorToken(role, memberId),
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

async function addBlock(page, label, menu = '블록 추가') {
  await button(page, menu).click();
  await button(page, label + ' 추가').click();
}

async function addReference(page, type, label, id, menu) {
  await addBlock(page, type + ' 참조', menu);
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

async function assertGrid(page, grid, groupGridSelector, field, expected = EXPECTED) {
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
    expected.blocks.map((block) => [
      block.type,
      'span ' + block[field],
      (block.children ?? []).map((child) => [child.type, 'span ' + child[field]]),
    ]),
  );
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
}

async function assertPublicOrder(customer, storefront, gateway, version, expected) {
  const { path, lang } = LOCALES[0];
  for (const { width, field } of SCREENS) {
    await customer.setViewportSize({ width, height: 900 });
    const firstRead = gateway.publicReads.length;
    assert.equal((await customer.goto(storefront.origin + path)).status(), 200);
    const grid = customer.locator('[data-page-document-grid] > [data-page-document-lanes]');
    await assertGrid(customer, grid, '[data-page-document-lanes]', field, expected);
    const read = gateway.publicReads
      .slice(firstRead)
      .find((read) => read.locale === lang && read.version === version);
    assert.ok(read, `Expected published version ${version} at ${width}px`);
    assert.deepEqual(JSON.parse(read.documentJson), expected);
  }
}

test(
  'an operator saves a keyboard-reordered campaign, then restores and republishes its saved order',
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
      await editor.setViewportSize({ width: 1440, height: 900 });
      await moveLookWithKeyboard(editor, 'ArrowUp', 3, 'Escape');
      assert.deepEqual(await shownDocument(editor), EXPECTED);
      assert.equal(gateway.mutations.length, 2);

      await moveLookWithKeyboard(editor, 'ArrowUp', 3, 'Space');
      assert.deepEqual(await shownDocument(editor), REORDERED);
      assert.equal(gateway.mutations.length, 2);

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
      assert.deepEqual(await shownDocument(editor), REORDERED);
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
          await assertGrid(customer, grid, '[data-page-document-lanes]', field, REORDERED);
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

      await moveLookWithKeyboard(editor, 'ArrowDown', 4, 'Space');
      assert.deepEqual(await shownDocument(editor), EXPECTED);
      await button(editor, '초안 저장').click();
      await text(editor, '초안 버전 3').waitFor();
      await editor.reload();
      await text(editor, '초안 버전 3').waitFor();
      assert.deepEqual(await shownDocument(editor), EXPECTED);
      await button(editor, '초안 3번 게시').click();
      await text(editor, '최근 확인한 게시본 3번').waitFor();
      await assertPublicOrder(customer, storefront, gateway, 3, EXPECTED);

      await button(editor, '게시 이력 조회').press('Enter');
      const review = button(editor, '2번 게시본 복원 검토');
      const reviewName = `2번 게시본 복원 검토 · ${TITLE}`;
      const reviewHeading = editor.getByRole('heading', { name: reviewName, exact: true });
      const preview = editor.getByRole('region', { name: reviewName, exact: true });
      const writesBeforeReview = gateway.mutations.length;
      await review.press('Enter');
      await assertFocused(editor, reviewHeading);
      for (const { device, field } of SCREENS) {
        await button(preview, device).press('Enter');
        await assertGrid(
          editor,
          preview.getByTestId('grid-preview-grid'),
          '[data-testid="grid-preview-group-grid"]',
          field,
          REORDERED,
        );
      }
      await button(preview, '복원 취소').press('Enter');
      await preview.waitFor({ state: 'detached' });
      await assertFocused(editor, review);
      assert.deepEqual(await shownDocument(editor), EXPECTED);
      assert.equal(gateway.mutations.length, writesBeforeReview);

      await review.press('Enter');
      await assertFocused(editor, reviewHeading);
      assert.equal(gateway.mutations.length, writesBeforeReview);
      await button(preview, '2번 게시본을 초안으로 복원').press('Enter');
      await text(editor, '초안 버전 4').waitFor();
      await text(editor, '최근 확인한 게시본 3번').waitFor();
      await assertFocused(
        editor,
        editor.getByRole('heading', { name: '게시 및 복원', exact: true }),
      );
      assert.deepEqual(await shownDocument(editor), REORDERED);
      await editor.reload();
      await text(editor, '초안 버전 4').waitFor();
      assert.deepEqual(await shownDocument(editor), REORDERED);
      await assertPublicOrder(customer, storefront, gateway, 3, EXPECTED);

      await button(editor, '초안 4번 게시').press('Enter');
      await text(editor, '최근 확인한 게시본 4번').waitFor();
      await assertPublicOrder(customer, storefront, gateway, 4, REORDERED);

      const creation = {
        method: 'POST',
        path: ADMIN_PAGES,
        body: { slug: SLUG, title: TITLE, documentJson: EMPTY_DOCUMENT },
      };
      const mutations = gateway.mutations.map(({ method, path, role, body }) => ({
        method,
        path,
        role,
        body: method === 'PUT' ? { ...body, documentJson: JSON.parse(body.documentJson) } : body,
      }));
      assert.deepEqual(mutations, [
        { ...creation, role: 'STAFF' },
        { ...creation, role: 'ADMIN' },
        {
          method: 'PUT',
          path: ADMIN_PAGE,
          role: 'ADMIN',
          body: {
            expectedVersion: 1,
            title: TITLE,
            documentJson: REORDERED,
          },
        },
        {
          method: 'POST',
          path: ADMIN_PAGE + '/publication',
          role: 'ADMIN',
          body: { expectedVersion: 2 },
        },
        {
          method: 'PUT',
          path: ADMIN_PAGE,
          role: 'ADMIN',
          body: { expectedVersion: 2, title: TITLE, documentJson: EXPECTED },
        },
        {
          method: 'POST',
          path: ADMIN_PAGE + '/publication',
          role: 'ADMIN',
          body: { expectedVersion: 3 },
        },
        {
          method: 'POST',
          path: ADMIN_PAGE + '/publications/2/restoration',
          role: 'ADMIN',
          body: { expectedVersion: 3 },
        },
        {
          method: 'POST',
          path: ADMIN_PAGE + '/publication',
          role: 'ADMIN',
          body: { expectedVersion: 4 },
        },
      ]);
    } catch (error) {
      t.diagnostic(admin.logs());
      t.diagnostic(storefront.logs());
      throw error;
    }
  },
);

function waitForDraftResponse(page, origin, method) {
  return page.waitForResponse(
    (response) => response.url() === origin + ADMIN_PAGE && response.request().method() === method,
  );
}

test(
  'a stale operator keeps unsaved edits until applying the latest draft while customers keep the published version',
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
      const winner = await openPage(t, browser, admin.origin, 'ADMIN', FIRST_OPERATOR_ID);
      const stale = await openPage(t, browser, admin.origin, 'ADMIN', SECOND_OPERATOR_ID);
      const customer = await openPage(t, browser, storefront.origin);
      const intro = (page) => page.getByLabel('소개 문구 텍스트 1', { exact: true });
      const publishedCopy = '공개된 합성 소개';
      const winningCopy = '먼저 저장한 운영자의 초안';
      const unsavedCopy = '충돌한 운영자의 미저장 입력';
      const revisedCopy = '최신 초안 적용 후 다시 편집한 문구';
      const dirty = text(stale, '저장되지 않은 편집이 있습니다.');
      const reread = button(stale, '최신 초안 조회');
      const apply = button(stale, '최신 초안 적용');

      await createDraft(winner, admin.origin, 201);
      await winner.waitForURL(admin.origin + EDITOR);
      await text(winner, '초안 버전 1').waitFor();
      await addBlock(winner, '텍스트');
      await intro(winner).fill(publishedCopy);
      await button(winner, '초안 저장').click();
      await text(winner, '초안 버전 2').waitFor();
      await button(winner, '초안 2번 게시').click();
      await text(winner, '최근 확인한 게시본 2번').waitFor();
      const published = gateway.readPublished();
      assert.equal(published.version, 2);

      async function assertPublishedCopy() {
        for (const { lang, path } of LOCALES) {
          for (const { width } of SCREENS) {
            await customer.setViewportSize({ width, height: 900 });
            const firstRead = gateway.publicReads.length;
            assert.equal((await customer.goto(storefront.origin + path)).status(), 200);
            const grid = customer.locator('[data-page-document-grid]');
            await text(grid, publishedCopy).waitFor();
            for (const unpublishedCopy of [winningCopy, unsavedCopy, revisedCopy]) {
              assert.equal(await text(grid, unpublishedCopy).count(), 0);
            }
            assert.ok(
              gateway.publicReads
                .slice(firstRead)
                .some(
                  (read) =>
                    read.locale === lang &&
                    read.version === 2 &&
                    read.documentJson === published.documentJson,
                ),
            );
          }
        }
      }

      const initialReads = gateway.adminReads.length;
      await Promise.all([winner.reload(), stale.goto(admin.origin + EDITOR)]);
      for (const editor of [winner, stale]) {
        await text(editor, '초안 버전 2').waitFor();
        assert.equal(await intro(editor).inputValue(), publishedCopy);
      }
      for (const memberId of [FIRST_OPERATOR_ID, SECOND_OPERATOR_ID]) {
        assert.ok(
          gateway.adminReads
            .slice(initialReads)
            .some(
              (read) => read.role === 'ADMIN' && read.memberId === memberId && read.version === 2,
            ),
        );
      }
      await assertPublishedCopy();

      const beforeRace = gateway.mutations.length;
      await intro(winner).fill(winningCopy);
      await intro(stale).fill(unsavedCopy);
      await dirty.waitFor();
      const winningDocument = await shownDocument(winner);
      const unsavedDocument = await shownDocument(stale);
      const [winningResponse] = await Promise.all([
        waitForDraftResponse(winner, admin.origin, 'PUT'),
        button(winner, '초안 저장').click(),
      ]);
      assert.equal(winningResponse.status(), 200);
      const { dataBody: winningDraft } = await winningResponse.json();
      assert.equal(winningDraft.version, 3);
      assert.equal(winningDraft.authoredBy, FIRST_OPERATOR_ID);
      assert.deepEqual(JSON.parse(winningDraft.documentJson), winningDocument);
      await text(winner, '초안 버전 3').waitFor();

      const beforeRecovery = gateway.adminReads.length;
      const recoveryEvents = [];
      const onSaveResponse = (response) => {
        if (response.url() === admin.origin + ADMIN_PAGE && response.request().method() === 'PUT') {
          recoveryEvents.push(response.status());
        }
      };
      const onReadRequest = (request) => {
        if (request.url() === admin.origin + ADMIN_PAGE && request.method() === 'GET') {
          recoveryEvents.push('GET');
        }
      };
      stale.on('response', onSaveResponse);
      stale.on('request', onReadRequest);
      const [staleResponse, latestResponse] = await Promise.all([
        waitForDraftResponse(stale, admin.origin, 'PUT'),
        waitForDraftResponse(stale, admin.origin, 'GET'),
        button(stale, '초안 저장').click(),
      ]);
      stale.off('response', onSaveResponse);
      stale.off('request', onReadRequest);
      assert.deepEqual(recoveryEvents, [409, 'GET']);
      const conflict = await staleResponse.json();
      assert.equal(conflict.dataHeader.resultCode, 'PAGE_DOCUMENT_021');
      assert.equal(conflict.dataBody, null);
      assert.equal(latestResponse.status(), 200);
      assert.deepEqual((await latestResponse.json()).dataBody, winningDraft);
      assert.deepEqual(gateway.adminReads.slice(beforeRecovery), [
        { role: 'ADMIN', memberId: SECOND_OPERATOR_ID, version: 3 },
      ]);

      async function assertUnsavedReview() {
        await text(stale, '최신 버전 3').waitFor();
        await text(stale, '초안 버전 2').waitFor();
        await dirty.waitFor();
        await apply.waitFor();
        assert.equal(await intro(stale).inputValue(), unsavedCopy);
        assert.equal(await intro(stale).isEditable(), false);
        assert.deepEqual(await shownDocument(stale), unsavedDocument);
        assert.equal(await button(stale, '초안 저장').isDisabled(), true);
        assert.equal(await button(stale, '초안 2번 게시').isDisabled(), true);
        assert.equal(gateway.mutations.length, beforeRace + 2);
      }

      await text(
        stale,
        '다른 저장 요청과 충돌했습니다. 최신 초안을 적용하면 현재 편집 내용이 바뀝니다.',
      ).waitFor();
      await assertUnsavedReview();
      const [rereadResponse] = await Promise.all([
        waitForDraftResponse(stale, admin.origin, 'GET'),
        reread.click(),
      ]);
      assert.equal(rereadResponse.status(), 200);
      assert.deepEqual((await rereadResponse.json()).dataBody, winningDraft);
      await text(stale, '최신 초안을 적용하면 현재 편집 내용이 바뀝니다.').waitFor();
      await assertUnsavedReview();
      await assertPublishedCopy();

      await apply.click();
      await text(stale, '초안 버전 3').waitFor();
      await dirty.waitFor({ state: 'detached' });
      await assertFocused(stale, reread);
      assert.equal(await intro(stale).inputValue(), winningCopy);
      assert.equal(await intro(stale).isEditable(), true);
      assert.deepEqual(await shownDocument(stale), winningDocument);
      assert.equal(await button(stale, '초안 저장').isDisabled(), true);
      assert.equal(gateway.mutations.length, beforeRace + 2);

      await intro(stale).fill(revisedCopy);
      const revisedDocument = await shownDocument(stale);
      const [revisedResponse] = await Promise.all([
        waitForDraftResponse(stale, admin.origin, 'PUT'),
        button(stale, '초안 저장').click(),
      ]);
      assert.equal(revisedResponse.status(), 200);
      const { dataBody: revisedDraft } = await revisedResponse.json();
      assert.equal(revisedDraft.version, 4);
      assert.equal(revisedDraft.authoredBy, SECOND_OPERATOR_ID);
      assert.deepEqual(JSON.parse(revisedDraft.documentJson), revisedDocument);
      assert.equal(revisedDocument.blocks[0].runs[0].text, revisedCopy);
      await text(stale, '초안 버전 4').waitFor();
      await assertPublishedCopy();

      assert.deepEqual(
        gateway.mutations.slice(beforeRace),
        [
          { version: 2, memberId: FIRST_OPERATOR_ID, document: winningDocument },
          { version: 2, memberId: SECOND_OPERATOR_ID, document: unsavedDocument },
          { version: 3, memberId: SECOND_OPERATOR_ID, document: revisedDocument },
        ].map(({ version, memberId, document }) => ({
          method: 'PUT',
          path: ADMIN_PAGE,
          role: 'ADMIN',
          memberId,
          body: { expectedVersion: version, title: TITLE, documentJson: JSON.stringify(document) },
        })),
      );
      assert.deepEqual(gateway.adminReads.slice(beforeRecovery), [
        { role: 'ADMIN', memberId: SECOND_OPERATOR_ID, version: 3 },
        { role: 'ADMIN', memberId: SECOND_OPERATOR_ID, version: 3 },
      ]);
      assert.deepEqual(gateway.readPublished(), published);
    } catch (error) {
      t.diagnostic(admin.logs());
      t.diagnostic(storefront.logs());
      throw error;
    }
  },
);

test(
  'failed restoration requires explicit draft recovery and leaves the published page intact',
  { timeout: 120000 },
  async (t) => {
    const gateway = await startOperatorCampaignGateway({
      restorationFailures: ['missing', 'lostResponse'],
    });
    t.after(() => gateway.close());
    const [admin, storefront] = await Promise.all([
      launchApp(t, 'admin', gateway.origin),
      launchApp(t, 'storefront', gateway.origin),
    ]);
    const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_EXECUTABLE });
    t.after(() => browser.close());

    try {
      const editor = await openPage(t, browser, admin.origin, 'ADMIN');
      const customer = await openPage(t, browser, storefront.origin);
      const intro = editor.getByLabel('소개 문구 텍스트 1', { exact: true });
      const sourceCopy = '복원 대상 합성 문구';
      const publishedCopy = '현재 공개 합성 문구';
      const draftCopy = '저장한 초안 합성 문구';
      const pendingCopy = '저장 전 편집 합성 문구';
      const draftVersion = text(editor, '초안 버전 4');
      const recentPublication = text(editor, '최근 확인한 게시본 3번');
      const historyPath = ADMIN_PAGE + '/publications?page=0&size=20';
      const restorationPath = ADMIN_PAGE + '/publications/2/restoration';
      const review = button(editor, '2번 게시본 복원 검토');
      const confirm = button(editor, '2번 게시본을 초안으로 복원');
      const publish = button(editor, '초안 4번 게시');
      const reread = button(editor, '최신 초안 조회');
      const apply = button(editor, '최신 초안 적용');
      const heading = editor.getByRole('heading', { name: '게시 및 복원', exact: true });
      const requestLog = [];
      editor.on('request', (request) => {
        const url = new URL(request.url());
        if (
          url.origin === admin.origin &&
          (url.pathname === ADMIN_PAGE || url.pathname.startsWith(ADMIN_PAGE + '/'))
        ) {
          requestLog.push([request.method(), url.pathname + url.search]);
        }
      });

      await createDraft(editor, admin.origin, 201);
      await editor.waitForURL(admin.origin + EDITOR);
      await text(editor, '초안 버전 1').waitFor();
      await addBlock(editor, '텍스트');
      for (const [version, copy] of [
        [2, sourceCopy],
        [3, publishedCopy],
        [4, draftCopy],
      ]) {
        await intro.fill(copy);
        await button(editor, '초안 저장').click();
        await text(editor, `초안 버전 ${version}`).waitFor();
        if (version < 4) {
          await button(editor, `초안 ${version}번 게시`).click();
          await text(editor, `최근 확인한 게시본 ${version}번`).waitFor();
        }
      }
      const originalDraft = await shownDocument(editor);
      const published = gateway.readPublished();
      assert.equal(published.version, 3);
      const firstMutation = gateway.mutations.length;

      async function assertPublishedPage() {
        for (const { lang, path } of LOCALES) {
          const firstRead = gateway.publicReads.length;
          assert.equal((await customer.goto(storefront.origin + path)).status(), 200);
          const grid = customer.locator('[data-page-document-grid]');
          await text(grid, publishedCopy).waitFor();
          assert.equal(await grid.innerText(), publishedCopy);
          assert.ok(
            gateway.publicReads
              .slice(firstRead)
              .some(
                (read) =>
                  read.locale === lang &&
                  read.version === published.version &&
                  read.documentJson === published.documentJson,
              ),
          );
        }
      }

      async function readHistory() {
        const [response] = await Promise.all([
          editor.waitForResponse(
            (res) => res.url() === admin.origin + historyPath && res.request().method() === 'GET',
          ),
          button(editor, '게시 이력 조회').click(),
        ]);
        assert.equal(response.status(), 200);
        assert.deepEqual(
          (await response.json()).dataBody.contents.map(({ version }) => version),
          [3, 2],
        );
      }

      await assertPublishedPage();
      await readHistory();
      await intro.fill(pendingCopy);
      await review.click();
      await confirm.waitFor();
      assert.equal(await confirm.isDisabled(), true);
      assert.equal(await intro.inputValue(), pendingCopy);
      assert.equal(gateway.mutations.length, firstMutation);
      await button(editor, '복원 취소').click();
      await intro.fill(draftCopy);
      await text(editor, '저장되지 않은 편집이 있습니다.').waitFor({ state: 'detached' });

      for (const [status, code, latestVersion] of [
        [404, 'PAGE_DOCUMENT_001', 4],
        [502, 'GATEWAY_005', 5],
      ]) {
        await review.click();
        await confirm.and(editor.locator(':enabled')).waitFor();
        const firstRequest = requestLog.length;
        const [failed] = await Promise.all([
          editor.waitForResponse(
            (res) =>
              res.url() === admin.origin + restorationPath && res.request().method() === 'POST',
          ),
          confirm.click(),
        ]);
        assert.equal(failed.status(), status);
        const failure = await failed.json();
        assert.equal(failure.dataHeader.resultCode, code);
        assert.equal(failure.dataBody, null);
        await text(
          editor,
          '복원 결과를 확인하지 못했습니다. 최신 초안과 게시 이력을 다시 조회해 주세요.',
        ).waitFor();
        await confirm.waitFor({ state: 'detached' });
        await assertFocused(editor, heading);
        await draftVersion.waitFor();
        assert.equal(await intro.inputValue(), draftCopy);
        assert.deepEqual(await shownDocument(editor), originalDraft);
        assert.equal(await intro.isEditable(), false);
        assert.equal(await publish.isDisabled(), true);
        assert.equal(await button(editor, '초안 저장').isDisabled(), true);
        if (status === 404) {
          await review.waitFor({ state: 'detached' });
          await recentPublication.waitFor({ state: 'detached' });
        } else {
          await recentPublication.waitFor();
          assert.equal(await review.isDisabled(), true);
        }
        await assertPublishedPage();
        assert.deepEqual(requestLog.slice(firstRequest), [['POST', restorationPath]]);

        const [latest] = await Promise.all([
          waitForDraftResponse(editor, admin.origin, 'GET'),
          reread.click(),
        ]);
        assert.equal(latest.status(), 200);
        const { dataBody: snapshot } = await latest.json();
        assert.equal(snapshot.version, latestVersion);
        if (status === 404) {
          await text(editor, '최신 초안을 확인했습니다.').waitFor();
          assert.deepEqual(JSON.parse(snapshot.documentJson), originalDraft);
          assert.equal(await intro.isEditable(), true);
        } else {
          await text(editor, '최신 버전 5').waitFor();
          await draftVersion.waitFor();
          assert.equal(await intro.inputValue(), draftCopy);
          assert.deepEqual(await shownDocument(editor), originalDraft);
          assert.equal(await publish.isDisabled(), true);
          assert.equal(JSON.parse(snapshot.documentJson).blocks[0].runs[0].text, sourceCopy);
        }
        await readHistory();
        await recentPublication.waitFor();
        if (status === 502) {
          assert.equal(await review.isDisabled(), true);
          assert.deepEqual(await shownDocument(editor), originalDraft);
          await apply.click();
          await text(editor, '초안 버전 5').waitFor();
          await assertFocused(editor, reread);
          assert.equal(await intro.inputValue(), sourceCopy);
          assert.deepEqual(await shownDocument(editor), JSON.parse(snapshot.documentJson));
        }
        await assertPublishedPage();
        assert.deepEqual(requestLog.slice(firstRequest), [
          ['POST', restorationPath],
          ['GET', ADMIN_PAGE],
          ['GET', historyPath],
        ]);
      }

      const expectedRestoration = {
        method: 'POST',
        path: restorationPath,
        role: 'ADMIN',
        memberId: FIRST_OPERATOR_ID,
        body: { expectedVersion: 4 },
      };
      assert.deepEqual(gateway.mutations.slice(firstMutation), [
        expectedRestoration,
        expectedRestoration,
      ]);
      assert.deepEqual(gateway.readPublished(), published);
    } catch (error) {
      t.diagnostic(admin.logs());
      t.diagnostic(storefront.logs());
      throw error;
    }
  },
);

test(
  '중첩 그룹의 상품과 룩을 추가·편집하고 같은 v1 문서를 공개한다',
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
      const editor = await openPage(t, browser, admin.origin, 'ADMIN');
      await editor.setViewportSize({ width: 390, height: 900 });
      await createDraft(editor, admin.origin, 201);
      await editor.waitForURL(admin.origin + EDITOR);
      await text(editor, '초안 버전 1').waitFor();
      await addBlock(editor, '그룹');
      await addBlock(editor, '그룹', '그룹에 하위 블록 추가');
      const middle = '그룹 하위 블록 2';
      await addBlock(editor, '그룹', middle + '에 하위 블록 추가');
      const deepest = middle + ' 하위 블록 2';
      const menu = deepest + '에 하위 블록 추가';
      await button(editor, menu).press('Enter');
      const options = editor.getByRole('group', { name: '추가할 블록 유형', exact: true });
      assert.deepEqual(await options.getByRole('button').allTextContents(), [
        '상품 참조 추가',
        '룩 참조 추가',
        '여백 추가',
        '히어로 추가',
        '스토리 추가',
        '디테일 추가',
        '추가 취소',
      ]);
      await button(options, '추가 취소').press('Enter');
      await assertFocused(editor, button(editor, menu));

      await addReference(editor, '상품', PRODUCT_NAME, PRODUCT_ID, menu);
      const product = deepest + ' 하위 블록 2';
      const productInput = editor.getByLabel(product + ' 상품 참조 ID', { exact: true });
      await assertFocused(editor, productInput);
      await spanInput(editor, product, '모바일').selectOption('8');
      await addReference(editor, '룩', LOOK_TITLE, LOOK_ID, menu);
      const look = deepest + ' 하위 블록 3';
      const lookInput = editor.getByLabel(look + ' 룩 참조 ID', { exact: true });
      await assertFocused(editor, lookInput);
      await spanInput(editor, look, '모바일').selectOption('4');

      const save = button(editor, '초안 저장');
      await productInput.fill('0');
      await text(editor, '상품 ID 입력 오류를 수정한 뒤 초안을 저장해 주세요.').waitFor();
      assert.equal(await productInput.getAttribute('aria-invalid'), 'true');
      assert.equal(await save.isDisabled(), true);
      assert.equal(gateway.mutations.length, 1);
      await productInput.fill(REPLACEMENT_PRODUCT_ID);
      assert.equal(
        await editor.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
        true,
      );

      await editor.getByLabel(deepest + ' 하위 블록 1 텍스트 1', { exact: true }).fill(GROUP_COPY);
      const group = (children) => ({ type: 'group', desktopSpan: 12, mobileSpan: 12, children });
      const initial = textBlock('새 소개 문구', 12, 12, []);
      const expected = {
        schemaVersion: 1,
        blocks: [
          group([
            initial,
            group([
              initial,
              group([
                textBlock(GROUP_COPY, 12, 12, []),
                {
                  type: 'product',
                  desktopSpan: 6,
                  mobileSpan: 8,
                  productId: REPLACEMENT_PRODUCT_ID,
                },
                { type: 'look', desktopSpan: 6, mobileSpan: 4, lookId: LOOK_ID },
              ]),
            ]),
          ]),
        ],
      };
      assert.deepEqual(await shownDocument(editor), expected);
      const assertBody = async (body) => {
        assert.deepEqual(
          await body.evaluate((node) => {
            const style = getComputedStyle(node);
            return [style.fontSize, style.lineHeight];
          }),
          ['16px', '24px'],
        );
      };
      const preview = editor.getByTestId('grid-preview-grid');
      await assertBody(text(preview, GROUP_COPY));
      await save.click();
      await text(editor, '초안 버전 2').waitFor();
      await editor.reload();
      await text(editor, '초안 버전 2').waitFor();
      assert.equal(await productInput.inputValue(), REPLACEMENT_PRODUCT_ID);
      assert.equal(await lookInput.inputValue(), LOOK_ID);
      assert.deepEqual(await shownDocument(editor), expected);
      assert.deepEqual(gateway.mutations[1].body, {
        expectedVersion: 1,
        title: TITLE,
        documentJson: JSON.stringify(expected),
      });

      const customer = await openPage(t, browser, storefront.origin);
      assert.equal((await customer.goto(storefront.origin + LOCALES[0].path)).status(), 404);
      await button(editor, '초안 2번 게시').click();
      await text(editor, '최근 확인한 게시본 2번').waitFor();
      for (const { lang, path } of LOCALES) {
        for (const { width, field } of SCREENS) {
          await customer.setViewportSize({ width, height: 900 });
          assert.equal((await customer.goto(storefront.origin + path)).status(), 200);
          const canvas = customer.locator('[data-page-document-grid]');
          await assertBody(text(canvas, GROUP_COPY));
          const productBlock = canvas.locator(
            '[data-reference-id="' + REPLACEMENT_PRODUCT_ID + '"]',
          );
          const lookBlock = canvas.locator('[data-reference-id="' + LOOK_ID + '"]');
          const media = [
            productBlock.locator('a > div', {
              has: customer.getByRole('img', { name: REPLACEMENT_PRODUCT_NAME }),
            }),
            lookBlock.locator('[data-reveal="media"]', {
              has: customer.getByRole('img', { name: LOOK_TITLE }),
            }),
          ];
          for (const frame of media) {
            await frame.waitFor();
            assert.equal(
              await frame.evaluate((node) => getComputedStyle(node).borderRadius),
              '0px',
            );
          }
          assert.deepEqual(
            await Promise.all(
              [productBlock, lookBlock].map((block) =>
                block.evaluate((node) => getComputedStyle(node).gridColumnStart),
              ),
            ),
            expected.blocks[0].children[1].children[1].children
              .slice(1)
              .map((block) => 'span ' + block[field]),
          );
          assert.equal(
            await customer.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
            true,
          );
          assert.equal(gateway.publicReads.at(-1).locale, lang);
          assert.equal(gateway.publicReads.at(-1).documentJson, JSON.stringify(expected));
        }
      }
    } catch (error) {
      t.diagnostic(admin.logs() + '\n' + storefront.logs());
      throw error;
    }
  },
);

test(
  '룩 ID 입력 오류와 공개 이미지 실패 때 대체 설명을 확인한다',
  { timeout: 120000 },
  async (t) => {
    const mediaPath = LOOK_MEDIA_PATH;
    const authoredAlt = '합성 룩의 앞모습';
    const caption = '합성 룩 안내 문구';
    let storedAlt = authoredAlt;
    const gateway = await startOperatorCampaignGateway({
      lookImageFor: () => ({ url: mediaPath, altText: storedAlt }),
    });
    t.after(() => gateway.close());
    const [admin, storefront] = await Promise.all([
      launchApp(t, 'admin', gateway.origin),
      launchApp(t, 'storefront', gateway.origin),
    ]);
    const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_EXECUTABLE });
    t.after(() => browser.close());
    try {
      const editor = await openPage(t, browser, admin.origin, 'ADMIN');
      const editorImageReads = [];
      editor.on('request', (request) => {
        if (new URL(request.url()).pathname === mediaPath) editorImageReads.push(request.url());
      });
      await createDraft(editor, admin.origin, 201);
      await editor.waitForURL(admin.origin + EDITOR);
      await text(editor, '초안 버전 1').waitFor();
      await addReference(editor, '룩', LOOK_TITLE, LOOK_ID);
      const field = editor.getByLabel('룩 참조 ID', { exact: true });
      const preview = editor.getByTestId('grid-preview-grid');
      const save = button(editor, '초안 저장');
      await field.fill(admin.origin + mediaPath);
      assert.equal(await field.getAttribute('aria-invalid'), 'true');
      const descriptions = await field.evaluate((node) =>
        node
          .getAttribute('aria-describedby')
          .split(' ')
          .map((id) => node.ownerDocument.getElementById(id)?.textContent.trim()),
      );
      assert.deepEqual(descriptions, [
        '이미지 주소 대신 카탈로그의 숫자 룩 ID를 입력해 주세요.',
        '유효한 룩 ID를 숫자로 입력해 주세요.',
      ]);
      await text(preview, '룩 ID 확인 필요').waitFor();
      assert.equal(await save.isDisabled(), true);
      assert.deepEqual(editorImageReads, []);
      assert.equal(gateway.mutations.length, 1);
      await field.fill(LOOK_ID);
      await text(preview, LOOK_ID).waitFor();
      assert.equal(await field.getAttribute('aria-invalid'), null);

      await addBlock(editor, '텍스트');
      await editor.getByLabel('소개 문구 텍스트 1', { exact: true }).fill(caption);
      const exactDocument = await shownDocument(editor);
      assert.deepEqual(exactDocument.blocks[0], {
        type: 'look',
        desktopSpan: 6,
        mobileSpan: 12,
        lookId: LOOK_ID,
      });
      await save.click();
      await text(editor, '초안 버전 2').waitFor();
      await button(editor, '초안 2번 게시').click();
      await text(editor, '최근 확인한 게시본 2번').waitFor();

      for (const [locale, altText] of [
        [LOCALES[0], authoredAlt],
        [LOCALES[1], authoredAlt],
        [LOCALES[1], null],
      ]) {
        const { lang, path } = locale;
        storedAlt = altText;
        const customer = await openPage(t, browser, storefront.origin);
        const size = lang === 'ko' ? 390 : 1440;
        await customer.setViewportSize({ width: size, height: 900 });
        const imageUrl = storefront.origin + mediaPath;
        let mode = 'valid';
        await customer.route(imageUrl, (route) =>
          mode === 'valid'
            ? route.fulfill({ status: 200, contentType: 'image/png', body: LOOK_PNG })
            : route.fulfill({ status: 404 }),
        );
        const alt = altText ?? LOOK_TITLE;
        const failure =
          lang === 'ko' ? '이미지를 불러오지 못했습니다.' : 'Image could not be loaded.';
        const canvas = customer.locator('[data-page-document-grid]');
        const look = canvas.locator('[data-block-type="look"]');
        const frame = look.locator('[data-reveal="media"]');
        const image = frame.getByRole('img', { name: alt, exact: true });
        assert.equal((await customer.goto(storefront.origin + path)).status(), 200);
        assert.equal(
          await image.evaluate(async (node) => {
            await node.decode();
            return node.naturalWidth;
          }),
          1,
        );
        const before = await frame.boundingBox();
        const savedCaption = text(canvas, caption);
        const captionBefore = await savedCaption.boundingBox();

        mode = 'missing';
        const releaseScripts = Promise.withResolvers();
        const scriptChunk = (url) =>
          url.origin === storefront.origin &&
          url.pathname.startsWith('/_next/static/') &&
          url.pathname.endsWith('.js');
        await customer.route(scriptChunk, async (route) => {
          await releaseScripts.promise;
          await route.fallback();
        });
        try {
          const requestedImage = customer.waitForResponse(imageUrl);
          const requestedScript = customer.waitForRequest((request) =>
            scriptChunk(new URL(request.url())),
          );
          assert.equal(
            (await customer.goto(storefront.origin + path, { waitUntil: 'commit' })).status(),
            200,
          );
          await requestedScript;
          const failedResponse = await requestedImage;
          assert.equal(failedResponse.status(), 404);
          await failedResponse.finished();
          await customer.waitForFunction((src) => {
            const node = Array.from(document.images).find((image) => image.src === src);
            return node?.complete && node.naturalWidth === 0;
          }, imageUrl);
          await image.waitFor({ state: 'attached' });
          assert.equal(await image.getAttribute('alt'), alt);
          assert.equal(await look.getByRole('status').textContent(), '');
        } finally {
          releaseScripts.resolve();
        }
        const result = look.getByRole('status');
        await text(result, failure).waitFor();
        const accessible = await result.ariaSnapshot();
        assert.ok(accessible.includes(alt) && accessible.includes(failure), accessible);
        assert.equal(await image.count(), 0);
        assert.equal(await result.getAttribute('tabindex'), '0');
        assert.deepEqual(await frame.boundingBox(), before);
        assert.deepEqual(await savedCaption.boundingBox(), captionBefore);
        await result.focus();
        await assertFocused(customer, result);
        assert.deepEqual(JSON.parse(gateway.publicReads.at(-1).documentJson), exactDocument);
      }
    } catch (error) {
      t.diagnostic(admin.logs() + '\n' + storefront.logs());
      throw error;
    }
  },
);

test(
  '좁은 미리보기의 룩 참조와 스토리 문구가 공개 그리드 규칙을 따른다',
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
    const story = 'SpringLookbookStory'.repeat(5);
    async function assertStory(grid) {
      const paragraph = grid.locator('[data-block-type="text"] > p').filter({ hasText: story });
      await paragraph.waitFor();
      assert.equal(await paragraph.locator('em').count(), 0);
      assert.equal(await paragraph.locator('strong').textContent(), story);
      const measured = await paragraph.evaluate((node) => {
        const range = document.createRange();
        range.selectNodeContents(node);
        const lines = Array.from(range.getClientRects());
        const { left, right } = node.getBoundingClientRect();
        return {
          lines: new Set(lines.map((line) => line.top)).size,
          contained: lines.every((line) => line.left >= left - 1 && line.right <= right + 1),
        };
      });
      assert.ok(measured.lines > 1 && measured.contained, JSON.stringify(measured));
    }
    async function assertLook(grid) {
      const look = grid.locator('[data-block-type="look"]');
      await look.waitFor();
      assert.deepEqual(
        await look.evaluate((node) => {
          const style = getComputedStyle(node);
          return [style.gridColumnStart, style.overflowX];
        }),
        ['span 1', 'clip'],
      );
      const sideBySide = await look.evaluate((node) => {
        const story = node.previousElementSibling?.getBoundingClientRect();
        const look = node.getBoundingClientRect();
        return story && Math.abs(story.top - look.top) < 1 && story.right <= look.left;
      });
      assert.ok(sideBySide, 'The story and narrow look share a row without overlap');
      return look;
    }
    try {
      const editor = await openPage(t, browser, admin.origin, 'ADMIN');
      await editor.setViewportSize({ width: 390, height: 900 });
      await createDraft(editor, admin.origin, 201);
      await editor.waitForURL(admin.origin + EDITOR);
      await text(editor, '초안 버전 1').waitFor();
      await addBlock(editor, '그룹');
      await spanInput(editor, '그룹', '모바일').selectOption('4');
      const storyField = '그룹 하위 블록 1 텍스트 1';
      await spanInput(editor, '그룹 하위 블록 1', '모바일').selectOption('11');
      await editor.getByLabel(storyField, { exact: true }).fill(story);
      await markControl(editor, storyField + ' 굵게').check();
      await markControl(editor, storyField + ' 기울임').check();
      await addReference(editor, '룩', LOOK_TITLE, LOOK_ID, '그룹에 하위 블록 추가');
      await spanInput(editor, '그룹 하위 블록 2', '모바일').selectOption('1');

      const desktop = button(editor, '768 px');
      const mobile = button(editor, '390 px');
      await desktop.focus();
      await editor.keyboard.press('Enter');
      assert.equal(await desktop.getAttribute('aria-pressed'), 'true');
      await editor.keyboard.press('Tab');
      await assertFocused(editor, mobile);
      await editor.keyboard.press('Space');
      assert.equal(await mobile.getAttribute('aria-pressed'), 'true');
      await assertFocused(editor, mobile);

      const preview = editor.getByTestId('grid-preview-grid');
      await assertStory(preview);
      const reference = text(await assertLook(preview), LOOK_ID);
      await reference.waitFor();
      assert.ok(
        await reference.evaluate((node) => {
          const range = document.createRange();
          range.selectNodeContents(node);
          return new Set(Array.from(range.getClientRects(), (line) => line.top)).size > 1;
        }),
        'The numeric look ID wraps in the narrow preview column',
      );
      assert.equal(
        await editor.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
        true,
      );
      const draft = await shownDocument(editor);
      assert.deepEqual(draft, {
        schemaVersion: 1,
        blocks: [
          {
            type: 'group',
            desktopSpan: 12,
            mobileSpan: 4,
            children: [
              textBlock(story, 12, 11, ['bold', 'italic']),
              { type: 'look', desktopSpan: 6, mobileSpan: 1, lookId: LOOK_ID },
            ],
          },
        ],
      });

      await button(editor, '초안 저장').click();
      await text(editor, '초안 버전 2').waitFor();
      await button(editor, '초안 2번 게시').click();
      await text(editor, '최근 확인한 게시본 2번').waitFor();

      for (const { path, lang } of LOCALES) {
        const customer = await openPage(t, browser, storefront.origin);
        await customer.setViewportSize({ width: 390, height: 900 });
        assert.equal((await customer.goto(storefront.origin + path)).status(), 200);
        const canvas = customer.locator('[data-page-document-grid]');
        await assertStory(canvas);
        const look = await assertLook(canvas);
        assert.equal(await look.getAttribute('data-reference-id'), LOOK_ID);
        const image = look.getByRole('img', { name: LOOK_TITLE, exact: true });
        assert.equal(
          await image.evaluate(async (node) => {
            await node.decode();
            return node.naturalWidth;
          }),
          1,
        );
        assert.equal(
          await customer.evaluate(() => document.documentElement.scrollWidth <= innerWidth),
          true,
        );
        assert.equal(gateway.publicReads.at(-1).locale, lang);
        assert.deepEqual(JSON.parse(gateway.publicReads.at(-1).documentJson), draft);
      }
    } catch (error) {
      t.diagnostic(admin.logs() + '\n' + storefront.logs());
      throw error;
    }
  },
);

test(
  '편집기와 국영문 공개본의 텍스트 간격 및 상품 참조 접근성을 맞춘다',
  { timeout: 120000 },
  async (t) => {
    const document = {
      schemaVersion: 1,
      blocks: [
        textBlock('A simple passage', 12, 12, ['bold', 'italic']),
        textBlock('   ', 12, 12, []),
        {
          type: 'group',
          desktopSpan: 12,
          mobileSpan: 12,
          children: [textBlock('두 단어', 5, 7, []), textBlock('같은 문단 규칙', 7, 5, [])],
        },
        { type: 'product', desktopSpan: 4, mobileSpan: 6, productId: PRODUCT_ID },
      ],
    };
    const gateway = await startOperatorCampaignGateway({ initialPublishedDocument: document });
    t.after(() => gateway.close());
    const [admin, storefront] = await Promise.all([
      launchApp(t, 'admin', gateway.origin),
      launchApp(t, 'storefront', gateway.origin),
    ]);
    const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_EXECUTABLE });
    t.after(() => browser.close());

    const editor = await openPage(t, browser, admin.origin, 'ADMIN');
    await editor.setViewportSize({ width: 1440, height: 900 });
    assert.equal((await editor.goto(admin.origin + EDITOR)).status(), 200);
    const editorViewport = editor.getByTestId('grid-preview-viewport');
    const preview = editor.getByTestId('grid-preview-grid');
    await text(preview, PRODUCT_ID).waitFor();
    const reference = preview.locator('[data-block-type="product"]');
    await text(reference, '상품').waitFor();
    assert.equal(await reference.locator('a, button, [tabindex]').count(), 0);
    assert.deepEqual(await shownDocument(editor), document);

    const groupGridSelectors = {
      preview: '[data-testid="grid-preview-group-grid"]',
      public: '[data-page-document-lanes]',
    };

    function measure(grid, groupGridSelector) {
      return grid.evaluate((node, groupGridSelector) => {
        const [intro, blank, group, product] = node.children;
        const nested = group.querySelector(groupGridSelector);
        const [left, right] = nested.children;
        const box = (element) => element.getBoundingClientRect();
        const paragraph = intro.querySelector('p');
        const typography = getComputedStyle(paragraph);
        return {
          canvasWidth: box(node).width,
          firstTextInset: box(paragraph).left - box(node).left,
          blankHeight: box(blank).height,
          gapAfterIntro: box(blank).top - box(intro).bottom,
          gapAfterBlank: box(group).top - box(blank).bottom,
          groupTopInset: box(nested).top - box(group).top,
          groupInlineInset: box(nested).left - box(group).left,
          nestedGap: Math.round((box(right).left - box(left).right) * 100) / 100,
          productWidth: box(product).width,
          fontSize: typography.fontSize,
          lineHeight: typography.lineHeight,
          emphasis: paragraph.querySelector('em > strong')?.textContent,
        };
      }, groupGridSelector);
    }

    async function readProductEdges(link) {
      const screenshot = await link.screenshot({ animations: 'disabled', scale: 'css' });
      return link.evaluate(async (_node, png) => {
        const bytes = Uint8Array.from(atob(png), (character) => character.charCodeAt(0));
        const bitmap = await createImageBitmap(new Blob([bytes], { type: 'image/png' }));
        const { width, height } = bitmap;
        const canvas = new OffscreenCanvas(width, height);
        const context = canvas.getContext('2d');
        context.drawImage(bitmap, 0, 0);
        bitmap.close();
        // 캡처 경계는 정수로 반올림되므로 한 픽셀 안쪽에서 초점선을 검사한다.
        return [
          [Math.floor(width / 2), 1],
          [1, 12],
          [width - 2, 12],
        ].map(([x, y]) => Array.from(context.getImageData(x, y, 1, 1).data));
      }, screenshot.toString('base64'));
    }

    try {
      for (const { previewWidth, publicWidth, field } of [
        { previewWidth: 390, publicWidth: 422, field: 'mobileSpan' },
        { previewWidth: 768, publicWidth: 816, field: 'desktopSpan' },
      ]) {
        // 공개 페이지 바깥쪽 16px/24px 여백을 포함해 콘텐츠 캔버스 폭을 동일하게 맞춘다.
        await button(editor, previewWidth + ' px').press('Enter');
        assert.equal((await editorViewport.boundingBox()).width, previewWidth);
        await assertGrid(editor, preview, groupGridSelectors.preview, field, document);
        const editorGeometry = await measure(preview, groupGridSelectors.preview);

        for (const { path, lang } of LOCALES) {
          await t.test(`${lang} ${previewWidth}px 캔버스`, async () => {
            const customer = await openPage(t, browser, storefront.origin);
            await customer.setViewportSize({ width: publicWidth, height: 900 });
            const firstRead = gateway.publicReads.length;
            assert.equal((await customer.goto(storefront.origin + path)).status(), 200);
            const grid = customer.locator('[data-page-document-grid] > [data-page-document-lanes]');
            await text(grid, 'A simple passage').waitFor();
            await assertGrid(customer, grid, groupGridSelectors.public, field, document);
            const publishedGeometry = await measure(grid, groupGridSelectors.public);
            assert.equal(publishedGeometry.canvasWidth, previewWidth);
            assert.equal(publishedGeometry.blankHeight, 0);
            assert.equal(publishedGeometry.gapAfterIntro, 16);
            assert.equal(publishedGeometry.gapAfterBlank, 16);
            assert.equal(publishedGeometry.fontSize, '16px');
            assert.equal(publishedGeometry.lineHeight, '24px');
            assert.equal(publishedGeometry.emphasis, 'A simple passage');
            assert.deepEqual(editorGeometry, publishedGeometry);
            assert.ok(
              gateway.publicReads
                .slice(firstRead)
                .some(
                  (read) => read.locale === lang && read.documentJson === JSON.stringify(document),
                ),
            );
          });
        }
      }

      for (const { path, lang } of LOCALES) {
        await t.test(`${lang} 공개 상품 키보드 초점`, async () => {
          const customer = await openPage(t, browser, storefront.origin);
          await customer.setViewportSize({ width: 390, height: 900 });
          assert.equal((await customer.goto(storefront.origin + path)).status(), 200);
          const product = customer.locator('[data-page-document-grid] [data-block-type="product"]');
          assert.equal(await product.getAttribute('data-reference-id'), PRODUCT_ID);
          const link = product.getByRole('link', { name: new RegExp(PRODUCT_NAME) });
          await link.waitFor();
          assert.equal(
            await link.getAttribute('href'),
            (lang === 'en' ? '/en' : '') + '/products/' + PRODUCT_ID,
          );
          await text(link, lang === 'en' ? '$12.00' : '15,000원').waitFor();
          const beforeFocus = await readProductEdges(link);

          const isFocused = () =>
            link.evaluate((node) => node === node.ownerDocument.activeElement);
          for (let tab = 0; tab < 40 && !(await isFocused()); tab += 1) {
            await customer.keyboard.press('Tab');
          }
          assert.equal(await isFocused(), true);
          assert.equal(await link.evaluate((node) => node.matches(':focus-visible')), true);
          const afterFocus = await readProductEdges(link);
          for (const [index, focusedPixel] of afterFocus.entries()) {
            assert.notDeepEqual(
              focusedPixel,
              beforeFocus[index],
              `상품 미디어 가장자리 ${index + 1}에 키보드 초점선이 보여야 합니다.`,
            );
          }
        });
      }
      assert.deepEqual(gateway.mutations, []);
    } catch (error) {
      t.diagnostic(admin.logs() + '\n' + storefront.logs());
      throw error;
    }
  },
);

test(
  '깊은 그룹의 상품 조회가 실패했다 복구되어도 편집과 공개본을 보존한다',
  { timeout: 120000 },
  async (t) => {
    const before = '공개 합성 상품 앞';
    const after = '공개 합성 상품 뒤';
    const openingCopy = '기존 공개 형제 문구';
    const savedCopy = '저장한 초안 형제 문구';
    const unsavedCopy = '저장 전 형제 편집 문구';
    const group = (children) => ({ type: 'group', desktopSpan: 12, mobileSpan: 12, children });
    const product = (productId) => ({ type: 'product', desktopSpan: 6, mobileSpan: 6, productId });
    const initialPublishedDocument = {
      schemaVersion: 1,
      blocks: [
        group([
          group([
            group([
              textBlock(before, 12, 12, []),
              product(REPLACEMENT_PRODUCT_ID),
              product(PRODUCT_ID),
              textBlock(after, 12, 12, []),
            ]),
            group([textBlock(openingCopy, 12, 12, [])]),
          ]),
        ]),
      ],
    };
    const publishedJson = JSON.stringify(initialPublishedDocument);
    function documentWithSiblingCopy(copy) {
      const document = structuredClone(initialPublishedDocument);
      document.blocks[0].children[0].children[1].children[0].runs[0].text = copy;
      return document;
    }
    const savedDocument = documentWithSiblingCopy(savedCopy);
    const unsavedDocument = documentWithSiblingCopy(unsavedCopy);
    const pendingSiblingId = '4000';
    const first = { productId: PRODUCT_ID, name: PRODUCT_NAME, visible: true };
    const replacement = {
      productId: REPLACEMENT_PRODUCT_ID,
      name: REPLACEMENT_PRODUCT_NAME,
      visible: true,
    };
    const firstPage = [
      first,
      ...Array.from({ length: 19 }, (_, index) => ({
        productId: String(4000 + index),
        name: `합성 목록 상품 ${index + 1}`,
        visible: true,
      })),
    ];
    let adminFailing = true;
    let publicFailing = true;
    const gateway = await startOperatorCampaignGateway({
      initialPublishedDocument,
      adminProductPageFor: ({ page, keyword }) => {
        if (keyword !== '합성') {
          return { contents: [first], page, size: 20, totalElements: 1, totalPages: 1 };
        }
        if (page === 1 && adminFailing) return null;
        return {
          contents: page === 0 ? firstPage : [replacement],
          page,
          size: 20,
          totalElements: 21,
          totalPages: 2,
        };
      },
      publicProductUnavailable: (id) => publicFailing && id === REPLACEMENT_PRODUCT_ID,
    });
    t.after(() => gateway.close());

    const [admin, storefront] = await Promise.all([
      launchApp(t, 'admin', gateway.origin),
      launchApp(t, 'storefront', gateway.origin),
    ]);
    const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_EXECUTABLE });
    t.after(() => browser.close());

    try {
      const editor = await openPage(t, browser, admin.origin, 'ADMIN');
      assert.equal((await editor.goto(admin.origin + EDITOR)).status(), 200);
      await text(editor, '초안 버전 1').waitFor();
      const deep = '그룹 하위 블록 1 하위 블록 1';
      const sibling = '그룹 하위 블록 1 하위 블록 2';
      const siblingText = editor.getByLabel(sibling + ' 하위 블록 1 텍스트 1', { exact: true });
      await siblingText.fill(savedCopy);
      assert.deepEqual(await shownDocument(editor), savedDocument);
      await button(editor, '초안 저장').press('Enter');
      await text(editor, '초안 버전 2').waitFor();
      assert.deepEqual(
        gateway.mutations.map(({ method, path, body }) => [method, path, body]),
        [
          [
            'PUT',
            ADMIN_PAGE,
            { expectedVersion: 1, title: TITLE, documentJson: JSON.stringify(savedDocument) },
          ],
        ],
      );

      await siblingText.fill(unsavedCopy);
      const preview = editor.getByTestId('grid-preview-grid');
      const savedReference = editor.getByLabel(deep + ' 하위 블록 2 상품 참조 ID', { exact: true });
      const assertEditorPreserved = async () => {
        assert.equal(await savedReference.inputValue(), REPLACEMENT_PRODUCT_ID);
        await text(preview, REPLACEMENT_PRODUCT_ID).waitFor();
        await text(preview, unsavedCopy).waitFor();
        assert.deepEqual(await shownDocument(editor), unsavedDocument);
        assert.equal(gateway.mutations.length, 1);
      };

      const customer = await openPage(t, browser, storefront.origin);
      const assertPublished = async (recovered) => {
        for (const { lang, path } of LOCALES) {
          const readStart = gateway.publicReads.length;
          const productReadStart = gateway.publicProductReads.length;
          assert.equal((await customer.goto(storefront.origin + path)).status(), 200);
          const canvas = customer.locator('[data-page-document-grid]');
          const branch = text(canvas, before).locator('../..');
          await branch.waitFor();
          assert.deepEqual(
            await branch.evaluate((node) =>
              Array.from(node.children, (child) => child.dataset.referenceId ?? child.textContent),
            ),
            recovered
              ? [before, REPLACEMENT_PRODUCT_ID, PRODUCT_ID, after]
              : [before, PRODUCT_ID, after],
          );
          await text(canvas, openingCopy).waitFor();
          assert.equal(await text(canvas, savedCopy).count(), 0);
          assert.equal(await text(canvas, unsavedCopy).count(), 0);
          assert.deepEqual(gateway.publicReads.slice(readStart), [
            { locale: lang, version: 1, documentJson: publishedJson },
          ]);
          const productReads = gateway.publicProductReads.slice(productReadStart);
          for (const [productId, status] of [
            [PRODUCT_ID, 200],
            [REPLACEMENT_PRODUCT_ID, recovered ? 200 : 503],
          ]) {
            assert.ok(
              productReads.some(
                (read) =>
                  read.productId === productId && read.locale === lang && read.status === status,
              ),
              `Missing ${lang} product ${productId} response ${status}`,
            );
          }
        }
      };
      await assertPublished(false);

      function catalogResponse(keyword, page, status) {
        return editor.waitForResponse((response) => {
          const url = new URL(response.url());
          return (
            url.origin === admin.origin &&
            url.pathname === '/api/v1/admin/products' &&
            url.searchParams.get('keyword') === keyword &&
            url.searchParams.get('page') === String(page) &&
            response.status() === status
          );
        });
      }
      async function openCatalog(label, keyword, id) {
        const layout = editor.getByRole('group', { name: label + ' 레이아웃', exact: true });
        await button(layout, label + '에 하위 블록 추가').press('Enter');
        await button(layout, '상품 참조 추가').press('Enter');
        const manualId = layout.getByLabel('추가할 상품 ID', { exact: true });
        await manualId.fill(id);
        await button(layout, '상품 목록에서 찾기').press('Enter');
        const catalog = layout.getByRole('region', { name: '상품 카탈로그', exact: true });
        const search = catalog.getByRole('searchbox', { name: '상품명 검색', exact: true });
        await search.fill(keyword);
        await Promise.all([catalogResponse(keyword, 0, 200), search.press('Enter')]);
        await button(catalog, PRODUCT_NAME + ' ID ' + PRODUCT_ID + ' · 공개').waitFor();
        return { catalog, search, manualId };
      }
      const a = await openCatalog(deep, '합성', PRODUCT_ID);
      const b = await openCatalog(sibling, '승인', pendingSiblingId);
      const next = button(a.catalog, '다음 상품 페이지');
      const previous = button(a.catalog, '이전 상품 페이지');
      const alert = a.catalog.getByRole('alert');
      const readStart = gateway.catalogReads.length;

      await next.press('Enter');
      await alert.waitFor();
      assert.match(await alert.textContent(), /불러오지 못했습니다/);
      assert.equal(await b.catalog.getByRole('alert').count(), 0);
      await button(b.catalog, PRODUCT_NAME + ' ID ' + PRODUCT_ID + ' · 공개').waitFor();
      assert.equal(await b.search.inputValue(), '승인');
      assert.equal(await b.manualId.inputValue(), pendingSiblingId);
      assert.equal(await a.manualId.inputValue(), PRODUCT_ID);
      await assertEditorPreserved();

      publicFailing = false;
      await assertPublished(true);
      await alert.waitFor();
      await Promise.all([
        catalogResponse('합성', 1, 503),
        button(a.catalog, '다시 시도').press('Enter'),
      ]);
      await alert.waitFor();
      assert.equal(
        await previous.isVisible(),
        true,
        '실패한 2페이지에서도 이전 페이지로 이동할 수 있어야 합니다.',
      );
      assert.equal(await next.isDisabled(), true);
      await text(a.catalog, '2 페이지').waitFor();
      await previous.press('Enter');
      await assertFocused(editor, a.search);
      await text(a.catalog, '1 페이지').waitFor();
      assert.equal(await alert.count(), 0);
      assert.equal(await a.search.inputValue(), '합성');

      adminFailing = false;
      await next.press('Enter');
      await button(
        a.catalog,
        REPLACEMENT_PRODUCT_NAME + ' ID ' + REPLACEMENT_PRODUCT_ID + ' · 공개',
      ).press('Enter');
      await a.catalog.waitFor({ state: 'hidden' });
      await assertFocused(editor, a.manualId);
      assert.equal(await a.manualId.inputValue(), REPLACEMENT_PRODUCT_ID);
      await button(b.catalog, PRODUCT_NAME + ' ID ' + PRODUCT_ID + ' · 공개').waitFor();
      assert.equal(await b.search.inputValue(), '승인');
      assert.equal(await b.manualId.inputValue(), pendingSiblingId);
      await assertEditorPreserved();

      assert.deepEqual(gateway.catalogReads.slice(readStart), [
        { page: 1, keyword: '합성', status: 503 },
        { page: 1, keyword: '합성', status: 503 },
        { page: 0, keyword: '합성', status: 200 },
        { page: 1, keyword: '합성', status: 200 },
      ]);

      const savedEditor = await openPage(t, browser, admin.origin, 'ADMIN');
      assert.equal((await savedEditor.goto(admin.origin + EDITOR)).status(), 200);
      await text(savedEditor, '초안 버전 2').waitFor();
      assert.deepEqual(await shownDocument(savedEditor), savedDocument);
      assert.equal(gateway.readPublished().documentJson, publishedJson);
      assert.equal(gateway.readPublished().version, 1);
      assert.equal(gateway.mutations.length, 1);
    } catch (error) {
      t.diagnostic(admin.logs() + '\n' + storefront.logs());
      throw error;
    }
  },
);

test(
  '서로 다른 본문과 강조를 저장하고 복원한 뒤 국영문 공개에 반영한다',
  { timeout: 120000 },
  async (t) => {
    const original = {
      schemaVersion: 1,
      blocks: [
        {
          type: 'text',
          desktopSpan: 12,
          mobileSpan: 12,
          runs: [
            { text: '복원할 첫 ', marks: ['italic'] },
            { text: '본문 구절', marks: ['bold', 'italic'] },
          ],
        },
      ],
    };
    const edited = {
      ...original,
      blocks: [
        {
          ...original.blocks[0],
          runs: [
            { text: '새로 쓴 ', marks: ['bold'] },
            { text: '평문 결말', marks: [] },
          ],
        },
      ],
    };
    const originalText = { body: '복원할 첫 본문 구절', bold: '본문 구절', italic: true };
    const editedText = { body: '새로 쓴 평문 결말', bold: '새로 쓴 ', italic: false };
    const gateway = await startOperatorCampaignGateway({ initialPublishedDocument: original });
    t.after(() => gateway.close());
    const [admin, storefront] = await Promise.all([
      launchApp(t, 'admin', gateway.origin),
      launchApp(t, 'storefront', gateway.origin),
    ]);
    const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_EXECUTABLE });
    t.after(() => browser.close());

    async function assertBody(grid, expected) {
      const paragraph = grid.locator('[data-block-type="text"] > p');
      await paragraph.waitFor();
      assert.equal(await paragraph.textContent(), expected.body);
      assert.equal(await paragraph.locator('strong').textContent(), expected.bold);
      if (expected.italic) {
        assert.equal(await paragraph.locator('em').textContent(), expected.body);
        assert.equal(await paragraph.locator('em > strong').textContent(), expected.bold);
      } else {
        assert.equal(await paragraph.locator('em').count(), 0);
      }
    }

    try {
      const editor = await openPage(t, browser, admin.origin, 'ADMIN');
      const customer = await openPage(t, browser, storefront.origin);
      assert.equal((await editor.goto(admin.origin + EDITOR)).status(), 200);
      await text(editor, '초안 버전 1').waitFor();
      const preview = editor
        .getByRole('heading', { name: '미리보기', exact: true })
        .locator('../..')
        .getByTestId('grid-preview-grid');
      await assertBody(preview, originalText);
      const firstLabel = '소개 문구 텍스트 1';
      const secondLabel = '소개 문구 텍스트 2';
      const first = editor.getByLabel(firstLabel, { exact: true });
      const second = editor.getByLabel(secondLabel, { exact: true });
      const save = button(editor, '초안 저장');

      await first.fill('<b>승인되지 않은 HTML</b>');
      assert.equal(await first.getAttribute('aria-invalid'), 'true');
      assert.equal(await save.isDisabled(), true);
      assert.deepEqual(gateway.mutations, []);

      await first.fill(edited.blocks[0].runs[0].text);
      await second.fill(edited.blocks[0].runs[1].text);
      await markControl(editor, firstLabel + ' 기울임').uncheck();
      await markControl(editor, firstLabel + ' 굵게').check();
      await markControl(editor, secondLabel + ' 굵게').uncheck();
      await markControl(editor, secondLabel + ' 기울임').uncheck();
      await assertBody(preview, editedText);
      assert.deepEqual(await shownDocument(editor), edited);

      async function assertPublished(version, document, expected) {
        for (const { path, lang } of LOCALES) {
          const readStart = gateway.publicReads.length;
          assert.equal((await customer.goto(storefront.origin + path)).status(), 200);
          assert.equal(await customer.locator('html').getAttribute('lang'), lang);
          await assertBody(customer.locator('[data-page-document-grid]'), expected);
          assert.deepEqual(gateway.publicReads.slice(readStart), [
            { locale: lang, version, documentJson: JSON.stringify(document) },
          ]);
        }
      }

      await save.press('Enter');
      await text(editor, '초안 버전 2').waitFor();
      await editor.reload();
      await text(editor, '초안 버전 2').waitFor();
      assert.deepEqual(await shownDocument(editor), edited);
      await assertBody(preview, editedText);
      await assertPublished(1, original, originalText);

      await button(editor, '초안 2번 게시').press('Enter');
      await text(editor, '최근 확인한 게시본 2번').waitFor();
      await assertPublished(2, edited, editedText);

      await button(editor, '게시 이력 조회').press('Enter');
      await button(editor, '1번 게시본 복원 검토').press('Enter');
      const review = editor.getByRole('region', {
        name: `1번 게시본 복원 검토 · ${TITLE}`,
        exact: true,
      });
      await assertBody(review.getByTestId('grid-preview-grid'), originalText);
      await assertBody(preview, editedText);
      assert.equal(gateway.mutations.length, 2);

      await button(review, '1번 게시본을 초안으로 복원').press('Enter');
      await text(editor, '초안 버전 3').waitFor();
      await text(editor, '최근 확인한 게시본 2번').waitFor();
      assert.deepEqual(await shownDocument(editor), original);
      await assertBody(preview, originalText);
      await editor.reload();
      await text(editor, '초안 버전 3').waitFor();
      assert.deepEqual(await shownDocument(editor), original);
      assert.equal(await first.inputValue(), original.blocks[0].runs[0].text);
      assert.equal(await second.inputValue(), original.blocks[0].runs[1].text);
      assert.equal(await markControl(editor, firstLabel + ' 굵게').isChecked(), false);
      assert.equal(await markControl(editor, firstLabel + ' 기울임').isChecked(), true);
      assert.equal(await markControl(editor, secondLabel + ' 굵게').isChecked(), true);
      assert.equal(await markControl(editor, secondLabel + ' 기울임').isChecked(), true);
      await assertBody(preview, originalText);
      await assertPublished(2, edited, editedText);

      await button(editor, '초안 3번 게시').press('Enter');
      await text(editor, '최근 확인한 게시본 3번').waitFor();
      await assertPublished(3, original, originalText);

      assert.deepEqual(
        gateway.mutations.map(({ method, path, body }) => [method, path, body]),
        [
          [
            'PUT',
            ADMIN_PAGE,
            { expectedVersion: 1, title: TITLE, documentJson: JSON.stringify(edited) },
          ],
          ['POST', ADMIN_PAGE + '/publication', { expectedVersion: 2 }],
          ['POST', ADMIN_PAGE + '/publications/1/restoration', { expectedVersion: 2 }],
          ['POST', ADMIN_PAGE + '/publication', { expectedVersion: 3 }],
        ],
      );
    } catch (error) {
      t.diagnostic(admin.logs() + '\n' + storefront.logs());
      throw error;
    }
  },
);

test(
  '여백 크기를 바꾼 초안을 저장·재조회하고 게시한 뒤 같은 높이로 표시한다',
  { timeout: 120000 },
  async (t) => {
    const original = {
      schemaVersion: 1,
      blocks: [
        textBlock(INTRO, 12, 12, ['bold']),
        { type: 'look', desktopSpan: 12, mobileSpan: 12, lookId: LOOK_ID },
      ],
    };
    const gateway = await startOperatorCampaignGateway({ initialPublishedDocument: original });
    t.after(() => gateway.close());
    const [admin, storefront] = await Promise.all([
      launchApp(t, 'admin', gateway.origin),
      launchApp(t, 'storefront', gateway.origin),
    ]);
    const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_EXECUTABLE });
    t.after(() => browser.close());

    const spacer = (grid) =>
      grid.locator(':scope > [data-block-type="spacer"] > [aria-hidden="true"]');
    const height = (grid) => spacer(grid).evaluate((node) => node.getBoundingClientRect().height);
    try {
      const editor = await openPage(t, browser, admin.origin, 'ADMIN');
      assert.equal((await editor.goto(admin.origin + EDITOR)).status(), 200);
      await text(editor, '초안 버전 1').waitFor();
      await addBlock(editor, '여백');
      const size = editor.getByRole('combobox', { name: '여백 크기', exact: true });
      const preview = editor.getByTestId('grid-preview-grid');
      assert.equal(await size.inputValue(), 'md');
      for (const [value, pixels] of [
        ['sm', 16],
        ['md', 32],
        ['lg', 48],
      ]) {
        await size.selectOption(value);
        assert.equal(await height(preview), pixels);
      }
      await spanInput(editor, '여백', 'PC').selectOption('8');
      await spanInput(editor, '여백', '모바일').selectOption('12');
      const saved = {
        schemaVersion: 1,
        blocks: [
          ...original.blocks,
          { type: 'spacer', desktopSpan: 8, mobileSpan: 12, size: 'lg' },
        ],
      };
      assert.deepEqual(await shownDocument(editor), saved);
      await button(editor, '초안 저장').click();
      await text(editor, '초안 버전 2').waitFor();
      assert.equal(gateway.mutations[0].method, 'PUT');
      assert.deepEqual(JSON.parse(gateway.mutations[0].body.documentJson), saved);

      await editor.reload();
      await text(editor, '초안 버전 2').waitFor();
      assert.equal(await size.inputValue(), 'lg');
      assert.deepEqual(await shownDocument(editor), saved);
      for (const { width, field } of SCREENS) {
        await editor.setViewportSize({ width, height: 900 });
        await button(editor, width + ' px').click();
        await assertGrid(editor, preview, '[data-testid="grid-preview-group-grid"]', field, saved);
        assert.equal(await height(preview), 48);
      }
      assert.ok(gateway.adminReads.some(({ version }) => version === 2));

      const customer = await openPage(t, browser, storefront.origin);
      const grid = customer.locator('[data-page-document-grid] > [data-page-document-lanes]');
      assert.equal((await customer.goto(storefront.origin + LOCALES[0].path)).status(), 200);
      assert.equal(await spacer(grid).count(), 0);
      assert.deepEqual(JSON.parse(gateway.readPublished().documentJson), original);

      await button(editor, '초안 2번 게시').click();
      await text(editor, '최근 확인한 게시본 2번').waitFor();
      assert.deepEqual(JSON.parse(gateway.readPublished().documentJson), saved);
      for (const { lang, path: publicPath } of LOCALES) {
        for (const { width, field } of SCREENS) {
          await customer.setViewportSize({ width, height: 900 });
          assert.equal((await customer.goto(storefront.origin + publicPath)).status(), 200);
          assert.equal(await customer.locator('html').getAttribute('lang'), lang);
          await assertGrid(customer, grid, '[data-page-document-lanes]', field, saved);
          assert.equal(await height(grid), 48);
          assert.equal(
            await spacer(grid).evaluate((node) => node.textContent === '' && node.tabIndex === -1),
            true,
          );
          assert.equal(await grid.locator('strong').textContent(), INTRO);
          assert.equal(await grid.getByRole('img', { name: LOOK_TITLE }).count(), 1);
        }
      }
    } catch (error) {
      t.diagnostic(admin.logs() + '\n' + storefront.logs());
      throw error;
    }
  },
);

test(
  '히어로를 기존 초안에 추가·저장·재조회하고 국영문과 관리 이미지로 게시한다',
  { timeout: 120000 },
  async (t) => {
    const assetId = '8f6544d8-bd0c-4a83-9668-dd5a84838e2a';
    const alt = { ko: '합성 리넨 사진', en: 'Synthetic linen photo' };
    const image = { assetId, decorative: false, alt };
    const title = { ko: '합성 리넨 기획전', en: 'Synthetic linen campaign' };
    const fallback = '국문만 있는 제목';
    const narrowTitle = '작은 칸';
    const original = {
      schemaVersion: 2,
      blocks: [
        textBlock(INTRO, 6, 12, ['bold']),
        { type: 'look', desktopSpan: 6, mobileSpan: 12, lookId: LOOK_ID },
        { type: 'image', desktopSpan: 6, mobileSpan: 12, ...image },
        { type: 'hero', desktopSpan: 6, mobileSpan: 12, title: { ko: fallback } },
        {
          type: 'group',
          desktopSpan: 6,
          mobileSpan: 6,
          children: [{ type: 'hero', desktopSpan: 2, mobileSpan: 3, title: { ko: narrowTitle } }],
        },
      ],
    };
    const saved = {
      schemaVersion: 2,
      blocks: [...original.blocks, { type: 'hero', desktopSpan: 12, mobileSpan: 12, title, image }],
    };
    let mediaAvailable = true;
    const gateway = await startOperatorCampaignGateway({
      initialPublishedDocument: original,
      pageImageFor: (id, { admin }) =>
        id === assetId && (admin || mediaAvailable) ? LOOK_PNG : null,
    });
    t.after(() => gateway.close());
    const [admin, storefront] = await Promise.all([
      launchApp(t, 'admin', gateway.origin, { ADMIN_PAGE_IMAGE_BLOCK_ENABLED: 'true' }),
      launchApp(t, 'storefront', gateway.origin),
    ]);
    const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_EXECUTABLE });
    t.after(() => browser.close());

    try {
      const editor = await openPage(t, browser, admin.origin, 'ADMIN');
      assert.equal((await editor.goto(admin.origin + EDITOR)).status(), 200);
      await text(editor, '초안 버전 1').waitFor();
      await addBlock(editor, '히어로');
      const ko = editor.getByRole('textbox', { name: '히어로 2 국문 제목', exact: true });
      const en = editor.getByRole('textbox', { name: '히어로 2 영문 제목', exact: true });
      const asset = editor.getByRole('combobox', { name: '히어로 2 이미지', exact: true });
      await ko.fill(title.ko);
      await en.fill(title.en);
      await asset.selectOption(assetId);
      assert.deepEqual(await shownDocument(editor), saved);

      const preview = editor.getByTestId('grid-preview-grid');
      const previewHero = preview
        .locator('[data-page-document-hero]')
        .filter({ hasText: title.ko });
      await previewHero.getByRole('img', { name: alt.ko }).waitFor();
      const language = editor.getByRole('group', { name: '미리보기 언어', exact: true });
      await button(language, '영문').click();
      const englishHero = preview
        .locator('[data-page-document-hero]')
        .filter({ hasText: title.en });
      await englishHero.getByRole('img', { name: alt.en }).waitFor();
      assert.equal(
        await preview.getByRole('heading', { name: fallback }).getAttribute('lang'),
        'ko',
      );
      await button(language, '국문').click();
      await button(editor, '초안 저장').click();
      await text(editor, '초안 버전 2').waitFor();
      assert.deepEqual(JSON.parse(gateway.mutations[0].body.documentJson), saved);

      await editor.reload();
      await text(editor, '초안 버전 2').waitFor();
      assert.equal(await ko.inputValue(), title.ko);
      assert.equal(await en.inputValue(), title.en);
      assert.equal(await asset.inputValue(), assetId);
      for (const { width, field } of SCREENS) {
        await editor.setViewportSize({ width, height: 900 });
        await button(editor, width + ' px').click();
        await assertGrid(editor, preview, '[data-testid="grid-preview-group-grid"]', field, saved);
        await previewHero.getByRole('heading', { name: title.ko, level: 2 }).waitFor();
      }

      const customer = await openPage(t, browser, storefront.origin);
      assert.equal((await customer.goto(storefront.origin + LOCALES[0].path)).status(), 200);
      assert.equal(await customer.getByRole('heading', { name: title.ko }).count(), 0);
      await button(editor, '초안 2번 게시').click();
      await text(editor, '최근 확인한 게시본 2번').waitFor();
      assert.deepEqual(JSON.parse(gateway.readPublished().documentJson), saved);

      const grid = customer.locator('[data-page-document-grid] > [data-page-document-lanes]');
      for (const { lang, path } of LOCALES) {
        for (const { width, field, device } of SCREENS) {
          await customer.setViewportSize({ width, height: 900 });
          assert.equal((await customer.goto(storefront.origin + path)).status(), 200);
          await assertGrid(customer, grid, '[data-page-document-lanes]', field, saved);
          const hero = grid.locator('[data-page-document-hero]').filter({ hasText: title[lang] });
          const heading = hero.getByRole('heading', { name: title[lang], level: 2 });
          const photograph = hero.getByRole('img', { name: alt[lang] });
          await photograph.scrollIntoViewIfNeeded();
          await photograph.evaluate((img) => img.decode());
          assert.equal(await heading.getAttribute('lang'), lang);
          assert.equal(
            await grid.getByRole('heading', { name: fallback }).getAttribute('lang'),
            'ko',
          );
          assert.equal(
            await heading.evaluate((node) => getComputedStyle(node).webkitLineClamp),
            '2',
          );
          const [copy, media] = await Promise.all([
            heading.boundingBox(),
            photograph.boundingBox(),
          ]);
          assert.ok(device === 'PC' ? copy.x + copy.width <= media.x : media.y < copy.y);
          const narrowHeading = grid.getByRole('heading', { name: narrowTitle });
          assert.ok(
            await narrowHeading.evaluate((node) => {
              const cell = node.closest('[data-page-document-hero]').getBoundingClientRect();
              const headingBox = node.getBoundingClientRect();
              return headingBox.width >= cell.width * 0.85 && headingBox.right <= cell.right;
            }),
          );
          assert.equal(await grid.locator('strong').textContent(), INTRO);
          assert.equal(await grid.getByRole('img', { name: LOOK_TITLE }).count(), 1);
        }
      }

      mediaAvailable = false;
      await customer.reload();
      const failedHero = grid.locator('[data-page-document-hero]').filter({ hasText: title.en });
      await failedHero.scrollIntoViewIfNeeded();
      await failedHero.getByText('Image could not be loaded.', { exact: true }).waitFor();
      await failedHero.getByRole('heading', { name: title.en, level: 2 }).waitFor();
      assert.equal(await failedHero.getByText(alt.en, { exact: true }).count(), 1);
      assert.deepEqual(
        gateway.mutations.map(({ method, path }) => [method, path]),
        [
          ['PUT', ADMIN_PAGE],
          ['POST', ADMIN_PAGE + '/publication'],
        ],
      );
    } catch (error) {
      t.diagnostic(admin.logs() + '\n' + storefront.logs());
      throw error;
    }
  },
);

test(
  '스토리 블록은 편집·재조회·게시 뒤 번역 폴백과 이미지 오류에도 본문을 보존한다',
  { timeout: 120000 },
  async (t) => {
    const assetId = '2cd9b4b5-777e-464b-a26a-53332b1be8ec';
    const alt = { ko: '합성 천 견본', en: 'Synthetic fabric swatch' };
    const image = { assetId, decorative: false, alt };
    const title = { ko: '합성 직물 이야기', en: 'Synthetic textile story' };
    const body = { ko: '첫 번째 문단.\n\n두 번째 문단.' };
    const original = {
      schemaVersion: 2,
      blocks: [
        textBlock(INTRO, 6, 12, ['bold']),
        { type: 'image', desktopSpan: 6, mobileSpan: 12, ...image },
      ],
    };
    const saved = {
      ...original,
      blocks: [
        ...original.blocks,
        { type: 'story', desktopSpan: 12, mobileSpan: 12, title, body, image },
      ],
    };
    let assetAvailable = true;
    const gateway = await startOperatorCampaignGateway({
      initialPublishedDocument: original,
      pageImageFor: (id, { admin }) =>
        id === assetId && (admin || assetAvailable) ? LOOK_PNG : null,
    });
    t.after(() => gateway.close());
    const [admin, storefront] = await Promise.all([
      launchApp(t, 'admin', gateway.origin, { ADMIN_PAGE_IMAGE_BLOCK_ENABLED: 'true' }),
      launchApp(t, 'storefront', gateway.origin),
    ]);
    const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_EXECUTABLE });
    t.after(() => browser.close());

    try {
      const editor = await openPage(t, browser, admin.origin, 'ADMIN');
      assert.equal((await editor.goto(admin.origin + EDITOR)).status(), 200);
      await text(editor, '초안 버전 1').waitFor();
      await addBlock(editor, '스토리');
      const save = button(editor, '초안 저장');
      const titleKo = editor.getByRole('textbox', { name: '스토리 국문 제목', exact: true });
      const titleEn = editor.getByRole('textbox', { name: '스토리 영문 제목', exact: true });
      const bodyKo = editor.getByRole('textbox', { name: '스토리 국문 본문', exact: true });
      const bodyEn = editor.getByRole('textbox', { name: '스토리 영문 본문', exact: true });
      const asset = editor.getByRole('combobox', { name: '스토리 이미지', exact: true });
      await titleKo.fill(title.ko);
      assert.equal(await save.isDisabled(), true);
      await bodyKo.fill(body.ko);
      await titleEn.fill(title.en);
      await asset.selectOption(assetId);
      assert.deepEqual(await shownDocument(editor), saved);

      const preview = editor.getByTestId('grid-preview-grid');
      const storyPreview = preview.locator('[data-page-document-story]');
      const language = editor.getByRole('group', { name: '미리보기 언어', exact: true });
      await button(language, '영문').click();
      await storyPreview.getByRole('heading', { name: title.en, level: 2 }).waitFor();
      assert.equal(await storyPreview.locator('p[lang="ko"]').textContent(), body.ko);
      await storyPreview.getByRole('img', { name: alt.en }).waitFor();
      await save.click();
      await text(editor, '초안 버전 2').waitFor();
      assert.deepEqual(JSON.parse(gateway.mutations[0].body.documentJson), saved);

      await editor.reload();
      await text(editor, '초안 버전 2').waitFor();
      assert.equal(await titleKo.inputValue(), title.ko);
      assert.equal(await titleEn.inputValue(), title.en);
      assert.equal(await bodyKo.inputValue(), body.ko);
      assert.equal(await bodyEn.inputValue(), '');
      assert.equal(await asset.inputValue(), assetId);
      for (const { width, field } of SCREENS) {
        await editor.setViewportSize({ width, height: 900 });
        await button(editor, width + ' px').click();
        await assertGrid(editor, preview, '[data-testid="grid-preview-group-grid"]', field, saved);
      }

      const customer = await openPage(t, browser, storefront.origin);
      assert.equal((await customer.goto(storefront.origin + LOCALES[0].path)).status(), 200);
      assert.equal(await customer.locator('[data-page-document-story]').count(), 0);
      await button(editor, '초안 2번 게시').click();
      await text(editor, '최근 확인한 게시본 2번').waitFor();

      const grid = customer.locator('[data-page-document-grid] > [data-page-document-lanes]');
      const story = grid.locator('[data-page-document-story]');
      for (const { lang, path } of LOCALES) {
        for (const { width, device, field } of SCREENS) {
          await customer.setViewportSize({ width, height: 900 });
          assert.equal((await customer.goto(storefront.origin + path)).status(), 200);
          await assertGrid(customer, grid, '[data-page-document-lanes]', field, saved);
          const heading = story.getByRole('heading', { name: title[lang], level: 2 });
          const copy = story.locator('p[lang="ko"]');
          const photo = story.getByRole('img', { name: alt[lang] });
          await photo.scrollIntoViewIfNeeded();
          await photo.evaluate((img) => img.decode());
          assert.equal(await heading.getAttribute('lang'), lang);
          const fontSize = await heading.evaluate((node) =>
            parseFloat(getComputedStyle(node).fontSize),
          );
          assert.ok(device === 'PC' ? fontSize === 48 : fontSize === 28);
          assert.equal(await copy.textContent(), body.ko);
          assert.equal(
            await copy.evaluate((node) => getComputedStyle(node).whiteSpace),
            'pre-line',
          );
          assert.ok((await copy.boundingBox()).y < (await photo.boundingBox()).y);
          assert.equal(await grid.locator('strong').textContent(), INTRO);
        }
      }

      assetAvailable = false;
      await customer.reload();
      await story.scrollIntoViewIfNeeded();
      await story.getByText('Image could not be loaded.', { exact: true }).waitFor();
      await story.getByRole('heading', { name: title.en, level: 2 }).waitFor();
      assert.equal(await story.locator('p[lang="ko"]').textContent(), body.ko);
      assert.deepEqual(
        gateway.mutations.map(({ method, path }) => [method, path]),
        [
          ['PUT', ADMIN_PAGE],
          ['POST', ADMIN_PAGE + '/publication'],
        ],
      );
    } catch (error) {
      t.diagnostic(admin.logs() + '\n' + storefront.logs());
      throw error;
    }
  },
);

test(
  '디테일 블록은 편집·재조회·게시하고 관리 이미지 실패 뒤에도 프레임과 설명을 보존한다',
  { timeout: 120000 },
  async (t) => {
    const assetId = 'b29a2c5b-ba08-4339-b03e-429dfc74f60e';
    const alt = { ko: '합성 자수 확대 사진', en: 'Synthetic embroidery close-up' };
    const image = { assetId, decorative: false, alt };
    const title = { ko: '합성 자수 제작' };
    const body = {
      ko: '실을 겹쳐 놓습니다.\n표면을 다듬습니다.',
      en: 'Layer the threads.\nFinish the surface.',
    };
    const original = {
      schemaVersion: 2,
      blocks: [
        textBlock(INTRO, 6, 12, ['bold']),
        { type: 'image', desktopSpan: 6, mobileSpan: 12, ...image },
      ],
    };
    const saved = {
      ...original,
      blocks: [
        ...original.blocks,
        { type: 'detail', desktopSpan: 12, mobileSpan: 12, title, body, image },
      ],
    };
    let assetAvailable = true;
    const gateway = await startOperatorCampaignGateway({
      initialPublishedDocument: original,
      pageImageFor: (id, { admin }) =>
        id === assetId && (admin || assetAvailable) ? LOOK_PNG : null,
    });
    t.after(() => gateway.close());
    const [admin, storefront] = await Promise.all([
      launchApp(t, 'admin', gateway.origin, { ADMIN_PAGE_IMAGE_BLOCK_ENABLED: 'true' }),
      launchApp(t, 'storefront', gateway.origin),
    ]);
    const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_EXECUTABLE });
    t.after(() => browser.close());

    try {
      const editor = await openPage(t, browser, admin.origin, 'ADMIN');
      assert.equal((await editor.goto(admin.origin + EDITOR)).status(), 200);
      await text(editor, '초안 버전 1').waitFor();
      await addBlock(editor, '디테일');
      const titleKo = editor.getByRole('textbox', { name: '디테일 국문 제목', exact: true });
      const titleEn = editor.getByRole('textbox', { name: '디테일 영문 제목', exact: true });
      const bodyKo = editor.getByRole('textbox', { name: '디테일 국문 본문', exact: true });
      const bodyEn = editor.getByRole('textbox', { name: '디테일 영문 본문', exact: true });
      const asset = editor.getByRole('combobox', { name: '디테일 이미지', exact: true });
      await titleKo.fill(title.ko);
      await bodyKo.fill(body.ko);
      await bodyEn.fill(body.en);
      await asset.selectOption(assetId);
      assert.deepEqual(await shownDocument(editor), saved);

      const preview = editor.getByTestId('grid-preview-grid');
      const previewDetail = preview.locator('[data-page-document-detail]');
      await button(
        editor.getByRole('group', { name: '미리보기 언어', exact: true }),
        '영문',
      ).click();
      assert.equal(
        await previewDetail.getByRole('heading', { name: title.ko }).getAttribute('lang'),
        'ko',
      );
      assert.equal(
        await previewDetail.locator('[data-page-document-detail-copy][lang="en"]').textContent(),
        body.en,
      );
      await previewDetail.getByRole('img', { name: alt.en }).waitFor();

      await button(editor, '초안 저장').click();
      await text(editor, '초안 버전 2').waitFor();
      assert.deepEqual(JSON.parse(gateway.mutations[0].body.documentJson), saved);
      await editor.reload();
      await text(editor, '초안 버전 2').waitFor();
      assert.equal(await titleKo.inputValue(), title.ko);
      assert.equal(await titleEn.inputValue(), '');
      assert.equal(await bodyKo.inputValue(), body.ko);
      assert.equal(await bodyEn.inputValue(), body.en);
      assert.equal(await asset.inputValue(), assetId);
      for (const { width, field } of SCREENS) {
        await editor.setViewportSize({ width, height: 900 });
        await button(editor, width + ' px').click();
        await assertGrid(editor, preview, '[data-testid="grid-preview-group-grid"]', field, saved);
      }

      const customer = await openPage(t, browser, storefront.origin);
      assert.equal((await customer.goto(storefront.origin + LOCALES[0].path)).status(), 200);
      assert.equal(await customer.locator('[data-page-document-detail]').count(), 0);
      await button(editor, '초안 2번 게시').click();
      await text(editor, '최근 확인한 게시본 2번').waitFor();

      const grid = customer.locator('[data-page-document-grid] > [data-page-document-lanes]');
      const detail = grid.locator('[data-page-document-detail]');
      const frame = detail.locator('[data-page-document-detail-media]');
      const copy = detail.locator('[data-page-document-detail-copy]');
      const frameSize = () =>
        frame.evaluate((node) => {
          const { width, height } = node.getBoundingClientRect();
          return { width, height };
        });
      for (const { lang, path } of LOCALES) {
        for (const { width, device, field } of SCREENS) {
          await customer.setViewportSize({ width, height: 950 });
          assert.equal((await customer.goto(storefront.origin + path)).status(), 200);
          await assertGrid(customer, grid, '[data-page-document-lanes]', field, saved);
          const photo = detail.getByRole('img', { name: alt[lang] });
          await photo.scrollIntoViewIfNeeded();
          await photo.evaluate((img) => img.decode());
          assert.equal(
            await detail.getByRole('heading', { name: title.ko }).getAttribute('lang'),
            'ko',
          );
          assert.equal(await copy.getAttribute('lang'), lang);
          assert.equal(await copy.textContent(), body[lang]);
          const [photoBox, copyBox] = await Promise.all([frame.boundingBox(), copy.boundingBox()]);
          assert.ok(Math.abs((photoBox.width * 4) / 3 - photoBox.height) < 1);
          assert.ok(
            device === 'PC'
              ? photoBox.x + photoBox.width <= copyBox.x
              : photoBox.y + photoBox.height <= copyBox.y,
          );
          assert.equal(await grid.locator('strong').textContent(), INTRO);
        }
      }

      const originalFrame = await frameSize();
      assetAvailable = false;
      await customer.reload();
      await frame.scrollIntoViewIfNeeded();
      await frame.getByText('Image could not be loaded.', { exact: true }).waitFor();
      assert.deepEqual(await frameSize(), originalFrame);
      assert.equal(await copy.textContent(), body.en);
      assert.equal(
        await detail.getByRole('heading', { name: title.ko }).getAttribute('lang'),
        'ko',
      );
      assert.deepEqual(
        gateway.mutations.map(({ method, path }) => [method, path]),
        [
          ['PUT', ADMIN_PAGE],
          ['POST', ADMIN_PAGE + '/publication'],
        ],
      );
    } catch (error) {
      t.diagnostic(admin.logs() + '\n' + storefront.logs());
      throw error;
    }
  },
);

test(
  '상품 픽을 그룹으로 저장하고 국영문 공개 페이지에 선택 순서대로 표시한다',
  { timeout: 420000 },
  async (t) => {
    const availability = { code: 'ON_SALE', name: '판매중' };
    const products = [
      { productId: PRODUCT_ID, name: PRODUCT_NAME, visible: true, availability },
      {
        productId: REPLACEMENT_PRODUCT_ID,
        name: REPLACEMENT_PRODUCT_NAME,
        visible: true,
        availability,
      },
    ];
    const ids = [REPLACEMENT_PRODUCT_ID, PRODUCT_ID];
    const expected = {
      schemaVersion: 1,
      blocks: [
        {
          type: 'group',
          desktopSpan: 12,
          mobileSpan: 12,
          children: ids.map((productId) => ({
            type: 'product',
            desktopSpan: 3,
            mobileSpan: 6,
            productId,
          })),
        },
      ],
    };
    const gateway = await startOperatorCampaignGateway({
      initialPublishedDocument: JSON.parse(EMPTY_DOCUMENT),
      adminProductPageFor: () => ({
        contents: products,
        totalPages: 1,
        totalElements: products.length,
      }),
    });
    t.after(() => gateway.close());
    const [admin, storefront] = await Promise.all([
      launchApp(t, 'admin', gateway.origin),
      launchApp(t, 'storefront', gateway.origin),
    ]);
    const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_EXECUTABLE });
    t.after(() => browser.close());

    try {
      const editor = await openPage(t, browser, admin.origin, 'ADMIN');
      editor.setDefaultTimeout(60000);
      assert.equal((await editor.goto(admin.origin + EDITOR)).status(), 200);
      await text(editor, '초안 버전 1').waitFor();
      await button(editor, '블록 추가').press('Enter');
      await button(editor, '상품 픽 추가').press('Enter');
      const search = editor.getByRole('searchbox', { name: '상품 찾기' });
      const addGroup = button(editor, '선택한 상품으로 그룹 추가');
      await assertFocused(editor, search);
      assert.equal(await addGroup.isDisabled(), true);
      await search.press('Enter');
      const first = button(editor, PRODUCT_NAME + ' 넣기');
      await first.click();
      assert.equal(await first.isDisabled(), true);
      await button(editor, REPLACEMENT_PRODUCT_NAME + ' 넣기').click();
      await button(editor, REPLACEMENT_PRODUCT_NAME + ' 위로').press('Enter');
      await addGroup.click();
      await assertFocused(editor, button(editor, '그룹 순서 바꾸기'));
      assert.deepEqual(await shownDocument(editor), expected);

      const preview = editor.getByTestId('grid-preview-grid');
      for (const { width, field } of SCREENS) {
        await button(editor, width + ' px').press('Enter');
        await assertGrid(
          editor,
          preview,
          '[data-testid="grid-preview-group-grid"]',
          field,
          expected,
        );
      }
      await button(editor, '초안 저장').click();
      await text(editor, '초안 버전 2').waitFor();
      assert.deepEqual(gateway.mutations.find(({ method }) => method === 'PUT').body, {
        expectedVersion: 1,
        title: TITLE,
        documentJson: JSON.stringify(expected),
      });
      await editor.reload();
      await text(editor, '초안 버전 2').waitFor();
      assert.deepEqual(await shownDocument(editor), expected);
      for (const [index, id] of ids.entries()) {
        const input = editor.getByLabel(`그룹 하위 블록 ${index + 1} 상품 참조 ID`, {
          exact: true,
        });
        assert.equal(await input.inputValue(), id);
      }

      const customer = await openPage(t, browser, storefront.origin);
      customer.setDefaultTimeout(60000);
      const grid = customer.locator('[data-page-document-grid] > [data-page-document-lanes]');
      const productBlocks = grid.locator('[data-block-type="product"]');
      assert.equal((await customer.goto(storefront.origin + LOCALES[0].path)).status(), 200);
      assert.equal(await productBlocks.count(), 0);
      await button(editor, '초안 2번 게시').click();
      await text(editor, '최근 확인한 게시본 2번').waitFor();
      for (const { lang, path } of LOCALES) {
        for (const { width, field } of SCREENS) {
          await customer.setViewportSize({ width, height: 900 });
          assert.equal((await customer.goto(storefront.origin + path)).status(), 200);
          assert.deepEqual(
            await productBlocks.evaluateAll((blocks) =>
              blocks.map((block) => block.dataset.referenceId),
            ),
            ids,
          );
          assert.deepEqual(
            await productBlocks
              .getByRole('link')
              .evaluateAll((links) => links.map((link) => link.getAttribute('href'))),
            ids.map((id) => (lang === 'en' ? '/en' : '') + '/products/' + id),
          );
          await assertGrid(customer, grid, '[data-page-document-lanes]', field, expected);
        }
      }
    } catch (error) {
      t.diagnostic(admin.logs() + '\n' + storefront.logs());
      throw error;
    }
  },
);
