// From frontend/ on POSIX with Node 24, Corepack, git and tar:
//   corepack pnpm install --frozen-lockfile
//   NODE_PATH=/path/to/external/node_modules CHROMIUM_EXECUTABLE=/path/to/chromium \
//     node --test browser-tests/grid-draft-renderer-contract.test.mjs
// Use external Playwright 1.48+ with its Chromium, or point CHROMIUM_EXECUTABLE at Chromium.
// Only the temporary copy of HEAD receives the fixture routes and the saved draft.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdir, mkdtemp, rm, writeFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import { stripVTControlCharacters } from 'node:util';

const { chromium } = createRequire(import.meta.url)('playwright');
const HOST = 'localhost';
const ADMIN_PATH = '/grid-draft-contract';
const ADMIN_PUBLICATION_PATH = '/grid-product-reference-contract';
const STOREFRONT_PATH = '/grid-draft-contract.test';
const DRAFT_PATH = '/api/v1/admin/pages/9007199254740993';
const PRODUCT_ID = '9007199254740993';
const LOOK_ID = '9223372036854775807';
const GROUP_CHILDREN = [
  { text: '기존 하위 문구', desktopSpan: 5, mobileSpan: 9 },
  { text: '추가한 하위 문구', desktopSpan: 7, mobileSpan: 3 },
];
const GROUP_VIEWPORTS = [
  { width: 1440, device: 'PC', field: 'desktopSpan' },
  { width: 390, device: '모바일', field: 'mobileSpan' },
];

function installWorkspace(scratch) {
  const archive = execFileSync('git', ['archive', 'HEAD', 'frontend'], {
    cwd: join(import.meta.dirname, '../..'),
    maxBuffer: 32 * 1024 * 1024,
    timeout: 15_000,
  });
  execFileSync('tar', ['-xf', '-', '-C', scratch], { input: archive, timeout: 15_000 });
  const frontend = join(scratch, 'frontend');
  execFileSync('corepack', ['pnpm', 'install', '--offline', '--frozen-lockfile'], {
    cwd: frontend,
    env: { ...process.env, CI: '1', COREPACK_ENABLE_NETWORK: '0' },
    stdio: 'inherit',
    timeout: 90_000,
  });
  return frontend;
}

async function installRoute(frontend, app, path, files) {
  const route = join(frontend, 'apps', app, 'src/app', path.slice(1));
  await mkdir(route);
  await Promise.all(
    Object.entries(files).map(([fixture, target]) =>
      cp(join(import.meta.dirname, 'fixtures', fixture), join(route, target)),
    ),
  );
  return route;
}

async function withNext(t, frontend, app, denyOrigin, exercise) {
  const cwd = join(frontend, 'apps', app);
  const child = spawn(
    process.execPath,
    [join(cwd, 'node_modules/next/dist/bin/next'), 'dev', '--hostname', HOST, '--port', '0'],
    {
      cwd,
      detached: true,
      stdio: ['ignore', 'pipe', 'pipe'],
      env: {
        PATH: process.env.PATH,
        NODE_OPTIONS: '--dns-result-order=ipv4first',
        NEXT_PUBLIC_SITE_URL: `http://${HOST}`,
        GATEWAY_URL: denyOrigin,
        NEXT_TELEMETRY_DISABLED: '1',
        FORCE_COLOR: '0',
      },
    },
  );
  const closed = new Promise((resolve) => child.once('close', resolve));
  const timer = new AbortController();
  let output = '';
  const ready = new Promise((resolve, reject) => {
    function append(chunk) {
      output = (output + chunk).slice(-12_000);
      const local = /Local:\s+(http:\/\/localhost:\d+)(?=\s)/.exec(output);
      if (local && output.includes('Ready in')) resolve(local[1]);
    }
    child.stdout.on('data', append);
    child.stderr.on('data', append);
    child.once('error', reject);
    child.once('exit', (code, signal) => reject(new Error(`${app} exited: ${signal ?? code}`)));
  });
  try {
    const origin = await Promise.race([ready, delay(35_000, undefined, { signal: timer.signal })]);
    assert.ok(origin, `${app} did not start in 35 seconds`);
    return await exercise(origin);
  } catch (error) {
    t.diagnostic(stripVTControlCharacters(output));
    throw error;
  } finally {
    timer.abort();
    if (child.pid) {
      // Stop the full Next dev process group, including its compiler workers.
      try {
        process.kill(-child.pid, 'SIGKILL');
      } catch (error) {
        if (error.code !== 'ESRCH') throw error;
      }
    }
    await closed;
  }
}

async function withPage(t, browser, denyOrigin, origin, path, exercise) {
  const { host } = new URL(origin);
  const context = await browser.newContext({
    proxy: { server: denyOrigin, bypass: `<-loopback>,${host}` },
    serviceWorkers: 'block',
    viewport: { width: 1440, height: 900 },
  });
  const errors = [];
  let page;
  try {
    await context.route('**/*', (route) => {
      const { origin: requestOrigin, pathname } = new URL(route.request().url());
      return requestOrigin === origin &&
        (pathname === path || pathname.startsWith('/_next/static/'))
        ? route.continue()
        : route.abort();
    });
    await context.routeWebSocket('**/*', (route) => {
      const url = new URL(route.url());
      if (url.protocol === 'ws:' && url.host === host && url.pathname === '/_next/hmr') {
        route.connectToServer();
      } else {
        route.close();
      }
    });
    page = await context.newPage();
    page.on('pageerror', (error) => errors.push(error.message));
    page.on('console', (message) => {
      if (message.type() === 'error') errors.push(message.text());
    });
    page.on('requestfailed', (request) =>
      errors.push(`${request.failure()?.errorText} ${request.url()}`),
    );
    page.setDefaultTimeout(12_000);
    page.setDefaultNavigationTimeout(45_000);
    return await exercise(page, context);
  } catch (error) {
    if (errors.length) t.diagnostic(errors.join('\n'));
    const body = await page
      ?.locator('body')
      .innerText({ timeout: 1_000 })
      .catch(() => '');
    if (body) t.diagnostic(body.slice(0, 1_000));
    throw error;
  } finally {
    await context.close();
  }
}

async function openSyntheticEditor(page, context, origin, path = ADMIN_PATH) {
  await context.addCookies([
    { name: 'cf_admin_at', value: 'synthetic-grid-draft-test', url: origin, httpOnly: true },
  ]);
  assert.equal((await page.goto(origin + path))?.status(), 200);
  assert.equal(page.url(), origin + path);
  await page.getByText('초안 버전 1', { exact: true }).waitFor();
}

async function tabTo(page, target, key = 'Tab') {
  const focused = target.and(page.locator(':focus'));
  const controls = await page
    .locator('a[href], button, input, select, textarea, summary, [tabindex]')
    .count();
  for (let step = 0; step <= controls && !(await focused.count()); step += 1) {
    await page.keyboard.press(key);
  }
  assert.equal(await focused.count(), 1, `${key} did not focus ${target}`);
}

async function assertKeyboardEditing(page, context, origin) {
  await openSyntheticEditor(page, context, origin);
  const text = (value) => page.getByText(value, { exact: true });
  const button = (name) => page.getByRole('button', { name, exact: true });
  const shownDocument = async () =>
    JSON.parse(await page.getByTestId('grid-preview-document-json').textContent());
  const assertFocused = (locator) => locator.and(page.locator(':focus')).waitFor();
  const status = (label) => text(label).waitFor({ state: 'attached' });
  const add = button('블록 추가');
  const textOption = button('텍스트 추가');
  const intro = button('소개 문구 순서 바꾸기');
  const save = button('초안 저장');
  const initial = await shownDocument();

  await tabTo(page, add);
  await page.keyboard.press('Enter');
  await assertFocused(textOption);
  await page.keyboard.press('Tab');
  await assertFocused(button('샘플 상품 추가'));
  await page.keyboard.press('Escape');
  await assertFocused(add);
  assert.equal(await add.getAttribute('aria-expanded'), 'false');
  assert.deepEqual(await shownDocument(), initial);

  await page.keyboard.press('Tab');
  await assertFocused(intro);
  await page.keyboard.press('Space');
  await status('‘소개 문구’ 블록을 집었습니다.');
  await page.keyboard.press('ArrowDown');
  await status('‘소개 문구’ 블록을 2번째 위치로 이동 중입니다.');
  await page.keyboard.press('Escape');
  await status('‘소개 문구’ 블록 이동을 취소했습니다.');
  await assertFocused(intro);
  assert.deepEqual(await shownDocument(), initial);
  assert.equal(await save.isDisabled(), true);
  assert.deepEqual(
    await page.evaluate(() => window.gridDraftExchanges.map(({ method }) => method)),
    ['GET'],
  );

  await page.keyboard.press('Shift+Tab');
  await assertFocused(add);
  await page.keyboard.press('Enter');
  const start = await intro.boundingBox();
  const target = await button('상품 참조 순서 바꾸기').boundingBox();
  assert.ok(start && target);
  await page.mouse.move(start.x + start.width / 2, start.y + start.height / 2);
  await page.mouse.down();
  await page.mouse.move(target.x + target.width / 2, target.y + target.height / 2, { steps: 8 });
  await status('‘소개 문구’ 블록을 2번째 위치로 이동 중입니다.');
  const introText = page.getByRole('textbox', { name: '소개 문구 텍스트 1', exact: true });
  const childText = page.getByRole('textbox', {
    name: '샘플 그룹 하위 블록 1 텍스트 1',
    exact: true,
  });
  const childSpan = page.getByRole('combobox', {
    name: '샘플 그룹 하위 블록 1 PC 칸 수',
    exact: true,
  });
  const childAdd = button('샘플 그룹에 하위 텍스트 추가');
  const introBold = page.getByRole('checkbox', { name: '소개 문구 텍스트 1 굵게', exact: true });
  const childItalic = page.getByRole('checkbox', {
    name: '샘플 그룹 하위 블록 1 텍스트 1 기울임',
    exact: true,
  });
  assert.equal(await introBold.isDisabled(), true);
  assert.equal(await childItalic.isDisabled(), true);
  assert.equal(await introText.isEditable(), false);
  assert.equal(await childText.isEditable(), false);
  assert.equal(await childSpan.isDisabled(), true);
  assert.equal(await childAdd.isDisabled(), true);
  await page.keyboard.press('Shift+Tab');
  await assertFocused(button('추가 취소'));
  await page.keyboard.press('Escape');
  await status('‘소개 문구’ 블록 이동을 취소했습니다.');
  await page.mouse.up();
  assert.equal(await introBold.isEnabled(), true);
  assert.equal(await childItalic.isEnabled(), true);
  assert.equal(await introText.isEditable(), true);
  assert.equal(await childText.isEditable(), true);
  assert.equal(await childSpan.isEnabled(), true);
  assert.equal(await childAdd.isEnabled(), true);
  assert.deepEqual(await shownDocument(), initial);
  assert.equal(await add.getAttribute('aria-expanded'), 'true');
  await page.keyboard.press('Escape');
  await assertFocused(add);

  // dnd-kit defers removing pointer-drag click suppression for 50 ms after cancellation.
  await delay(50);
  await page.keyboard.press('Space');
  await assertFocused(textOption);
  await page.keyboard.press('Enter');
  const added = button('소개 문구 2 순서 바꾸기');
  await assertFocused(added);
  await status('‘소개 문구 2’ 블록을 5번째에 추가했습니다.');
  const description = () =>
    added.evaluate((element) =>
      element
        .getAttribute('aria-describedby')
        .split(' ')
        .map((id) => element.ownerDocument.getElementById(id)?.textContent.trim())
        .join(' '),
    );
  assert.match(await description(), /Esc로 취소합니다/);
  assert.match(await description(), /5번째 블록, 전체 5개/);
  const appended = await shownDocument();
  assert.deepEqual(appended.blocks.slice(0, -1), initial.blocks);
  const newBlock = {
    type: 'text',
    desktopSpan: 12,
    mobileSpan: 12,
    runs: [{ text: '새 소개 문구', marks: [] }],
  };
  assert.deepEqual(appended.blocks.at(-1), newBlock);

  await page.keyboard.press('Space');
  await status('‘소개 문구 2’ 블록을 집었습니다.');
  assert.equal(await add.getAttribute('aria-disabled'), 'true');
  await page.keyboard.press('ArrowUp');
  await status('‘소개 문구 2’ 블록을 4번째 위치로 이동 중입니다.');
  await page.keyboard.press('Space');
  await status('‘소개 문구 2’ 블록을 4번째로 옮겼습니다.');
  await assertFocused(added);
  assert.match(await description(), /4번째 블록, 전체 5개/);
  const reordered = {
    schemaVersion: 1,
    blocks: [...initial.blocks.slice(0, 3), newBlock, initial.blocks[3]],
  };
  assert.deepEqual(await shownDocument(), reordered);

  const field = page.getByRole('textbox', { name: '소개 문구 2 텍스트 1', exact: true });
  await tabTo(page, field);
  await page.keyboard.press('Control+a');
  await page.keyboard.insertText('<문구>');
  assert.equal(await field.inputValue(), '<문구>');
  assert.equal(await field.getAttribute('aria-invalid'), 'true');
  assert.equal(await save.isDisabled(), true);

  const editedText = '  키보드로 편집한 문구  ';
  await page.keyboard.press('Control+a');
  await page.keyboard.insertText(editedText);
  assert.equal(await field.getAttribute('aria-invalid'), null);
  assert.equal(
    await page.getByTestId('grid-preview-grid').locator('[data-block-key="intro-2"]').textContent(),
    editedText,
  );
  const edited = {
    ...reordered,
    blocks: [
      ...initial.blocks.slice(0, 3),
      { ...newBlock, runs: [{ text: editedText, marks: [] }] },
      initial.blocks[3],
    ],
  };

  await tabTo(page, save, 'Shift+Tab');
  await page.keyboard.press('Enter');
  await text('초안 버전 2').waitFor();
  await tabTo(page, button('최신 초안 조회'));
  await page.keyboard.press('Enter');
  await text('최신 초안을 확인했습니다.').waitFor();
  await page.waitForFunction(() => window.gridDraftExchanges?.length === 3);
  const [read, write, reread] = await page.evaluate(() => window.gridDraftExchanges);
  assert.deepEqual([read.method, write.method, reread.method], ['GET', 'PUT', 'GET']);
  assert.deepEqual(reread.responseBody.dataBody, write.responseBody.dataBody);
  assert.deepEqual(await shownDocument(), edited);
  assert.equal(await field.inputValue(), editedText);
  assert.deepEqual(JSON.parse(write.requestBody), {
    expectedVersion: 1,
    title: read.responseBody.dataBody.title,
    documentJson: JSON.stringify(edited),
  });

  await tabTo(page, button('버전 이력 조회'), 'Shift+Tab');
  await page.keyboard.press('Enter');
  const history = page.getByRole('region', { name: '문서 버전 이력' });
  const previous = history.getByRole('button', { name: '1번 버전 문서 보기' });
  await previous.waitFor();
  await previous.press('Enter');
  await history.getByText('1번 버전 문서 · 페이지 그리드 샘플', { exact: true }).waitFor();
  await history.getByText('저장된 문서 원문', { exact: true }).click();
  assert.equal(await history.locator('pre').textContent(), read.responseBody.dataBody.documentJson);
  assert.deepEqual(await shownDocument(), edited);
  await page.waitForFunction(() => window.gridDraftExchanges?.length === 5);
  const historyRequests = await page.evaluate(() => window.gridDraftExchanges.slice(3));
  assert.deepEqual(
    historyRequests.map(({ method, path }) => [method, path]),
    [
      ['GET', DRAFT_PATH + '/versions?page=0&size=20'],
      ['GET', DRAFT_PATH + '/versions/1'],
    ],
  );
}

async function assertReferenceEditing(
  page,
  context,
  origin,
  { type, name, referenceId, desktopSpan, mobileSpan },
) {
  await openSyntheticEditor(page, context, origin, ADMIN_PUBLICATION_PATH);
  const button = (name) => page.getByRole('button', { name, exact: true });
  const add = button('블록 추가');
  const save = button('초안 저장');
  const reference = page.getByRole('textbox', { name: `${name} 참조 ID`, exact: true });
  const added = page.getByRole('textbox', { name: `추가할 ${name} ID`, exact: true });

  await page.getByText('초안에 블록이 없습니다.', { exact: true }).waitFor();
  await add.click();
  await button(`${name} 참조 추가`).click();
  await added.and(page.locator(':focus')).waitFor();
  assert.equal(await button(`${name} 블록 추가`).isDisabled(), true);
  await added.fill('https://example.invalid/image');
  assert.equal(await added.getAttribute('aria-invalid'), 'true');
  assert.equal(await button(`${name} 블록 추가`).isDisabled(), true);
  await added.press('Escape');
  await add.and(page.locator(':focus')).waitFor();
  await page.getByText('초안에 블록이 없습니다.', { exact: true }).waitFor();

  await add.click();
  await button(`${name} 참조 추가`).click();
  assert.equal(await added.inputValue(), '');
  assert.equal(await added.getAttribute('aria-invalid'), null);
  const picker = button(`${name} 목록에서 찾기`);
  assert.equal(await picker.getAttribute('aria-expanded'), 'false');
  await picker.press('Enter');
  const catalog = page.getByRole('region', { name: `${name} 카탈로그`, exact: true });
  const search = catalog.getByRole('searchbox', {
    name: type === 'product' ? '상품명 검색' : '룩 제목 필터',
  });
  await search.and(page.locator(':focus')).waitFor();
  await search.fill(`합성 ${name}`);
  if (type === 'product') await search.press('Enter');
  else assert.equal(await catalog.getByText('여름 룩', { exact: true }).count(), 0);
  const result = catalog.getByRole('button', {
    name: `합성 ${name} ID ${referenceId} · ${type === 'product' ? '숨김' : '공개'}`,
    exact: true,
  });
  await result.waitFor();
  assert.equal(await catalog.locator('a, img').count(), 0);
  await result.press('Enter');
  await catalog.waitFor({ state: 'detached' });
  await added.and(page.locator(':focus')).waitFor();
  assert.equal(await added.inputValue(), referenceId);
  assert.equal(await save.isDisabled(), true);
  await page.getByText('초안에 블록이 없습니다.', { exact: true }).waitFor();
  assert.deepEqual(
    await page.evaluate(() => window.gridCatalogRequests),
    type === 'product'
      ? [
          '/api/v1/admin/products?sortType=NEWEST&page=0&size=20',
          '/api/v1/admin/products?keyword=%ED%95%A9%EC%84%B1+%EC%83%81%ED%92%88&sortType=NEWEST&page=0&size=20',
        ]
      : ['/api/v1/admin/looks'],
  );
  await added.press('Enter');
  await button(`${name} 참조 순서 바꾸기`).and(page.locator(':focus')).waitFor();
  assert.equal(await reference.inputValue(), referenceId);
  await reference.fill('');
  assert.equal(await save.isDisabled(), true);
  assert.equal(await button('초안 1번 게시').isDisabled(), true);
  await reference.fill(referenceId);
  const span = (label) =>
    page.getByRole('combobox', { name: `${name} 참조 ${label} 칸 수`, exact: true });
  await span('PC').selectOption(String(desktopSpan));
  await span('모바일').selectOption(String(mobileSpan));

  const block = page.getByTestId('grid-preview-grid').locator(`[data-block-type="${type}"]`);
  assert.match(await block.innerText(), new RegExp(referenceId));
  for (const [width, expectedSpan] of [
    [1440, desktopSpan],
    [390, mobileSpan],
  ]) {
    await page.setViewportSize({ width, height: 900 });
    await button(`${width} px`).click();
    const measured = await block.evaluate((node) => ({
      span: getComputedStyle(node).gridColumnStart,
      pageOverflow: document.documentElement.scrollWidth - document.documentElement.clientWidth,
      previewWidth: node.parentElement.parentElement.clientWidth,
    }));
    assert.equal(measured.previewWidth, width);
    assert.equal(measured.span, `span ${expectedSpan}`);
    assert.equal(measured.pageOverflow, 0);
  }
  assert.equal(await block.locator('a, img').count(), 0);
  await save.click();
  await page.getByText('초안 버전 2', { exact: true }).waitFor();
  await button('최신 초안 조회').click();
  await page.getByText('최신 초안을 확인했습니다.', { exact: true }).waitFor();
  await page.waitForFunction(() => window.gridDraftExchanges?.length === 3);
  const [read, write, reread] = await page.evaluate(() => window.gridDraftExchanges);
  const expected = {
    schemaVersion: 1,
    blocks: [{ type, desktopSpan, mobileSpan, [`${type}Id`]: referenceId }],
  };
  assert.deepEqual([read.method, write.method, reread.method], ['GET', 'PUT', 'GET']);
  assert.deepEqual(JSON.parse(write.requestBody), {
    expectedVersion: 1,
    title: read.responseBody.dataBody.title,
    documentJson: JSON.stringify(expected),
  });
  assert.deepEqual(write.responseBody.dataBody, reread.responseBody.dataBody);
  assert.equal(await reference.inputValue(), referenceId);
  assert.equal(await save.isDisabled(), true);
  return reread.responseBody.dataBody.documentJson;
}

async function assertGroupLayoutEditing(page, context, origin) {
  await openSyntheticEditor(page, context, origin, ADMIN_PUBLICATION_PATH);
  const button = (name) => page.getByRole('button', { name, exact: true });
  const text = (value) => page.getByText(value, { exact: true });
  const save = button('초안 저장');
  const reread = button('최신 초안 조회');
  await button('블록 추가').click();
  await button('그룹 추가').click();

  const layout = page.getByRole('group', { name: '그룹 레이아웃', exact: true });
  const add = layout.getByRole('button', { name: '그룹에 하위 텍스트 추가', exact: true });
  await add.press('Enter');
  const field = (index) =>
    layout.getByRole('textbox', { name: `그룹 하위 블록 ${index} 텍스트 1`, exact: true });
  await field(2).and(page.locator(':focus')).waitFor();
  assert.equal(await field(2).inputValue(), '새 소개 문구');
  const span = (index, device) =>
    layout.getByRole('combobox', { name: `그룹 하위 블록 ${index} ${device} 칸 수`, exact: true });
  for (const [index, child] of GROUP_CHILDREN.entries()) {
    await field(index + 1).fill(child.text);
  }

  const viewport = page.getByTestId('grid-preview-viewport');
  const children = viewport
    .getByTestId('grid-preview-group-grid')
    .locator(':scope > [data-block-type]');
  for (const { width, device, field: spanField } of GROUP_VIEWPORTS) {
    await page.setViewportSize({ width, height: 900 });
    for (const [index, child] of GROUP_CHILDREN.entries()) {
      await span(index + 1, device).selectOption(String(child[spanField]));
    }
    await button(`${width} px`).click();
    assert.equal(await viewport.evaluate((node) => node.clientWidth), width);
    await assertGroupChildSpans(children, spanField);
    assert.equal(
      await page.evaluate(
        () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
      ),
      0,
    );
  }

  // Keep the console narrow while switching layouts. The selected PC spans must still apply.
  await page.setViewportSize({ width: 390, height: 900 });
  await button('전체 폭').click();
  await assertGroupChildSpans(children, 'mobileSpan');
  for (const [preset, spanField] of [
    ['1440 px', 'desktopSpan'],
    ['390 px', 'mobileSpan'],
    ['768 px', 'desktopSpan'],
  ]) {
    await button(preset).click();
    await assertGroupChildSpans(children, spanField);
    assert.ok((await viewport.evaluate((node) => node.clientWidth)) <= 390);
    assert.equal(
      await page.evaluate(() => document.documentElement.scrollWidth),
      await page.evaluate(() => document.documentElement.clientWidth),
    );
  }
  assert.deepEqual(
    await page.evaluate(() => window.gridDraftExchanges?.map(({ method }) => method)),
    ['GET'],
  );

  await page.evaluate(() => {
    window.gridRejectNextDraftWrite = true;
  });
  await save.click();
  await text('초안을 저장할 권한이 없습니다. 권한 확인 후 최신 초안을 조회해 주세요.').waitFor();
  assert.equal(await field(2).inputValue(), GROUP_CHILDREN[1].text);
  assert.equal(await field(2).isEditable(), false);
  assert.equal(await span(2, '모바일').inputValue(), '3');
  assert.equal(await span(2, '모바일').isDisabled(), true);
  assert.equal(await add.isDisabled(), true);
  assert.equal(await save.isDisabled(), true);
  await reread.click();
  await text('최신 초안을 확인했습니다.').waitFor();
  assert.equal(await field(2).inputValue(), GROUP_CHILDREN[1].text);
  assert.equal(await field(2).isEditable(), true);
  assert.equal(await span(2, '모바일').inputValue(), '3');
  assert.equal(await add.isEnabled(), true);
  await save.click();
  await text('초안 버전 2').waitFor();
  await reread.click();
  await text('최신 초안을 확인했습니다.').waitFor();

  await page.waitForFunction(() => window.gridDraftExchanges?.length === 5);
  const exchanges = await page.evaluate(() => window.gridDraftExchanges);
  assert.deepEqual(
    exchanges.map(({ method, path, status }) => [method, path, status]),
    [
      ['GET', DRAFT_PATH, 200],
      ['PUT', DRAFT_PATH, 403],
      ['GET', DRAFT_PATH, 200],
      ['PUT', DRAFT_PATH, 200],
      ['GET', DRAFT_PATH, 200],
    ],
  );
  const [initial, failed, recovered, saved, after] = exchanges;
  const expected = {
    schemaVersion: 1,
    blocks: [
      {
        type: 'group',
        desktopSpan: 12,
        mobileSpan: 12,
        children: GROUP_CHILDREN.map(({ text, desktopSpan, mobileSpan }) => ({
          type: 'text',
          desktopSpan,
          mobileSpan,
          runs: [{ text, marks: [] }],
        })),
      },
    ],
  };
  assert.deepEqual(initial.responseBody.dataBody, recovered.responseBody.dataBody);
  assert.equal(failed.requestBody, saved.requestBody);
  assert.deepEqual(JSON.parse(saved.requestBody), {
    expectedVersion: 1,
    title: initial.responseBody.dataBody.title,
    documentJson: JSON.stringify(expected),
  });
  assert.deepEqual(saved.responseBody.dataBody, after.responseBody.dataBody);
  assert.equal(await field(2).inputValue(), GROUP_CHILDREN[1].text);
  assert.equal(await span(2, '모바일').inputValue(), '3');
  assert.equal(await save.isDisabled(), true);
  assert.equal(await button('768 px').getAttribute('aria-pressed'), 'true');
  await assertGroupChildSpans(children, 'desktopSpan');
  return after.responseBody.dataBody.documentJson;
}

async function assertGroupChildSpans(children, field) {
  assert.deepEqual(
    await children.evaluateAll((nodes) =>
      nodes.map((node) => [node.textContent, getComputedStyle(node).gridColumnStart]),
    ),
    GROUP_CHILDREN.map((child) => [child.text, `span ${child[field]}`]),
  );
}

async function assertStorefrontGroup(page, origin) {
  assert.equal((await page.goto(origin + STOREFRONT_PATH))?.status(), 200);
  const children = page.locator(
    '[data-page-document-grid] > [data-page-document-lanes] > [data-block-type="group"] > [data-page-document-lanes] > [data-block-type="text"]',
  );
  await children.first().waitFor();
  for (const { width, field } of GROUP_VIEWPORTS) {
    await page.setViewportSize({ width, height: 900 });
    await assertGroupChildSpans(children, field);
  }
}

async function saveAndRereadDraft(page, context, origin) {
  await openSyntheticEditor(page, context, origin);
  const text = (value) => page.getByText(value, { exact: true });
  const button = (name) => page.getByRole('button', { name, exact: true });
  const select = (name) => page.getByRole('combobox', { name, exact: true });

  await button('상품 참조 위로').click();
  await select('상품 참조 PC 칸 수').selectOption('7');
  await select('상품 참조 모바일 칸 수').selectOption('5');
  await select('소개 문구 PC 칸 수').selectOption('5');
  await select('소개 문구 모바일 칸 수').selectOption('7');
  await button('초안 저장').click();
  await text('초안을 저장했습니다.').waitFor();
  await text('초안 버전 2').waitFor();
  await button('최신 초안 조회').click();
  await text('최신 초안을 확인했습니다.').waitFor();
  assert.equal(await text('초안 버전 2').count(), 1);

  await page.waitForFunction(() => window.gridDraftExchanges?.length === 3);
  const exchanges = await page.evaluate(() => window.gridDraftExchanges);
  assert.deepEqual(
    exchanges.map(({ method, path, status }) => [method, path, status]),
    ['GET', 'PUT', 'GET'].map((method) => [method, DRAFT_PATH, 200]),
  );
  const [initial, save, reread] = exchanges;
  const before = initial.responseBody.dataBody;
  const saved = save.responseBody.dataBody;
  const after = reread.responseBody.dataBody;
  assert.equal(after.version, before.version + 1);
  assert.deepEqual(after, saved);
  assert.deepEqual(JSON.parse(save.requestBody), {
    expectedVersion: before.version,
    title: before.title,
    documentJson: after.documentJson,
  });
  assert.notEqual(after.documentJson, before.documentJson);

  const [intro, product, look, group] = JSON.parse(before.documentJson).blocks;
  assert.deepEqual(
    [intro.type, product.type, look.type, group.type],
    ['text', 'product', 'look', 'group'],
  );
  assert.equal(product.productId, PRODUCT_ID);
  assert.equal(look.lookId, LOOK_ID);
  // #74 v1 rejects unknown block types on write. The saved look is valid v1 data;
  // omitting its synthetic preview exercises the renderer's reference skip.
  assert.deepEqual(JSON.parse(after.documentJson), {
    schemaVersion: 1,
    blocks: [
      { ...product, desktopSpan: 7, mobileSpan: 5 },
      { ...intro, desktopSpan: 5, mobileSpan: 7 },
      look,
      group,
    ],
  });
  return after.documentJson;
}

async function assertStorefrontGrid(page, origin) {
  assert.equal((await page.goto(origin + STOREFRONT_PATH))?.status(), 200);
  assert.equal(page.url(), origin + STOREFRONT_PATH);
  const grid = page.locator('[data-page-document-grid]');
  const blocks = grid.locator(':scope > [data-page-document-lanes] > [data-block-type]');
  await blocks.first().waitFor();
  assert.deepEqual(
    await blocks.evaluateAll((nodes) => nodes.map((node) => node.dataset.blockType)),
    ['product', 'text', 'group'],
  );
  assert.equal(await blocks.first().getAttribute('data-reference-id'), PRODUCT_ID);
  assert.match(await blocks.nth(1).innerText(), /^봄 기획전/);
  const groupBlock = blocks.nth(2);
  assert.match(await groupBlock.innerText(), /좁은 칸의 줄바꿈 예시/);
  assert.deepEqual(
    await groupBlock
      .locator('[data-block-type]')
      .evaluateAll((nodes) =>
        nodes.map((node) => [node.dataset.blockType, node.getAttribute('data-reference-id')]),
      ),
    [
      ['text', null],
      ['group', null],
      ['product', PRODUCT_ID],
    ],
  );
  assert.equal(
    await grid.locator(`[data-block-type="look"], [data-reference-id="${LOOK_ID}"]`).count(),
    0,
  );

  for (const [width, spans, nestedSpans] of [
    [1440, [7, 5, 12], [[4, 8], [6]]],
    [768, [7, 5, 12], [[4, 8], [6]]],
    [390, [5, 7, 12], [[12, 12], [12]]],
  ]) {
    await page.setViewportSize({ width, height: 900 });
    const measured = await grid.evaluate((viewport) => {
      const lanes = viewport.firstElementChild;
      const style = getComputedStyle(lanes);
      const tracks = style.gridTemplateColumns.split(' ').map((track) => parseFloat(track));
      const trackWidth = tracks.reduce((sum, track) => sum + track, 0);
      return {
        width: viewport.getBoundingClientRect().width,
        overflow: viewport.scrollWidth - viewport.clientWidth,
        pageOverflow: document.documentElement.scrollWidth - document.documentElement.clientWidth,
        tracks,
        // columnGap can retain a percentage in its computed value.
        gap: (lanes.getBoundingClientRect().width - trackWidth) / (tracks.length - 1),
        blocks: Array.from(lanes.children, (block) => {
          const { x, y, width } = block.getBoundingClientRect();
          return { span: getComputedStyle(block).gridColumnStart, x, y, width };
        }),
        groups: Array.from(lanes.querySelectorAll('[data-page-document-lanes]'), (group) => ({
          tracks: getComputedStyle(group).gridTemplateColumns.split(' ').length,
          spans: Array.from(group.children, (block) => getComputedStyle(block).gridColumnStart),
        })),
      };
    });
    assert.equal(measured.width, width, `grid width at ${width}px`);
    assert.equal(measured.overflow, 0, `grid horizontal overflow at ${width}px`);
    assert.equal(measured.pageOverflow, 0, `page horizontal overflow at ${width}px`);
    assert.equal(measured.tracks.length, 12, `track count at ${width}px`);
    assert.deepEqual(
      measured.blocks.map(({ span }) => span),
      spans.map((span) => `span ${span}`),
    );
    assert.deepEqual(
      measured.groups,
      nestedSpans.map((group) => ({ tracks: 12, spans: group.map((span) => `span ${span}`) })),
      `nested grid at ${width}px`,
    );
    const [product, text, group] = measured.blocks;
    const productWidth =
      measured.tracks.slice(0, spans[0]).reduce((sum, track) => sum + track, 0) +
      measured.gap * (spans[0] - 1);
    const textWidth =
      measured.tracks.slice(spans[0], spans[0] + spans[1]).reduce((sum, track) => sum + track, 0) +
      measured.gap * (spans[1] - 1);
    assert.ok(Math.abs(product.width - productWidth) < 1, `product width at ${width}px`);
    assert.ok(Math.abs(text.width - textWidth) < 1, `text width at ${width}px`);
    assert.ok(
      Math.abs(text.x - product.x - product.width - measured.gap) < 1,
      `row order at ${width}px`,
    );
    assert.equal(text.y, product.y, `first row alignment at ${width}px`);
    assert.ok(group.y > product.y, `following row at ${width}px`);
    assert.equal(group.width, width, `following group width at ${width}px`);
  }
}

test(
  'admin edits with the keyboard and storefront renders the exact synthetic draft reread after save',
  { timeout: 240_000 },
  async (t) => {
    const scratch = await mkdtemp(join(tmpdir(), 'cf-grid-draft-renderer-'));
    t.after(() => rm(scratch, { recursive: true, force: true, maxRetries: 3 }));
    const frontend = installWorkspace(scratch);
    const gatewayRequests = [];
    const sink = createServer((request, response) => {
      // App gateway calls use origin-form. Browser-level proxy traffic can use absolute URLs.
      if (request.url.startsWith('/')) gatewayRequests.push(`${request.method} ${request.url}`);
      response.writeHead(502).end();
    });
    sink.listen(0, '127.0.0.1');
    await once(sink, 'listening');
    const denyOrigin = `http://127.0.0.1:${sink.address().port}`;
    try {
      const browser = await chromium.launch({
        executablePath: process.env.CHROMIUM_EXECUTABLE,
        proxy: { server: denyOrigin, bypass: '<-loopback>' },
        timeout: 25_000,
      });
      try {
        await installRoute(frontend, 'admin', ADMIN_PATH, {
          'GridDraftEditorPage.tsx': 'page.tsx',
        });
        const publicationRoute = await installRoute(frontend, 'admin', ADMIN_PUBLICATION_PATH, {
          'GridDraftEditorPage.tsx': 'GridDraftEditorPage.tsx',
        });
        await writeFile(
          join(publicationRoute, 'page.tsx'),
          `import GridDraftEditorPage from './GridDraftEditorPage';
export default function Page() { return <GridDraftEditorPage publicationMode />; }
`,
          'utf8',
        );
        let productDocumentJson;
        let groupDocumentJson;
        const documentJson = await withNext(t, frontend, 'admin', denyOrigin, async (origin) => {
          await t.test(
            'admin selects, saves and rereads a product reference at desktop and mobile widths',
            () =>
              withPage(
                t,
                browser,
                denyOrigin,
                origin,
                ADMIN_PUBLICATION_PATH,
                async (page, context) => {
                  productDocumentJson = await assertReferenceEditing(page, context, origin, {
                    type: 'product',
                    name: '상품',
                    referenceId: PRODUCT_ID,
                    desktopSpan: 7,
                    mobileSpan: 10,
                  });
                },
              ),
          );
          await t.test(
            'admin selects, saves and rereads a look reference at desktop and mobile widths',
            () =>
              withPage(t, browser, denyOrigin, origin, ADMIN_PUBLICATION_PATH, (page, context) =>
                assertReferenceEditing(page, context, origin, {
                  type: 'look',
                  name: '룩',
                  referenceId: LOOK_ID,
                  desktopSpan: 4,
                  mobileSpan: 9,
                }),
              ),
          );
          await t.test(
            'admin edits group children at desktop and mobile widths and retains input after a rejected save',
            () =>
              withPage(
                t,
                browser,
                denyOrigin,
                origin,
                ADMIN_PUBLICATION_PATH,
                async (page, context) => {
                  groupDocumentJson = await assertGroupLayoutEditing(page, context, origin);
                },
              ),
          );
          await withPage(t, browser, denyOrigin, origin, ADMIN_PATH, (page, context) =>
            assertKeyboardEditing(page, context, origin),
          );
          return withPage(t, browser, denyOrigin, origin, ADMIN_PATH, (page, context) =>
            saveAndRereadDraft(page, context, origin),
          );
        });
        const storeRoute = await installRoute(frontend, 'storefront', STOREFRONT_PATH, {
          'GridDraftRendererLayout.tsx': 'layout.tsx',
          'GridDraftRendererPage.tsx': 'page.tsx',
        });
        const draftFile = join(storeRoute, 'saved-draft.json');
        await writeFile(draftFile, documentJson, 'utf8');
        await withNext(t, frontend, 'storefront', denyOrigin, async (origin) => {
          await withPage(t, browser, denyOrigin, origin, STOREFRONT_PATH, (page) =>
            assertStorefrontGrid(page, origin),
          );
          if (productDocumentJson) {
            await writeFile(draftFile, productDocumentJson, 'utf8');
            await withPage(t, browser, denyOrigin, origin, STOREFRONT_PATH, async (page) => {
              assert.equal((await page.goto(origin + STOREFRONT_PATH))?.status(), 200);
              const product = page.locator(
                `[data-block-type="product"][data-reference-id="${PRODUCT_ID}"]`,
              );
              await product.locator(`a[href$="/products/${PRODUCT_ID}"]`).first().waitFor();
              assert.equal(
                await page.locator('[data-page-document-lanes] > [data-block-type]').count(),
                1,
              );
            });
          }
          if (groupDocumentJson) {
            await writeFile(draftFile, groupDocumentJson, 'utf8');
            await withPage(t, browser, denyOrigin, origin, STOREFRONT_PATH, (page) =>
              assertStorefrontGroup(page, origin),
            );
          }
        });
        assert.deepEqual(gatewayRequests, []);
      } finally {
        await browser.close();
      }
    } finally {
      await new Promise((resolve) => sink.close(resolve));
    }
  },
);
