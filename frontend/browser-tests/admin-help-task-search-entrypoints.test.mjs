// 루프백용 어드민 standalone을 GATEWAY_URL=http://127.0.0.1:1로 실행한 뒤 frontend/에서 실행한다.
// ADMIN_HELP_TEST_ORIGIN=http://127.0.0.1:3214 node --test browser-tests/admin-help-task-search-entrypoints.test.mjs
// NODE_PATH에서 playwright-core, CHROMIUM_PATH에서 로컬 Chromium을 읽는다.
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { test } from 'node:test';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const origin = new URL(process.env.ADMIN_HELP_TEST_ORIGIN ?? 'http://127.0.0.1:3214');
assert.equal(origin.protocol, 'http:');
assert.equal(origin.hostname, '127.0.0.1');

const onboarding = '/api/v1/admin/onboarding/me';
const shipping = '/api/v1/admin/shipping-policies';
const emptyPage = { contents: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
const guides = new Map([
  ['console', 1],
  ['orders', 2],
  ['shipping-domestic', 1],
]);
const reads = new Map([
  [
    onboarding,
    {
      tours: [...guides].map(([guideKey, guideVersion]) => ({
        guideKey,
        guideVersion,
        status: { code: 'COMPLETED' },
      })),
      tasks: [],
    },
  ],
  ['/api/v1/admin/orders', emptyPage],
  ['/api/v1/admin/support/conversations', emptyPage],
  [`${shipping}/domestic`, null],
  [`${shipping}/domestic/histories`, emptyPage],
  [`${shipping}/international`, null],
  ['/api/v1/admin/notifications', emptyPage],
  ['/api/v1/admin/notifications/unread-count', { count: 0 }],
]);

const help = (page) => page.getByRole('region', { name: '도움말' });
const button = (scope, name) => scope.getByRole('button', { name, exact: true });
const heading = (scope, name) => scope.getByRole('heading', { name, exact: true });

async function search(page, term) {
  await button(page, '도움말').click();
  await button(help(page), '업무별 가이드 찾기').click();
  await help(page).getByRole('searchbox', { name: '업무별 가이드 검색' }).fill(term);
}

async function follow(page, label, path, title = label) {
  const link = help(page).getByRole('link', { name: label, exact: true });
  assert.equal(await link.getAttribute('href'), path);
  await link.click();
  await page.waitForURL(new URL(path, origin).href);
  await help(page).waitFor({ state: 'hidden' });
  await heading(page.getByRole('main'), title).waitFor();
}

async function openExistingTour(page, key, firstStep, patches) {
  const requestFor = (status) =>
    page.waitForRequest(
      (request) =>
        request.url() === new URL(`${onboarding}/tours/${key}`, origin).href &&
        request.method() === 'PATCH' &&
        request.postDataJSON().status === status,
    );

  await button(page, '도움말').click();
  assert.deepEqual(patches, []);
  const [record] = await Promise.all([
    requestFor('NOT_STARTED'),
    button(help(page), '이 화면 안내 다시 보기').click(),
  ]);
  assert.deepEqual(record.postDataJSON(), {
    guideVersion: guides.get(key),
    status: 'NOT_STARTED',
    currentStep: null,
  });
  const step = page.getByRole('dialog', { name: firstStep, exact: true });
  await Promise.all([requestFor('SKIPPED'), button(step, '안내 닫기').click()]);
  await step.waitFor({ state: 'hidden' });
}

test('공통 업무 검색에서 현재 제공되는 안내로 진입한다 (#1411)', { timeout: 60_000 }, async (t) => {
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
  });
  t.after(() => browser.close());

  async function operator(subtest, role, writableGuide) {
    const context = await browser.newContext({ reducedMotion: 'reduce', serviceWorkers: 'block' });
    subtest.after(() => context.close());
    const principal = Buffer.from(JSON.stringify({ sub: '42', role })).toString('base64url');
    await context.addCookies([
      {
        name: 'cf_admin_at',
        value: `e30.${principal}.synthetic`,
        url: origin.origin,
        httpOnly: true,
      },
    ]);
    const blocked = [];
    const patches = [];
    await context.route(/^https?:\/\//, (route) => {
      const request = route.request();
      const { origin: requestOrigin, pathname } = new URL(request.url());
      const method = request.method();
      const respond = (dataBody) =>
        route.fulfill({ json: { dataHeader: { success: true }, dataBody } });
      if (requestOrigin === origin.origin) {
        if (
          writableGuide &&
          method === 'PATCH' &&
          pathname === `${onboarding}/tours/${writableGuide}`
        ) {
          patches.push(request.postDataJSON());
          return respond(null);
        }
        if (method === 'GET') {
          if (!pathname.startsWith('/api/')) return route.continue();
          if (reads.has(pathname)) return respond(reads.get(pathname));
          if (pathname === '/api/v1/admin/notifications/stream')
            return route.fulfill({ contentType: 'text/event-stream', body: ': synthetic\n\n' });
        }
      }
      blocked.push(`${method} ${pathname}`);
      return route.abort();
    });
    const page = await context.newPage();
    page.setDefaultTimeout(10_000);
    subtest.after(() => assert.deepEqual(blocked, []));
    const [onboardingResponse] = await Promise.all([
      page.waitForResponse((response) => response.url() === new URL(onboarding, origin).href),
      page.goto(new URL('/practice', origin).href),
    ]);
    await onboardingResponse.finished();
    return { page, patches };
  }

  await t.test('송장 검색에서 주문 목록의 기존 안내를 시작한다', async (subtest) => {
    const { page, patches } = await operator(subtest, 'OWNER', 'orders');
    await search(page, '송장');
    await follow(page, '주문 목록', '/orders', '주문');
    await page.getByText('아직 주문이 없습니다.').waitFor();
    await openExistingTour(page, 'orders', '주문 찾기', patches);
  });

  await t.test('배송비 검색에서 국내·해외를 구분해 현재 화면의 안내를 연다', async (subtest) => {
    const { page, patches } = await operator(subtest, 'OWNER', 'shipping-domestic');
    await search(page, '배송비');
    await follow(page, '국내 배송비 정책', '/shipping-policies/domestic');
    await heading(page.getByRole('main'), '기본 배송비').waitFor();
    await openExistingTour(page, 'shipping-domestic', '기본 배송비', patches);
    const patchCount = patches.length;
    await search(page, '해외 배송비');
    await follow(page, '해외 배송비 정책', '/shipping-policies/international');
    await heading(page.getByRole('main'), '기본 요금').waitFor();
    await button(page, '도움말').click();
    await heading(help(page), '배송비 정책').waitFor();
    await heading(help(page), '화면의 용도').waitFor();
    assert.equal(patches.length, patchCount);
  });

  await t.test('STAFF는 상담 검색에서 인박스의 화면 내 안내를 직접 시작한다', async (subtest) => {
    const { page } = await operator(subtest, 'STAFF');
    await search(page, '상담');
    await follow(page, '상담 인박스', '/support/conversations');
    await page.getByText('조건에 맞는 상담이 없습니다.').waitFor();
    await page.getByRole('main').getByText('화면 도움말', { exact: true }).click();
    await button(page.getByRole('main'), '투어 시작').click();
    await page.getByRole('dialog', { name: '상태와 담당자로 문의 찾기', exact: true }).waitFor();
  });

  await t.test(
    '운영자 역할을 확인할 수 없으면 세 업무의 링크를 제공하지 않는다',
    async (subtest) => {
      const { page } = await operator(subtest, 'CUSTOMER');
      await search(page, '송장');
      const input = help(page).getByRole('searchbox', { name: '업무별 가이드 검색' });
      for (const term of ['송장', '배송비', '상담']) {
        await input.fill(term);
        await help(page).getByText('찾은 가이드가 없습니다.').waitFor();
        assert.equal(await help(page).getByRole('link').count(), 0, term);
      }
      assert.equal(new URL(page.url()).pathname, '/practice');
    },
  );
});
