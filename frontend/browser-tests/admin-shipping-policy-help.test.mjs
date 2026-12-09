// frontend/에서 빌드한 어드민을 GATEWAY_URL=http://127.0.0.1:1로 실행한다.
// ADMIN_SHIPPING_HELP_TEST_ORIGIN=http://127.0.0.1:3216 node --test browser-tests/admin-shipping-policy-help.test.mjs
// NODE_PATH에서 playwright-core를, CHROMIUM_PATH에서 로컬 Chromium을 읽는다.
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { test } from 'node:test';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const origin = new URL(process.env.ADMIN_SHIPPING_HELP_TEST_ORIGIN ?? 'http://127.0.0.1:3216');
assert.equal(origin.protocol, 'http:');
assert.equal(origin.hostname, '127.0.0.1');

const policies = '/api/v1/admin/shipping-policies';
const onboarding = '/api/v1/admin/onboarding/me';
const domesticProgress = onboarding + '/tours/shipping-domestic';
const emptyPage = { contents: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
const international = {
  shippingPolicyId: '3',
  baseFee: { currency: 'USD', amount: 500 },
  freeShippingThreshold: null,
  customsNotice: null,
  zones: [
    {
      shippingZoneId: '2',
      name: '합성 지역',
      countryCodes: ['CA', 'US'],
      rates: [
        { shippingZoneRateId: '1', maxWeightGrams: 500, fee: { currency: 'USD', amount: 150 } },
      ],
    },
  ],
  version: 0,
  updatedAt: '2026-12-01T03:00:00Z',
};

async function openGuide(page) {
  const main = page.getByRole('main');
  const summary = main.getByText('배송비 정책 도움말', { exact: true });
  await summary.focus();
  await page.keyboard.press('Enter');
  const details = main.locator('details[open]');
  await details.getByText('적용 범위', { exact: true }).waitFor();
  return details;
}

async function openHeaderHelp(page, title) {
  const trigger = page.getByRole('button', { name: '도움말', exact: true });
  await trigger.focus();
  await page.keyboard.press('Enter');
  const panel = page.getByRole('region', { name: '도움말' });
  await panel.getByRole('heading', { name: title, exact: true }).waitFor();
  return panel;
}

function resultLocation(panel) {
  return panel.getByRole('heading', { name: '결과 확인 위치', exact: true }).locator('..');
}

async function step(page, name) {
  const dialog = page.getByRole('dialog', { name, exact: true });
  await dialog.waitFor();
  await dialog.evaluate(
    () => new Promise((done) => requestAnimationFrame(() => requestAnimationFrame(done))),
  );
  return dialog;
}

test('어드민 배송비 정책의 화면 도움말 (#1416)', { timeout: 90_000 }, async (t) => {
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
  });
  t.after(() => browser.close());

  async function scenario(subtest, { role, policy = {}, allowTourReplay = false }) {
    const context = await browser.newContext({
      viewport: { width: 390, height: 700 },
      reducedMotion: 'reduce',
      serviceWorkers: 'block',
    });
    subtest.after(() => context.close());
    const claims = Buffer.from(JSON.stringify({ sub: '42', role })).toString('base64url');
    await context.addCookies([
      { name: 'cf_admin_at', value: `e30.${claims}.synthetic`, url: origin.origin, httpOnly: true },
    ]);

    const writes = [];
    const blocked = [];
    let progress = 'COMPLETED';
    const envelope = (route, dataBody) =>
      route.fulfill({ json: { dataHeader: { success: true }, dataBody } });
    await context.route(/^https?:\/\//, (route) => {
      const { origin: requestOrigin, pathname } = new URL(route.request().url());
      const method = route.request().method();
      if (requestOrigin !== origin.origin) {
        blocked.push(`${method} ${pathname}`);
        return route.abort();
      }
      if (method === 'PATCH' && pathname === domesticProgress && allowTourReplay) {
        const update = route.request().postDataJSON();
        writes.push(update);
        progress = update.status;
        return envelope(route, null);
      }
      if (method !== 'GET') {
        blocked.push(`${method} ${pathname}`);
        return route.abort();
      }
      if (pathname === onboarding)
        return envelope(route, {
          tours: [
            { guideKey: 'console', guideVersion: 1, status: { code: 'COMPLETED' } },
            { guideKey: 'shipping-domestic', guideVersion: 1, status: { code: progress } },
          ],
          tasks: [
            {
              taskKey: 'SHIPPING_POLICY_SAVED',
              storeStatus: { code: 'NOT_READY' },
              myStatus: { code: 'NOT_COMPLETED' },
            },
          ],
        });
      if (pathname === policies + '/domestic/histories') return envelope(route, emptyPage);
      if (pathname.startsWith(policies + '/')) {
        const data = policy[pathname.split('/').at(-1)];
        if (data === 'forbidden')
          return route.fulfill({
            status: 403,
            json: { dataHeader: { success: false, resultCode: 'SECURITY_005' } },
          });
        return envelope(route, data ?? null);
      }
      if (pathname.startsWith('/api/')) return envelope(route, null);
      return route.continue();
    });
    const page = await context.newPage();
    page.setDefaultTimeout(8_000);
    const open = (path) => page.goto(new URL(path, origin).href);
    return { page, open, writes, blocked };
  }

  await t.test(
    '대표 관리자는 미설정 국내 정책 도움말과 기존 v1 체크리스트 투어를 연다',
    async (st) => {
      const { page, open, writes, blocked } = await scenario(st, {
        role: 'OWNER',
        allowTourReplay: true,
      });
      await open('/shipping-policies/domestic');
      const fee = page.getByRole('textbox', { name: '기본 배송비 (원)' });
      await fee.fill('1234');
      const guide = await openGuide(page);
      await guide.getByText(/한국\(KR\)이면 국내 정책/).waitFor();
      await guide.getByText(/대표 관리자는 입력을 확인한 뒤 폼 아래 저장/).waitFor();
      assert.equal(
        await guide.getByRole('link', { name: '주문 목록' }).getAttribute('href'),
        '/orders',
      );
      const panel = await openHeaderHelp(page, '국내 배송비 정책');
      await resultLocation(panel)
        .getByText(/마지막 저장.*변경 이력/)
        .waitFor();
      await panel.getByRole('button', { name: '이 화면 안내 다시 보기', exact: true }).waitFor();
      await page.keyboard.press('Escape');
      await panel.waitFor({ state: 'hidden' });
      assert.equal(await fee.inputValue(), '1234');
      assert.equal(await page.getByRole('dialog').count(), 0);
      assert.deepEqual(writes, []);
      assert.deepEqual(blocked, []);

      await open('/');
      await page.getByText('안내를 끝까지 봤습니다', { exact: true }).waitFor();
      await page.getByText('아직 하지 않음', { exact: true }).waitFor();
      await page.getByRole('button', { name: '국내 배송비 정책 저장 — 안내와 함께 열기' }).click();
      await step(page, '기본 배송비');
      await page.keyboard.press('ArrowRight');
      await step(page, '도서산간 추가 배송비');
      await page.keyboard.press('ArrowRight');
      const result = await step(page, '저장 권한과 결과 확인');
      await result.getByRole('button', { name: '마치기', exact: true }).click();
      await result.waitFor({ state: 'detached' });
      await open('/');
      await page.getByText('안내를 끝까지 봤습니다', { exact: true }).waitFor();
      await page.getByText('아직 하지 않음', { exact: true }).waitFor();
      assert.deepEqual(
        writes.map((update) => [update.guideVersion, update.status]),
        [
          [1, 'NOT_STARTED'],
          [1, 'IN_PROGRESS'],
          [1, 'COMPLETED'],
        ],
      );
      assert.deepEqual(blocked, []);
    },
  );

  await t.test('조회 역할은 해외 현재 정책·국가·무게·판매 조건을 확인한다', async (st) => {
    const { page, open, blocked } = await scenario(st, {
      role: 'MANAGER',
      policy: { international },
    });
    await open('/shipping-policies/international');
    await page.getByText(/마지막 저장/).waitFor();
    const guide = await openGuide(page);
    await guide.getByText(/해외 배송 기능은 배포 설정에서 별도로 관리/).waitFor();
    await guide.getByText(/해외 배송 기능이 켜져 있으면 저장한 관세 안내/).waitFor();
    await guide.getByText(/가장 작은 최대 무게 구간/).waitFor();
    await guide.getByText(/송장 번호는 등록 직후 결과에서 확인/).waitFor();
    await guide.getByText(/첫 설정과 변경 저장은 대표 관리자에게 요청/).waitFor();
    assert.equal(await guide.getByText('금액 입력', { exact: true }).count(), 0);
    assert.equal(await guide.getByRole('button').count(), 0);
    assert.equal(await page.getByRole('heading', { name: '변경 이력' }).count(), 0);
    const panel = await openHeaderHelp(page, '배송비 정책');
    await panel.getByText(/해외 배송.*국가 그룹.*무게 구간/).waitFor();
    await resultLocation(panel)
      .getByText(/마지막 저장.*다시 열면.*현재 정책 값/)
      .waitFor();
    assert.doesNotMatch(await panel.textContent(), /변경 이력/);
    assert.equal(await panel.getByRole('button', { name: '저장', exact: true }).count(), 0);
    assert.equal(await panel.getByRole('button', { name: /^이 화면 안내/ }).count(), 0);
    await page.keyboard.press('Escape');
    await panel.waitFor({ state: 'hidden' });
    assert.deepEqual(blocked, []);
  });

  await t.test(
    '조회 역할이 확인되지 않으면 공통 배송비 도움말과 검색 진입을 숨긴다',
    async (st) => {
      const { page, open, blocked } = await scenario(st, {
        role: 'CUSTOMER',
        policy: { international: 'forbidden' },
      });
      await open('/shipping-policies/international');
      await page.getByText('이 기능을 사용할 권한이 없습니다.', { exact: true }).waitFor();
      const panel = await openHeaderHelp(page, '현재 화면 도움말');
      await panel.getByText('이 화면에서 제공하는 도움말이 없습니다.').waitFor();
      assert.equal(await panel.getByRole('heading', { name: '결과 확인 위치' }).count(), 0);
      await panel.getByRole('button', { name: '업무별 가이드 찾기' }).click();
      await panel.getByRole('searchbox', { name: '업무별 가이드 검색' }).fill('배송비');
      await panel.getByText('찾은 가이드가 없습니다.').waitFor();
      assert.deepEqual(blocked, []);
    },
  );

  await t.test('해외 미설정에도 도움말이 열리고 조회 거절에는 실행 안내를 숨긴다', async (st) => {
    const { page, open, blocked } = await scenario(st, {
      role: 'OWNER',
      policy: { domestic: 'forbidden' },
    });
    await open('/shipping-policies/international');
    await page
      .getByText(/해외 배송비 정책이 설정되기 전에는 고객이 해외 배송지로 주문할 수 없습니다/)
      .waitFor();
    const guide = await openGuide(page);
    await guide.getByText(/첫 저장 때 정책 통화를 고릅니다/).waitFor();
    await guide.getByText(/국가 그룹 이름과 국가 코드, 무게 구간 요금을 하나 이상 입력/).waitFor();
    assert.deepEqual(blocked, []);

    const requested = Promise.withResolvers();
    const release = Promise.withResolvers();
    await page.route(`**${policies}/domestic`, async (route) => {
      requested.resolve();
      await release.promise;
      await route.fallback();
    });
    try {
      await open('/shipping-policies/domestic');
      await requested.promise;
      await page.getByRole('main').getByText('불러오는 중…', { exact: true }).waitFor();
      assert.equal(await page.getByText('배송비 정책 도움말', { exact: true }).count(), 0);
    } finally {
      release.resolve();
    }
    await page.getByText('이 기능을 사용할 권한이 없습니다.', { exact: true }).waitFor();
    assert.equal(await page.getByText('배송비 정책 도움말', { exact: true }).count(), 0);
    assert.equal(
      await page.getByRole('main').getByRole('button', { name: '저장', exact: true }).count(),
      0,
    );
    assert.deepEqual(blocked, []);
  });
});
