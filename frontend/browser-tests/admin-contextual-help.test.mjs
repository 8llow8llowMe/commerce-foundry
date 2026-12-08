// frontend/에서 빌드한 어드민을 GATEWAY_URL=http://127.0.0.1:1로 실행한다.
// ADMIN_HELP_TEST_ORIGIN=http://127.0.0.1:3211 node --test browser-tests/admin-contextual-help.test.mjs
// NODE_PATH에서 playwright-core를 읽고 CHROMIUM_PATH의 로컬 브라우저를 사용한다.
// 플래그 ON 시험은 서버와 테스트에 모두 ADMIN_LEGAL_DRAFT_GENERATION_ENABLED=true를 설정한다.
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const origin = new URL(process.env.ADMIN_HELP_TEST_ORIGIN ?? 'http://127.0.0.1:3211');
assert.equal(origin.protocol, 'http:');
assert.equal(origin.hostname, '127.0.0.1');

const ONBOARDING = '/api/v1/admin/onboarding/me';
const CONSOLE = `${ONBOARDING}/tours/console`;
const panel = (page) => page.getByRole('region', { name: '도움말' });
const helpButton = (page) => page.getByRole('button', { name: '도움말', exact: true });
const byButton = (scope, name) => scope.getByRole('button', { name, exact: true });
const byHeading = (scope, name) => scope.getByRole('heading', { name, exact: true });
const byLink = (scope, name) => scope.getByRole('link', { name, exact: true });
async function waitForTourStep(page, name) {
  const dialog = page.getByRole('dialog', { name, exact: true });
  await dialog.waitFor();
  // Driver.js ignores keys while its transition is finishing, even with reduced motion.
  await dialog.evaluate(
    () =>
      new Promise((resolve) => {
        requestAnimationFrame(() => requestAnimationFrame(resolve));
      }),
  );
}

async function openByKeyboard(page) {
  await helpButton(page).focus();
  await page.keyboard.press('Enter');
  await panel(page).waitFor();
}

async function search(page, term) {
  await byButton(panel(page), '업무별 가이드 찾기').click();
  const input = panel(page).getByRole('searchbox', { name: '업무별 가이드 검색' });
  assert.equal(await input.evaluate((element) => element === document.activeElement), true);
  await input.fill(term);
  return input;
}

async function until(predicate) {
  for (let attempt = 0; attempt < 60; attempt++) {
    if (predicate()) return;
    await delay(100);
  }
  assert.fail('Expected fixture observation did not arrive');
}

test('어드민 도움말의 검색·키보드·처음 안내 (#1411)', { timeout: 60_000 }, async (t) => {
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
  });
  t.after(() => browser.close());

  async function syntheticOperator(subtest, role, status) {
    const context = await browser.newContext({
      viewport: { width: 390, height: 640 },
      reducedMotion: 'reduce',
      serviceWorkers: 'block',
    });
    subtest.after(() => context.close());
    const claim = Buffer.from(JSON.stringify({ sub: '42', role })).toString('base64url');
    await context.addCookies([
      { name: 'cf_admin_at', value: `e30.${claim}.synthetic`, url: origin.origin, httpOnly: true },
    ]);

    const patches = [];
    const blocked = [];
    const envelope = (route, dataBody) =>
      route.fulfill({ json: { dataHeader: { success: true }, dataBody } });
    await context.route(/^https?:\/\//, async (route) => {
      const request = route.request();
      const url = new URL(request.url());
      const method = request.method();
      if (url.origin === origin.origin && url.pathname === CONSOLE && method === 'PATCH') {
        const update = request.postDataJSON();
        patches.push(update);
        status = update.status;
        return envelope(route, null);
      }
      if (url.origin === origin.origin && method === 'GET') {
        if (url.pathname === ONBOARDING) {
          return envelope(route, {
            tours: [{ guideKey: 'console', guideVersion: 1, status: { code: status } }],
            tasks: [
              {
                taskKey: 'SHIPPING_POLICY_SAVED',
                storeStatus: { code: 'READY' },
                myStatus: { code: 'NOT_COMPLETED' },
              },
            ],
          });
        }
        if (url.pathname === '/api/v1/admin/support/conversations') {
          return envelope(route, {
            contents: [],
            page: 0,
            size: 20,
            totalElements: 0,
            totalPages: 0,
          });
        }
        return route.continue();
      }
      blocked.push(`${method} ${url.pathname}`);
      return route.abort();
    });
    const page = await context.newPage();
    page.setDefaultTimeout(8000);
    return { page, patches, blocked };
  }

  await t.test('STAFF는 좁은 화면에서 업무 검색·이동·Esc를 사용한다', async (subtest) => {
    const { page, patches, blocked } = await syntheticOperator(subtest, 'STAFF', 'COMPLETED');
    await page.goto(new URL('/practice', origin).href);
    await openByKeyboard(page);
    const current = byHeading(panel(page), '샘플 주문 업무 연습');
    assert.equal(await current.evaluate((element) => element === document.activeElement), true);
    const bounds = await panel(page).boundingBox();
    assert.ok(bounds.x >= 0 && bounds.x + bounds.width <= 390);
    const input = await search(page, '송장');
    assert.equal(await byLink(panel(page), '주문 목록').getAttribute('href'), '/orders');
    await input.fill('배송비');
    assert.equal(
      await byLink(panel(page), '국내 배송비 정책').getAttribute('href'),
      '/shipping-policies/domestic',
    );
    await input.fill('수동 환불 대사');
    await panel(page).getByText('찾은 가이드가 없습니다.').waitFor();
    await page.keyboard.press('Tab');
    await panel(page).waitFor({ state: 'hidden' });
    assert.equal(
      await byButton(page, '계정 메뉴').evaluate((element) => element === document.activeElement),
      true,
    );
    await openByKeyboard(page);
    await search(page, '송장');
    await page.keyboard.press('Escape');
    await panel(page).waitFor({ state: 'hidden' });
    assert.equal(
      await helpButton(page).evaluate((element) => element === document.activeElement),
      true,
    );
    await openByKeyboard(page);
    await search(page, '상담 인박스');
    await page.keyboard.press('Tab');
    assert.equal(
      await byLink(panel(page), '상담 인박스').evaluate(
        (element) => element === document.activeElement,
      ),
      true,
    );
    await page.keyboard.press('Enter');
    await page.waitForURL('**/support/conversations');
    await page.getByText('조건에 맞는 상담이 없습니다.').waitFor();
    await openByKeyboard(page);
    await byHeading(panel(page), '상담 인박스').waitFor();
    assert.deepEqual(patches, []);
    assert.deepEqual(blocked, []);
  });

  const catalogLinks = (scope) =>
    scope
      .getByRole('link')
      .evaluateAll((links) =>
        links.map((link) => ({ label: link.textContent.trim(), href: link.getAttribute('href') })),
      );

  for (const role of ['OWNER', 'MANAGER', 'STAFF']) {
    await t.test(`${role}의 도움말 카탈로그가 실제 메뉴와 일치한다`, async (subtest) => {
      const { page, patches, blocked } = await syntheticOperator(subtest, role, 'COMPLETED');
      await page.goto(new URL('/practice', origin).href);
      const menu = page.getByRole('navigation', { name: '어드민 메뉴' });
      const menuLinks = await catalogLinks(menu);
      const menuPaths = menuLinks.map(({ href }) => href);
      assert.ok(menuPaths.includes('/orders'));
      assert.equal(menuPaths.includes('/analytics'), role === 'OWNER');
      assert.equal(menuPaths.includes('/reports/sales'), role !== 'STAFF');
      assert.equal(menuPaths.includes('/store/legal-documents'), role === 'OWNER');

      await openByKeyboard(page);
      const input = await search(page, '');
      const expected = [...menuLinks];
      if (role === 'OWNER' && process.env.ADMIN_LEGAL_DRAFT_GENERATION_ENABLED === 'true') {
        expected.push({ label: '약관 AI 초안 생성', href: '/store/legal-documents' });
      }
      assert.deepEqual(await catalogLinks(panel(page)), expected);

      await input.fill('약관');
      const expectedLegal = expected.filter(({ href }) => href === '/store/legal-documents');
      assert.deepEqual(await catalogLinks(panel(page)), expectedLegal);
      assert.deepEqual(patches, []);
      assert.deepEqual(blocked, []);
    });
  }

  await t.test('같은 리포트 상세 주소에서 역할에 맞춰 현재 화면 도움말을 연다', async (subtest) => {
    const detail = new URL('/reports/sales/42', origin).href;
    for (const role of ['MANAGER', 'STAFF']) {
      const { page, patches, blocked } = await syntheticOperator(subtest, role, 'COMPLETED');
      await page.goto(detail);
      await openByKeyboard(page);
      assert.equal(page.url(), detail);
      if (role === 'MANAGER') {
        await byHeading(panel(page), '매출 리포트 상세').waitFor();
        await search(page, '매출 리포트');
        assert.deepEqual(await catalogLinks(panel(page)), [
          { label: '매출 리포트', href: '/reports/sales' },
        ]);
        await byLink(panel(page), '매출 리포트').click();
        await page.waitForURL('**/reports/sales');
        await panel(page).waitFor({ state: 'hidden' });
        await openByKeyboard(page);
        await byHeading(panel(page), '매출 리포트').waitFor();
      } else {
        await page.getByRole('main').getByText('이 기능을 사용할 권한이 없습니다.').waitFor();
        await byHeading(panel(page), '현재 화면 도움말').waitFor();
        await panel(page).getByText('이 화면에서 제공하는 도움말이 없습니다.').waitFor();
        await search(page, '매출 리포트');
        await panel(page).getByText('찾은 가이드가 없습니다.').waitFor();
        assert.deepEqual(await catalogLinks(panel(page)), []);
      }
      assert.deepEqual(patches, []);
      assert.deepEqual(blocked, []);
    }
  });

  await t.test(
    '처음 안내를 건너뛰고 키보드로 다시 끝내도 실제 업무 상태가 바뀌지 않는다',
    async (subtest) => {
      const { page, patches, blocked } = await syntheticOperator(subtest, 'OWNER', 'NOT_STARTED');
      await page.goto(new URL('/practice', origin).href);
      const popover = page.locator('.driver-popover');
      await waitForTourStep(page, '어드민에 오신 것을 환영합니다');
      await page.keyboard.press('Escape');
      await popover.waitFor({ state: 'hidden' });
      await until(() => patches.some(({ status }) => status === 'SKIPPED'));

      await openByKeyboard(page);
      await byButton(panel(page), '처음 안내 다시 보기').focus();
      await page.keyboard.press('Enter');
      await waitForTourStep(page, '어드민에 오신 것을 환영합니다');
      await page.keyboard.press('ArrowRight');
      await waitForTourStep(page, '메뉴');
      await page.keyboard.press('ArrowLeft');
      await waitForTourStep(page, '어드민에 오신 것을 환영합니다');
      for (const step of ['메뉴', '알림', '도움말']) {
        await page.keyboard.press('ArrowRight');
        await waitForTourStep(page, step);
      }
      await byButton(popover, '마치기').focus();
      await page.keyboard.press('Enter');
      await popover.waitFor({ state: 'hidden' });
      await until(() => patches.some(({ status }) => status === 'COMPLETED'));
      assert.equal(
        await helpButton(page).evaluate((element) => element === document.activeElement),
        true,
      );
      assert.ok(patches.every(({ guideVersion }) => guideVersion === 1));
      assert.ok(patches.some(({ status }) => status === 'NOT_STARTED'));

      const finished = patches.length;
      await openByKeyboard(page);
      await byLink(panel(page), '홈의 시작 체크리스트로 이동').click();
      await page.waitForURL('**/#start-checklist');
      await page.locator('#start-checklist').getByText('1개 중 0개 완료').waitFor();
      assert.equal(patches.length, finished);
      assert.deepEqual(blocked, []);
    },
  );
});
