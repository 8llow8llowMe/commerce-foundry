// frontend/에서 빌드한 어드민을 GATEWAY_URL=http://127.0.0.1:1로 실행한다.
// ADMIN_SHIPPING_ROW_TEST_ORIGIN=http://127.0.0.1:3217 node --test browser-tests/admin-shipping-policy-row-layout.test.mjs
// NODE_PATH에서 playwright-core를, CHROMIUM_PATH에서 로컬 Chromium을 읽는다.
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { test } from 'node:test';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const origin = new URL(process.env.ADMIN_SHIPPING_ROW_TEST_ORIGIN ?? 'http://127.0.0.1:3217');
assert.equal(origin.protocol, 'http:');
assert.equal(origin.hostname, '127.0.0.1');

// 어드민 셸과 폼의 배치가 바뀌는 지점(sm 640 · md 768 · xl 1280) 앞뒤를 함께 본다
const WIDTHS = [320, 390, 640, 768, 1024, 1279, 1280, 1440, 1920];
const emptyPage = { contents: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
/** 정책은 미설정(null)으로 두고, 안내 투어가 화면을 가리지 않게 모두 본 상태로 답한다. */
const READS = {
  '/api/v1/admin/onboarding/me': {
    tours: ['console', 'shipping-domestic', 'shipping-international'].map((guideKey) => ({
      guideKey,
      guideVersion: 1,
      status: { code: 'COMPLETED' },
    })),
    tasks: [],
  },
  '/api/v1/admin/shipping-policies/domestic/histories': emptyPage,
  '/api/v1/admin/notifications': emptyPage,
  '/api/v1/admin/notifications/unread-count': { count: 0 },
};
const claims = Buffer.from(JSON.stringify({ sub: '42', role: 'OWNER' })).toString('base64url');

/** 삭제 버튼이 든 줄마다 카드(줄) 안쪽 폭을 벗어난 칸과 버튼 글자 줄 수를 잰다. */
function measureRows(deleteName) {
  const pattern = new RegExp(deleteName);
  const buttons = [...document.querySelectorAll('main li button[aria-label]')].filter((button) =>
    pattern.test(button.getAttribute('aria-label')),
  );
  return buttons.map((button) => {
    const row = button.closest('li');
    const style = getComputedStyle(row);
    const box = row.getBoundingClientRect();
    const left = box.left + parseFloat(style.paddingLeft);
    const right = box.right - parseFloat(style.paddingRight);
    const items = [...row.querySelectorAll('input'), button].map((item) =>
      item.getBoundingClientRect(),
    );
    const text = document.createRange();
    text.selectNodeContents(button);
    return {
      width: Math.round(right - left),
      overflow: Math.round(
        Math.max(0, ...items.map((item) => Math.max(item.right - right, left - item.left))),
      ),
      narrowestInput: Math.round(Math.min(...items.slice(0, -1).map((item) => item.width))),
      buttonLines: new Set([...text.getClientRects()].map((line) => Math.round(line.top))).size,
    };
  });
}

test('어드민 배송비 정책의 구간 입력 줄은 카드 안에 들어온다 (#1910)', async (t) => {
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
  });
  t.after(() => browser.close());

  /** 저장(PUT)은 rejected 의 칸마다 검증 오류로 답한다. 실제 게이트웨이로는 나가지 않는다. */
  async function open(subtest, path, rejected) {
    const context = await browser.newContext({ reducedMotion: 'reduce', serviceWorkers: 'block' });
    subtest.after(() => context.close());
    await context.addCookies([
      { name: 'cf_admin_at', value: `e30.${claims}.synthetic`, url: origin.origin, httpOnly: true },
    ]);
    const writes = [];
    await context.route(/^https?:\/\//, (route) => {
      const { origin: requestOrigin, pathname } = new URL(route.request().url());
      if (requestOrigin !== origin.origin) return route.abort();
      if (route.request().method() !== 'GET') {
        writes.push(`${route.request().method()} ${pathname}`);
        const fieldErrors = Object.entries(rejected).map(([field, message]) => ({
          code: 'DELIVERY_108',
          field,
          message,
        }));
        return route.fulfill({
          status: 400,
          json: {
            dataHeader: { success: false, resultCode: 'DELIVERY_108', fieldErrors },
            dataBody: null,
          },
        });
      }
      if (!pathname.startsWith('/api/')) return route.continue();
      if (pathname.endsWith('/stream')) return route.abort();
      const dataBody = READS[pathname] ?? null;
      return route.fulfill({ json: { dataHeader: { success: true }, dataBody } });
    });
    const page = await context.newPage();
    page.setDefaultTimeout(8_000);
    await page.goto(new URL(path, origin).href);
    return { page, writes };
  }

  /** 앞단 형식 검사를 지나 서버 오류까지 가도록 모든 칸에 숫자를 넣는다. */
  async function fillAll(page) {
    for (const input of await page.locator('main form input').all()) await input.fill('1');
  }

  /** 구간 줄 밖의 칸까지, 가장 가까운 줄(li)이나 카드(section)의 안쪽 폭을 벗어난 값. */
  const measureControls = () =>
    [...document.querySelectorAll('main form section')].flatMap((card) =>
      [...card.querySelectorAll('input, select, textarea, button')].map((item) => {
        const frame = item.closest('li, section');
        const style = getComputedStyle(frame);
        const outer = frame.getBoundingClientRect();
        const inner = item.getBoundingClientRect();
        return Math.round(
          Math.max(
            0,
            inner.right - (outer.right - parseFloat(style.paddingRight)),
            outer.left + parseFloat(style.paddingLeft) - inner.left,
          ),
        );
      }),
    );

  async function assertRows(subtest, page, state, deleteName, count) {
    for (const width of WIDTHS) {
      await page.setViewportSize({ width, height: 900 });
      const rows = await page.evaluate(measureRows, deleteName);
      const controls = await page.evaluate(measureControls);
      // 구간마다 적어도 두 칸과 삭제 버튼이 있다. 선택자가 어긋나 아무것도 재지 않고 통과하지 않게 한다
      assert.ok(controls.length >= count * 3, `${state} ${width}px: 잰 칸 ${controls.length}개`);
      const cardOverflow = Math.max(...controls);
      subtest.diagnostic(`${state} ${width}px ${JSON.stringify({ ...rows[0], cardOverflow })}`);
      assert.equal(cardOverflow, 0, `${state} ${width}px: 칸이 카드 밖으로 ${cardOverflow}px`);
      assert.equal(rows.length, count, `${state} ${width}px`);
      for (const row of rows) {
        assert.equal(row.overflow, 0, `${state} ${width}px: 칸이 줄 밖으로 ${row.overflow}px`);
        assert.equal(row.buttonLines, 1, `${state} ${width}px: 삭제 글자가 꺾였다`);
        // 우편번호 5자리와 금액이 잘리지 않고 보이는 폭
        assert.ok(row.narrowestInput >= 100, `${state} ${width}px: 칸 폭 ${row.narrowestInput}px`);
      }
    }
  }

  await t.test('국내 도서산간 구간', async (st) => {
    const { page, writes } = await open(st, '/shipping-policies/domestic', {
      'remoteAreas[0].name': '도서산간 구간 이름은 필수입니다.',
      'remoteAreas[0].postalCodeFrom': '우편번호는 숫자 5자리여야 합니다.',
      'remoteAreas[0].postalCodeTo': '우편번호는 숫자 5자리여야 합니다.',
      'remoteAreas[0].surcharge.amount': '금액(amount)은 0 이상이어야 합니다.',
    });
    const add = page.getByRole('button', { name: '구간 추가', exact: true });
    await add.click();
    await assertRows(st, page, '구간 1개', '구간 삭제$', 1);
    await add.click();
    await add.click();
    await assertRows(st, page, '구간 3개', '구간 삭제$', 3);
    await fillAll(page);
    await page.getByRole('button', { name: '저장', exact: true }).click();
    await page.locator('main li input[aria-invalid="true"]').nth(3).waitFor();
    await assertRows(st, page, '입력 오류', '구간 삭제$', 3);
    assert.deepEqual(writes, ['PUT /api/v1/admin/shipping-policies/domestic']);
  });

  await t.test('해외 무게 구간', async (st) => {
    const { page, writes } = await open(st, '/shipping-policies/international', {
      'zones[0].rates[0].maxWeightGrams': '최대 무게는 1g 이상이어야 합니다.',
      'zones[0].rates[0].fee.amount': '금액(amount)은 0 이상이어야 합니다.',
    });
    const add = page.getByRole('button', { name: '무게 구간 추가', exact: true });
    await add.waitFor();
    await assertRows(st, page, '구간 1개', '무게 구간 삭제$', 1);
    await add.click();
    await assertRows(st, page, '구간 2개', '무게 구간 삭제$', 2);
    await fillAll(page);
    await page.getByRole('button', { name: '저장', exact: true }).click();
    await page.locator('main li li input[aria-invalid="true"]').nth(1).waitFor();
    await assertRows(st, page, '입력 오류', '무게 구간 삭제$', 2);
    assert.deepEqual(writes, ['PUT /api/v1/admin/shipping-policies/international']);
  });
});
