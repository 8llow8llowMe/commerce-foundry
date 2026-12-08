// frontend/에서 빌드한 어드민을 GATEWAY_URL=http://127.0.0.1:1, STOREFRONT_ORIGIN=http://127.0.0.1:1로 실행한다.
// ADMIN_HELP_TEST_ORIGIN=http://127.0.0.1:3211 node --test browser-tests/admin-contextual-help.test.mjs
// NODE_PATH에서 playwright-core를 읽고 CHROMIUM_PATH의 로컬 브라우저를 사용한다.
// 플래그 ON 시험은 서버와 테스트에 모두 ADMIN_LEGAL_DRAFT_GENERATION_ENABLED=true를 설정한다.
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import {
  ADMIN_PAGE,
  EMPTY_DOCUMENT,
  PAGE_ID,
  SLUG,
  TITLE,
} from './fixtures/page-builder-operator-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const origin = new URL(process.env.ADMIN_HELP_TEST_ORIGIN ?? 'http://127.0.0.1:3211');
assert.equal(origin.protocol, 'http:');
assert.equal(origin.hostname, '127.0.0.1');

const ONBOARDING = '/api/v1/admin/onboarding/me';
const CONSOLE = `${ONBOARDING}/tours/console`;
const MENU = `${ONBOARDING}/tours/store-navigation`;
const STORE = '/api/v1/admin/store';
const MISSING_PAGE_ID = '42';
const MAIN_SECTION = {
  sectionId: '11',
  sectionType: { code: 'STORY', name: '스토리', description: '' },
  title: '합성 전시 섹션',
  subtitle: null,
  body: null,
  linkUrl: null,
  linkLabel: null,
  visible: false,
  startAt: null,
  endAt: null,
  liveStatus: { code: 'HIDDEN', name: '숨김', description: '' },
  items: [],
};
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

async function closeByKeyboard(page) {
  await page.keyboard.press('Escape');
  await panel(page).waitFor({ state: 'hidden' });
  assert.equal(
    await helpButton(page).evaluate((element) => element === document.activeElement),
    true,
  );
}

async function search(page, term) {
  await byButton(panel(page), '업무별 가이드 찾기').click();
  const input = panel(page).getByRole('searchbox', { name: '업무별 가이드 검색' });
  assert.equal(await input.evaluate((element) => element === document.activeElement), true);
  await input.fill(term);
  return input;
}

async function readSettingsHelp(page) {
  const summary = page.getByText('저장과 공개 확인 도움말', { exact: true });
  await summary.focus();
  await page.keyboard.press('Enter');
  const guide = page.locator('details[open]').filter({ has: summary });
  await guide.waitFor();
  return guide;
}

async function until(predicate) {
  for (let attempt = 0; attempt < 60; attempt++) {
    if (predicate()) return;
    await delay(100);
  }
  assert.fail('Expected fixture observation did not arrive');
}

test('어드민 도움말 (#1411·#1415·#1418)', { timeout: 60_000 }, async (t) => {
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
  });
  t.after(() => browser.close());

  async function syntheticOperator(
    subtest,
    role,
    status,
    { displaySections = [], onboardingReady } = {},
  ) {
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
    const menuPatches = [];
    const storeRequests = [];
    let menuStatus = 'NOT_STARTED';
    let footer = null;
    const revision = {
      revisionNumber: 1,
      createdBy: '42',
      createdAt: '2026-01-01T00:00:00Z',
      publishedBy: null,
      publishedAt: null,
    };
    const blocked = [];
    const draftReads = [];
    const envelope = (route, dataBody) =>
      route.fulfill({ json: { dataHeader: { success: true }, dataBody } });
    const missing = (route, resultCode) =>
      route.fulfill({
        status: 404,
        json: { dataHeader: { success: false, resultCode }, dataBody: null },
      });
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
      if (url.origin === origin.origin && url.pathname === MENU && method === 'PATCH') {
        const update = request.postDataJSON();
        menuPatches.push(update);
        menuStatus = update.status;
        return envelope(route, null);
      }
      if (url.origin === origin.origin && url.pathname.startsWith(STORE + '/')) {
        const path = url.pathname;
        const body = request.postDataJSON();
        storeRequests.push({ method, path, ...(body === null ? {} : { body }) });
        if (method === 'GET') {
          if (path === STORE + '/profile') return missing(route, 'STORE_PROFILE_001');
          if (path === STORE + '/footer')
            return footer ? envelope(route, footer) : missing(route, 'STORE_FOOTER_001');
          if (path === STORE + '/navigation')
            return envelope(route, {
              version: 1,
              latestRevision: 1,
              publishedRevision: null,
              revision: { ...revision, items: [] },
            });
          if (path === STORE + '/legal-documents') return envelope(route, []);
          if (path === STORE + '/legal-documents/TERMS/ko')
            return missing(route, 'LEGAL_DOCUMENT_001');
          if (path === STORE + '/brand-assets')
            return envelope(route, {
              version: '0',
              draft: { logo: null, darkLogo: null, icon: null },
              publication: null,
            });
          if (path === STORE + '/brand-assets/publications')
            return envelope(route, {
              contents: [],
              page: 0,
              size: 10,
              totalElements: 0,
              totalPages: 0,
            });
        }
        if (path === STORE + '/footer' && method === 'PUT') {
          footer = {
            version: 1,
            latestRevision: 1,
            publishedRevision: null,
            revision: { ...revision, copyrightText: body.copyrightText, links: body.links },
          };
          return envelope(route, footer);
        }
        if (path === STORE + '/footer/publication' && method === 'POST' && footer) {
          footer = {
            ...footer,
            version: 2,
            publishedRevision: 1,
            revision: {
              ...footer.revision,
              publishedBy: '42',
              publishedAt: '2026-01-01T00:01:00Z',
            },
          };
          return envelope(route, footer);
        }
        blocked.push(`${method} ${path}`);
        return route.abort();
      }
      if (url.origin === origin.origin && method === 'GET') {
        if (url.pathname === ONBOARDING) {
          await onboardingReady;
          return envelope(route, {
            tours: [
              { guideKey: 'console', guideVersion: 1, status: { code: status } },
              { guideKey: 'store-navigation', guideVersion: 1, status: { code: menuStatus } },
            ],
            tasks: [
              {
                taskKey: 'SHIPPING_POLICY_SAVED',
                storeStatus: { code: 'READY' },
                myStatus: { code: 'NOT_COMPLETED' },
              },
            ],
          });
        }
        if (url.pathname === '/api/v1/admin/categories') return envelope(route, { categories: [] });
        if (url.pathname === '/api/v1/admin/support/conversations') {
          return envelope(route, {
            contents: [],
            page: 0,
            size: 20,
            totalElements: 0,
            totalPages: 0,
          });
        }
        if (url.pathname === '/api/v1/admin/displays/sections') {
          return envelope(route, { sections: displaySections });
        }
        if (url.pathname === '/api/v1/admin/looks') {
          return envelope(route, { looks: [] });
        }
        if (
          url.pathname === ADMIN_PAGE ||
          url.pathname === `/api/v1/admin/pages/${MISSING_PAGE_ID}`
        ) {
          const allowed = role === 'ADMIN' || role === 'OWNER';
          const status = !allowed ? 403 : url.pathname === ADMIN_PAGE ? 200 : 404;
          draftReads.push({ path: url.pathname, status });
          if (status !== 200) {
            return route.fulfill({
              status,
              json: { dataHeader: { success: false }, dataBody: null },
            });
          }
          return envelope(route, {
            pageId: PAGE_ID,
            slug: SLUG,
            title: TITLE,
            schemaVersion: 1,
            version: 3,
            documentJson: EMPTY_DOCUMENT,
            authoredBy: '42',
            createdAt: '2026-01-01T00:00:00Z',
          });
        }
        return route.continue();
      }
      blocked.push(`${method} ${url.pathname}`);
      return route.abort();
    });
    const page = await context.newPage();
    page.setDefaultTimeout(8000);
    return { page, patches, menuPatches, storeRequests, blocked, draftReads };
  }

  await t.test(
    '전시 도움말을 키보드로 읽고 닫아도 저장·미리보기·게시 요청을 보내지 않는다',
    async (subtest) => {
      const onboarding = Promise.withResolvers();
      subtest.after(() => onboarding.resolve());
      const { page, patches, blocked, draftReads } = await syntheticOperator(
        subtest,
        'OWNER',
        'COMPLETED',
        { displaySections: [MAIN_SECTION], onboardingReady: onboarding.promise },
      );
      await page.goto(new URL('/displays/main', origin).href);
      await page.getByText('합성 전시 섹션', { exact: true }).waitFor();
      const guide = byButton(page, '메인 전시 안내');
      assert.equal(await guide.isDisabled(), true);
      onboarding.resolve();
      await guide.click({ trial: true });
      await openByKeyboard(page);
      const title = byHeading(panel(page), '메인 전시');
      assert.equal(await title.evaluate((element) => element === document.activeElement), true);
      await panel(page)
        .getByText(/순서 저장/)
        .waitFor();
      await page.keyboard.press('Tab');
      const question = panel(page).getByText('미리보기가 비어 있어요.', { exact: true });
      assert.equal(await question.evaluate((element) => element === document.activeElement), true);
      await page.keyboard.press('Enter');
      await panel(page)
        .getByText(/섹션이 숨김이거나 노출 기간 밖인지/)
        .waitFor();
      await panel(page).getByText('별도 기획전 페이지는 어디서 편집하나요?').click();
      await panel(page)
        .getByText(/페이지 초안 화면\(\/displays\/pages\)/)
        .waitFor();
      await closeByKeyboard(page);

      await guide.focus();
      await page.keyboard.press('Enter');
      await waitForTourStep(page, '섹션 추가와 상품 선택');
      assert.equal(
        await page.locator('button.driver-active-element').textContent(),
        '상품 픽 추가',
      );
      await page.keyboard.press('ArrowRight');
      await waitForTourStep(page, '메인 섹션 배치');
      await page.keyboard.press('ArrowRight');
      await waitForTourStep(page, 'PC·모바일 미리보기');
      await page.keyboard.press('ArrowRight');
      await waitForTourStep(page, '저장과 공개 확인');
      await page.keyboard.press('Escape');
      await page.locator('.driver-popover').waitFor({ state: 'hidden' });
      assert.equal(await guide.evaluate((element) => element === document.activeElement), true);
      await page.keyboard.press('Enter');
      await waitForTourStep(page, '섹션 추가와 상품 선택');
      await byButton(page, '안내 닫기').click();
      await page.locator('.driver-popover').waitFor({ state: 'hidden' });
      assert.equal(await guide.evaluate((element) => element === document.activeElement), true);

      await openByKeyboard(page);
      await search(page, '코디');
      await page.keyboard.press('Tab');
      assert.equal(
        await byLink(panel(page), '룩').evaluate((element) => element === document.activeElement),
        true,
      );
      await page.keyboard.press('Enter');
      await page.waitForURL('**/displays/looks');
      await page.getByText(/아직 룩이 없습니다/).waitFor();
      await openByKeyboard(page);
      await panel(page)
        .getByText(/공개된 구성 상품의 상세에서 SHOP THE LOOK/)
        .waitFor();
      await closeByKeyboard(page);

      await page.goto(new URL('/displays/pages', origin).href);
      await openByKeyboard(page);
      await panel(page)
        .getByText(/공개 주소는 생성 뒤 고정/)
        .waitFor();
      await closeByKeyboard(page);
      await page.getByRole('textbox', { name: '페이지 ID' }).fill(PAGE_ID);
      await byButton(page, '편집기로 이동').click();
      await page.waitForURL(`**/displays/pages/${PAGE_ID}`);
      await page.getByText('초안 버전 3').waitFor();
      await page.getByText('초안에 블록이 없습니다.').waitFor();
      await openByKeyboard(page);
      await panel(page)
        .getByText(/게시 이력 조회에서 최근 확인한 게시본 번호/)
        .waitFor();
      await closeByKeyboard(page);

      await page.goto(new URL(`/displays/pages/${MISSING_PAGE_ID}`, origin).href);
      await page.getByText('최신 초안을 조회하지 못했습니다. 다시 조회해 주세요.').waitFor();
      assert.equal(await byButton(page, '초안 저장').isDisabled(), true);
      await openByKeyboard(page);
      await panel(page)
        .getByText(/최신 초안 조회로 저장된 초안 버전/)
        .waitFor();
      await closeByKeyboard(page);
      assert.ok(draftReads.some(({ status }) => status === 200));
      assert.ok(draftReads.some(({ status }) => status === 404));
      assert.deepEqual(patches, []);
      assert.deepEqual(blocked, []);
    },
  );

  await t.test(
    '조회 전용 운영자는 페이지 편집 화면에서 필요한 권한을 확인한다',
    async (subtest) => {
      const { page, patches, blocked, draftReads } = await syntheticOperator(
        subtest,
        'STAFF',
        'COMPLETED',
      );
      await page.goto(new URL(`/displays/pages/${PAGE_ID}`, origin).href);
      await until(() => draftReads.some(({ status }) => status === 403));
      await page.getByText('이 기능을 사용할 권한이 없습니다.').waitFor();
      await openByKeyboard(page);
      await panel(page)
        .getByText('페이지 초안 생성·조회·저장·게시에는 대표 관리자의 상품 관리 권한이 필요합니다.')
        .waitFor();
      assert.equal(await byHeading(panel(page), '해야 할 일').count(), 0);
      await closeByKeyboard(page);
      assert.deepEqual(patches, []);
      assert.deepEqual(blocked, []);
    },
  );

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

  await t.test('대표 관리자는 다섯 화면에서 저장과 고객 확인 위치를 찾는다', async (subtest) => {
    const { page, storeRequests, blocked } = await syntheticOperator(subtest, 'OWNER', 'COMPLETED');
    for (const [path, action, result] of [
      ['profile', /공개 정보 저장.*저장과 함께/, /푸터의 사업자·고객센터 정보와 브라우저 탭 제목/],
      [
        'legal-documents',
        /초안 저장 \(공개 안 됨\).*언어마다 별도로 게시/,
        /푸터에서 이용약관 또는 개인정보처리방침/,
      ],
      [
        'footer',
        /초안 저장 \(공개 안 됨\).*첫 게시 전에는 기본 푸터/,
        /페이지 하단.*채널·링크와 저작권 문구/,
      ],
      [
        'navigation',
        /초안 저장 \(공개 안 됨\).*첫 게시 전에는 기본 메뉴/,
        /PC 상단 메뉴, 모바일 바로가기와 전체 메뉴/,
      ],
      [
        'brand-assets',
        /초안 저장 \(공개 안 됨\).*저장한 초안 게시하기/,
        /헤더의 메인 로고와 브라우저 탭 아이콘/,
      ],
    ]) {
      await page.goto(new URL(`/store/${path}`, origin).href);
      const guide = await readSettingsHelp(page);
      await guide.getByText(/대표 관리자의 설정 관리 권한/).waitFor();
      await guide.getByText(action).waitFor();
      await guide.getByText(result).waitFor();
      if (path === 'profile') {
        await byButton(page, '공개 정보 저장').waitFor();
        assert.equal(await byLink(guide, '관리자 계정').getAttribute('href'), '/admins');
        assert.equal(await byLink(guide, '관리자 감사 로그').getAttribute('href'), '/audit-logs');
      }
    }
    assert.ok(storeRequests.every(({ method }) => method === 'GET'));
    assert.deepEqual(blocked, []);
  });

  await t.test(
    '설정 권한이 없는 직원은 직접 접근해도 도움말과 편집 화면을 보지 못한다',
    async (subtest) => {
      const { page, storeRequests, blocked } = await syntheticOperator(
        subtest,
        'STAFF',
        'COMPLETED',
      );
      for (const path of ['profile', 'legal-documents', 'footer', 'navigation', 'brand-assets']) {
        await page.goto(new URL(`/store/${path}`, origin).href);
        const main = page.getByRole('main');
        await main.getByText('이 기능을 사용할 권한이 없습니다.').waitFor();
        assert.equal(await main.getByText('저장과 공개 확인 도움말').count(), 0);
        assert.equal(await main.locator('form').count(), 0);
      }
      assert.deepEqual(storeRequests, []);
      assert.deepEqual(blocked, []);
    },
  );

  await t.test('푸터는 필수값을 확인한 뒤 초안 저장과 게시를 구분한다', async (subtest) => {
    const { page, storeRequests, blocked } = await syntheticOperator(subtest, 'OWNER', 'COMPLETED');
    await page.goto(new URL('/store/footer', origin).href);
    await readSettingsHelp(page);
    await page.getByText(/아직 저장한 푸터 설정이 없습니다/).waitFor();
    await byButton(page, '링크 추가').click();
    await byButton(page, '초안 저장 (공개 안 됨)').click();
    await page
      .getByText(/표시명을 공백이 아닌 80자 이내/)
      .first()
      .waitFor();
    assert.equal(storeRequests.filter(({ method }) => method === 'PUT').length, 0);
    await page.getByRole('button', { name: /삭제$/ }).click();
    await page.getByRole('textbox', { name: '국문', exact: true }).fill('합성 푸터 문구');
    await page.getByRole('textbox', { name: '영문', exact: true }).fill('Synthetic footer');
    await page.getByRole('heading', { name: '미리보기 (저장 전 입력)' }).waitFor();
    await byButton(page, '초안 저장 (공개 안 됨)').click();
    await page
      .getByText('1번 초안까지 저장했습니다. 아직 게시하지 않아 고객에게 보이지 않습니다.')
      .waitFor();
    assert.equal(storeRequests.filter(({ method }) => method === 'POST').length, 0);
    await byButton(page, '1번 게시하기…').click();
    const confirmation = page.getByRole('alertdialog');
    await confirmation.getByText(/1번 초안을 게시할까요/).waitFor();
    await byButton(confirmation, '게시').click();
    await page.getByText('1번이 공개 중입니다(최신 리비전).').waitFor();
    assert.deepEqual(
      storeRequests.filter(({ method }) => method !== 'GET'),
      [
        {
          method: 'PUT',
          path: STORE + '/footer',
          body: {
            expectedVersion: null,
            copyrightText: { ko: '합성 푸터 문구', en: 'Synthetic footer' },
            links: [],
          },
        },
        {
          method: 'POST',
          path: STORE + '/footer/publication',
          body: {
            expectedVersion: 1,
            revisionNumber: 1,
          },
        },
      ],
    );
    assert.deepEqual(blocked, []);
  });

  await t.test(
    '메뉴 투어는 초안·미리보기·게시를 안내하고 운영자 진행만 기록한다',
    async (subtest) => {
      const { page, menuPatches, storeRequests, blocked } = await syntheticOperator(
        subtest,
        'OWNER',
        'COMPLETED',
      );
      await page.goto(new URL('/store/navigation', origin).href);
      await page.getByText(/아직 게시하지 않아 고객에게는 기본 메뉴가 보입니다/).waitFor();
      await openByKeyboard(page);
      await byButton(panel(page), '이 화면 안내 시작').click();
      await waitForTourStep(page, '메뉴 구조');
      for (const step of ['선택한 항목', '초안 저장', '미리보기', '게시']) {
        await page.keyboard.press('ArrowRight');
        await waitForTourStep(page, step);
      }
      await byButton(page.getByRole('dialog', { name: '게시', exact: true }), '마치기').click();
      await until(() => menuPatches.some(({ status }) => status === 'COMPLETED'));
      assert.ok(menuPatches.some(({ status }) => status === 'IN_PROGRESS'));
      assert.ok(menuPatches.every(({ guideVersion }) => guideVersion === 1));
      assert.deepEqual(menuPatches.at(-1), {
        guideVersion: 1,
        status: 'COMPLETED',
        currentStep: 4,
      });
      await page.evaluate(() => window.localStorage.removeItem('cf_admin_tour_seen'));
      await page.reload();
      await openByKeyboard(page);
      await byButton(panel(page), '이 화면 안내 다시 보기').waitFor();
      await page.getByText(/아직 게시하지 않아 고객에게는 기본 메뉴가 보입니다/).waitFor();
      assert.ok(storeRequests.every(({ method }) => method === 'GET'));
      assert.deepEqual(blocked, []);
    },
  );
});
