// frontend/에서 루프백 어드민 standalone을 실행한 뒤 node --test로 이 파일을 실행한다.
// ADMIN_HELP_TEST_ORIGIN의 기본값은 http://127.0.0.1:3215다. NODE_PATH에서 playwright-core를 읽는다.
// #1420 PDF와 도움말을 연결한 빌드는 PDF 내부 표기를 기대값으로 받아 검증한다.
// ADMIN_HELP_TEST_PDF_VERSION과 ADMIN_HELP_TEST_PDF_BASIS에는 첫 페이지의 전체 표기(라벨과 값)를 넣는다.
// #1448 배포본 값은 '개정판 v1.0'과 '화면 기준 2026-12-09 (develop 93190f09)'다.
// 배포본 검증에는 pdftotext가 필요하다. 두 값이 없으면 미배포 빌드를 검증한다.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { readFile } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { test } from 'node:test';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const origin = new URL(process.env.ADMIN_HELP_TEST_ORIGIN ?? 'http://127.0.0.1:3215');
assert.equal(origin.protocol, 'http:');
assert.equal(origin.hostname, '127.0.0.1');

const name = 'admin-quick-reference-ko.pdf';
const pdf = new URL(`/manuals/${name}`, origin);
const version = process.env.ADMIN_HELP_TEST_PDF_VERSION?.trim();
const basis = process.env.ADMIN_HELP_TEST_PDF_BASIS?.trim();
assert.equal(Boolean(version), Boolean(basis), '개정판과 화면 기준을 함께 지정하세요.');
if (version && basis) assert.notEqual(version, basis, '서로 다른 표기를 지정하세요.');
const onboarding = '/api/v1/admin/onboarding/me';
const helpTrigger = (page) => page.getByRole('button', { name: '도움말', exact: true });
const help = (page) => page.getByRole('region', { name: '도움말' });

async function openHelp(page) {
  const [response] = await Promise.all([
    page.waitForResponse(new URL(onboarding, origin).href),
    page.goto(new URL('/practice', origin).href),
  ]);
  await response.finished();
  await helpTrigger(page).focus();
  await page.keyboard.press('Enter');
  await help(page).waitFor();
}

async function tabTo(page, link) {
  await link.waitFor();
  for (let step = 0; step < 24; step++) {
    await page.keyboard.press('Tab');
    if (await link.evaluate((node) => node === document.activeElement)) return;
  }
  assert.fail('도움말 링크에 Tab으로 포커스를 옮기지 못했습니다.');
}

async function assertNoPdfActions(page) {
  assert.equal(await help(page).locator(`a[href*="${name}"], a[download]`).count(), 0);
  for (const role of ['link', 'button']) {
    assert.equal(
      await help(page)
        .getByRole(role, { name: /빠른 참조|매뉴얼|PDF/ })
        .count(),
      0,
    );
  }
}

async function consoleBrowser(t, role = 'OWNER') {
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
  });
  t.after(() => browser.close());
  const context = await browser.newContext({
    acceptDownloads: true,
    reducedMotion: 'reduce',
    serviceWorkers: 'block',
    viewport: { width: 390, height: 640 },
  });
  const principal = Buffer.from(JSON.stringify({ sub: '42', role })).toString('base64url');
  await context.addCookies([
    {
      name: 'cf_admin_at',
      value: `e30.${principal}.synthetic`,
      url: origin.origin,
      httpOnly: true,
    },
  ]);
  const writes = [];
  t.after(() => assert.deepEqual(writes, []));
  await context.route(/^https?:\/\//, (route) => {
    const request = route.request();
    const url = new URL(request.url());
    if (url.href === pdf.href && request.method() === 'HEAD') return route.continue();
    if (request.method() !== 'GET') {
      writes.push(`${request.method()} ${url.pathname}`);
      return route.abort();
    }
    if (url.origin !== origin.origin) return route.abort();
    const respond = (dataBody) =>
      route.fulfill({ json: { dataHeader: { success: true }, dataBody } });
    if (url.pathname === onboarding) {
      return respond({
        tours: [{ guideKey: 'console', guideVersion: 1, status: { code: 'COMPLETED' } }],
        tasks: [],
      });
    }
    if (url.pathname === '/api/v1/admin/notifications/unread-count') return respond({ count: 0 });
    if (url.pathname === '/api/v1/admin/notifications') {
      return respond({ contents: [], page: 0, size: 20, totalElements: 0, totalPages: 0 });
    }
    if (url.pathname === '/api/v1/admin/notifications/stream') {
      return route.fulfill({ contentType: 'text/event-stream', body: ': synthetic\n\n' });
    }
    return route.continue();
  });
  const page = await context.newPage();
  page.setDefaultTimeout(8_000);
  return { context, page };
}

test(
  '빠른 참조 PDF가 배포되지 않으면 도움말에 PDF 링크를 표시하지 않는다 (#1411)',
  { timeout: 30_000, skip: version ? '배포본이 포함된 빌드' : false },
  async (t) => {
    const { context, page } = await consoleBrowser(t);
    await openHelp(page);

    const response = await context.request.get(pdf.href, { maxRedirects: 0 });
    assert.equal(response.status(), 404);
    await assertNoPdfActions(page);
    await tabTo(page, help(page).getByRole('link', { name: '홈의 시작 체크리스트로 이동' }));
    await page.keyboard.press('Escape');
    await help(page).waitFor({ state: 'hidden' });
    assert.equal(await helpTrigger(page).evaluate((node) => node === document.activeElement), true);
  },
);

test(
  '공개된 PDF는 도움말에서 키보드로 열고 같은 개정판을 내려받을 수 있다 (#1411)',
  { timeout: 30_000, skip: version ? false : '배포본과 개정판 표기 필요' },
  async (t) => {
    const { context, page } = await consoleBrowser(t, 'STAFF');
    await openHelp(page);
    const open = help(page).getByRole('link', { name: '빠른 참조 PDF 열기 (새 탭)' });
    const download = help(page).getByRole('link', { name: '빠른 참조 PDF 다운로드' });
    assert.equal(new URL(await open.getAttribute('href'), origin).href, pdf.href);
    assert.equal(new URL(await download.getAttribute('href'), origin).href, pdf.href);
    assert.equal(await open.getAttribute('download'), null);

    await tabTo(page, open);
    assert.equal(await open.getAttribute('target'), '_blank');
    const [opened, viewer] = await Promise.all([
      context.waitForEvent('response', {
        predicate: (response) =>
          response.url() === pdf.href && response.request().isNavigationRequest(),
        timeout: 8_000,
      }),
      context.waitForEvent('page', { timeout: 8_000 }),
      page.keyboard.press('Enter'),
    ]);
    await viewer.waitForURL(pdf.href, { waitUntil: 'commit', timeout: 8_000 });
    assert.ok(opened.ok(), `PDF 열기 응답 ${opened.status()}`);
    assert.match((await opened.headerValue('content-type')) ?? '', /^application\/pdf(?:;|$)/i);
    assert.doesNotMatch((await opened.headerValue('content-disposition')) ?? '', /^attachment\b/i);

    const filePage = await context.newPage();
    await openHelp(filePage);
    await tabTo(filePage, help(filePage).getByRole('link', { name: '빠른 참조 PDF 다운로드' }));
    const [file] = await Promise.all([
      filePage.waitForEvent('download', { timeout: 8_000 }),
      filePage.keyboard.press('Enter'),
    ]);
    assert.equal(file.suggestedFilename(), name);
    assert.equal(await file.failure(), null);
    assert.equal(new URL(filePage.url()).pathname, '/practice');
    await filePage.keyboard.press('Escape');
    await help(filePage).waitFor({ state: 'hidden' });
    assert.equal(
      await helpTrigger(filePage).evaluate((node) => node === document.activeElement),
      true,
    );
    const path = await file.path();
    const bytes = await readFile(path);
    const published = await context.request.get(pdf.href, { maxRedirects: 0 });
    assert.equal(published.status(), 200);
    assert.equal(bytes.subarray(0, 5).toString('ascii'), '%PDF-');
    assert.ok(bytes.equals(await published.body()), '다운로드와 배포 PDF의 바이트가 다릅니다.');
    const normalize = (text) => text.normalize('NFC').replace(/\s+/g, ' ').trim();
    const text = normalize(
      execFileSync('pdftotext', ['-f', '1', '-l', '1', '-enc', 'UTF-8', path, '-'], {
        encoding: 'utf8',
      }),
    );
    for (const [label, value] of [
      ['개정판', version],
      ['화면 기준', basis],
    ]) {
      const marker = RegExp.escape(normalize(value));
      const exact = new RegExp(
        `(?<![\\p{L}\\p{N}.])${marker}(?![\\p{L}\\p{N}]|\\.\\p{N}|[+-][\\p{L}\\p{N}])`,
        'u',
      );
      assert.ok(exact.test(text), `PDF에서 ${label} 표기를 찾지 못했습니다.`);
    }
  },
);

test(
  '정적 PDF는 공개하며 도움말 링크는 운영자 역할에만 표시한다 (#1411)',
  { timeout: 30_000, skip: version ? false : '배포본과 개정판 표기 필요' },
  async (t) => {
    const { context, page } = await consoleBrowser(t, 'CUSTOMER');
    await openHelp(page);
    await assertNoPdfActions(page);

    await context.clearCookies();
    const response = await context.request.get(new URL('/practice', origin).href, {
      maxRedirects: 0,
    });
    assert.equal(response.status(), 307);
    assert.equal(new URL(response.headers().location, origin).pathname, '/login');
    const published = await context.request.get(pdf.href, { maxRedirects: 0 });
    assert.equal(published.status(), 200);
    assert.match(published.headers()['content-type'], /^application\/pdf(?:;|$)/i);
  },
);
