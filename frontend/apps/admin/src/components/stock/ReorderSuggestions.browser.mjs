// frontend/ 에서 아래 빌드 뒤 실행한다. Node 24와 로컬 Chromium이 필요하다.
// GATEWAY_URL=http://127.0.0.1:1 NEXT_TELEMETRY_DISABLED=1 pnpm --filter @cf/admin build
// driver_dir=$(mktemp -d)
// npm install --prefix "$driver_dir" --no-audit --no-fund playwright-core@1.62.1
// NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//   node --test apps/admin/src/components/stock/ReorderSuggestions.browser.mjs
// 포트 3481을 사용 중이면 CF_REORDER_SUGGESTIONS_PORT로 다른 로컬 포트를 지정한다.

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { basename, resolve } from 'node:path';
import { after, before, test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import {
  adminCookie,
  CALCULATED_AT,
  EXPLANATION_OPERATOR_HEADER,
  EXPLANATION_TARGET,
  LIST_TARGET,
  LOOPBACK,
  ONBOARDING_PATH,
  OWNER_ID,
  PAGE_PATH,
  SETTING_TARGET,
  SKU_ID,
  setting,
  snapshot,
  startReorderGateway,
} from './reorder-suggestions-browser-gateway.mjs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const port = Number(process.env.CF_REORDER_SUGGESTIONS_PORT ?? 3481);
assert.ok(
  Number.isInteger(port) && port > 0 && port <= 65535,
  'Invalid CF_REORDER_SUGGESTIONS_PORT',
);
const origin = `http://${LOOPBACK}:${port}`;
const pageUrl = origin + PAGE_PATH;
const leadTimeMissingTarget = LIST_TARGET.replace('?', '?status=LEAD_TIME_MISSING&');
const notifications = '/api/v1/admin/notifications';
// 콘솔 공통 알림은 이 화면의 재주문 요청과 관계없이 시작된다.
const notificationReads = new Set([
  notifications + '?page=0&size=20',
  notifications + '/stream',
  notifications + '/unread-count',
]);
const emptyLabel = '추천할 상품 옵션이 없습니다.';
const loadFailed = '불러오지 못했습니다. 잠시 후 다시 시도해 주세요.';
const forbiddenLabel = '이 기능을 사용할 권한이 없습니다.';
const savedLabel = '저장했습니다. 추천은 다음 정기 계산(최대 1시간) 뒤 반영됩니다.';
const conflictLabel =
  '다른 운영자가 같은 설정을 고치는 중이었습니다. 최신 설정을 다시 불러왔으니 확인한 뒤 다시 저장해 주세요.';
const explanationConflictLabel =
  '이 추천으로 설명을 요청할 수 없습니다. 최신 추천을 확인한 뒤 다시 요청해 주세요.';
const jobId = '9223372036854775701';
const jobTarget = `/api/v1/admin/jobs/${jobId}`;
const initialSetting = setting(9, null, '2026-12-02T04:00:00Z');
const initialRead = {
  method: 'GET',
  target: SETTING_TARGET,
  status: 200,
  dataBody: initialSetting,
};

let gateway;
let runtime;
let admin;
let closed;
let browser;

before(async () => {
  gateway = await startReorderGateway();
  const app = resolve(import.meta.dirname, '../../..');
  runtime = await mkdtemp(resolve(tmpdir(), 'cf-reorder-suggestions-'));
  const standalone = resolve(runtime, 'apps/admin');
  await cp(resolve(app, '.next/standalone'), runtime, {
    recursive: true,
    verbatimSymlinks: true,
    filter: (source) => !basename(source).startsWith('.env'),
  });
  await cp(resolve(app, '.next/static'), resolve(standalone, '.next/static'), { recursive: true });
  await cp(resolve(app, 'public'), resolve(standalone, 'public'), { recursive: true });

  const ready = Promise.withResolvers();
  admin = spawn(process.execPath, ['server.js'], {
    cwd: standalone,
    env: {
      HOSTNAME: LOOPBACK,
      PORT: String(port),
      GATEWAY_URL: gateway.origin,
      NEXT_TELEMETRY_DISABLED: '1',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  let logs = '';
  for (const stream of [admin.stdout, admin.stderr]) {
    stream.on('data', (chunk) => {
      logs = (logs + chunk).slice(-8_000);
      if (logs.includes('Ready in')) ready.resolve();
    });
  }
  admin.once('error', ready.reject);
  closed = new Promise((done) => {
    admin.once('close', (code, signal) => {
      done();
      ready.reject(new Error(`Next exited (${code ?? signal})\n${logs}`));
    });
  });
  await Promise.race([
    ready.promise,
    delay(30_000, null, { ref: false }).then(() => assert.fail(`Next startup timed out\n${logs}`)),
  ]);

  browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
  });
});

after(async () => {
  try {
    await browser?.close();
  } finally {
    try {
      if (admin?.pid) {
        admin.kill('SIGTERM');
        await Promise.race([closed, delay(5_000, null, { ref: false })]);
        if (admin.exitCode === null && admin.signalCode === null) admin.kill('SIGKILL');
        await closed;
      }
    } finally {
      try {
        await gateway?.close();
      } finally {
        if (runtime) await rm(runtime, { recursive: true, force: true });
      }
    }
  }
});

function listRead(response = { status: 200, dataBody: snapshot() }) {
  return { method: 'GET', target: LIST_TARGET, ...response };
}

async function withScreen(steps, run, role = 'ADMIN') {
  const cookie = adminCookie(origin, role);
  const upstream = gateway.use(steps, cookie.value);
  const context = await browser.newContext({ serviceWorkers: 'block' });
  const blocked = [];
  const requests = [];
  try {
    await context.route(/^https?:\/\//, (route) => {
      const request = route.request();
      const { origin: requestOrigin, pathname, search } = new URL(request.url());
      const method = request.method();
      if (requestOrigin === origin) {
        const target = pathname + search;
        if (method === 'GET' && notificationReads.has(target)) return route.abort();
        if (method === 'GET' && target === ONBOARDING_PATH) return route.continue();
        if (
          (method === 'GET' && [LIST_TARGET, leadTimeMissingTarget].includes(target)) ||
          (['GET', 'PUT'].includes(method) && target === SETTING_TARGET) ||
          (method === 'POST' && target === EXPLANATION_TARGET) ||
          (method === 'GET' && target === jobTarget)
        ) {
          requests.push(request);
          return route.continue();
        }
        if (['GET', 'HEAD'].includes(method) && !pathname.startsWith('/api/'))
          return route.continue();
      }
      blocked.push(`${method} ${requestOrigin}${pathname}${search}`);
      return route.abort();
    });
    await context.addCookies([cookie]);
    const page = await context.newPage();
    page.setDefaultTimeout(8_000);
    await page.clock.install();
    const screen = { page, main: page.getByRole('main'), requests, upstream, cookie };
    await run(screen);
    await assertTrace(screen, steps);
    assert.deepEqual(blocked, [], '허용 목록 밖으로 요청하지 않는다');
  } finally {
    await context.close();
  }
}

async function assertTrace({ requests, upstream, cookie }, steps) {
  assert.deepEqual(
    requests.map((request) => [request.method(), request.url()]),
    steps.map(({ method, target }) => [method, origin + target]),
    'Chromium → 어드민 BFF 요청 순서와 횟수',
  );
  for (const [index, request] of requests.entries()) {
    const { method, body = null, operator = null } = steps[index];
    assert.equal(await request.headerValue('authorization'), null);
    assert.equal(await request.headerValue('cookie'), `${cookie.name}=${cookie.value}`);
    assert.equal(await request.headerValue(EXPLANATION_OPERATOR_HEADER), operator);
    if (method === 'PUT' || method === 'POST')
      assert.equal(await request.headerValue('content-type'), 'application/json');
    assert.deepEqual(request.postDataJSON(), body);
  }
  assert.deepEqual(
    upstream,
    steps.map(({ method, target, body = null }) => ({
      method,
      target,
      authorized: true,
      cookie: null,
      operator: null,
      contentType: method === 'PUT' || method === 'POST' ? 'application/json' : null,
      body,
    })),
    '어드민 BFF → 합성 게이트웨이 요청 순서와 횟수',
  );
}

function pendingResponse(page, { method, target }) {
  const pending = page.waitForResponse(
    (response) => response.url() === origin + target && response.request().method() === method,
  );
  void pending.catch(() => {});
  return pending;
}

async function assertResponse(pending, { status, code = null, dataBody = null }) {
  const response = await pending;
  assert.equal(response.status(), status, response.url());
  assert.equal(await response.headerValue('cache-control'), 'no-store');
  assert.equal(await response.headerValue('set-cookie'), null);
  assert.deepEqual(await response.json(), {
    dataHeader: { success: status < 400, resultCode: code, resultMessage: code, fieldErrors: null },
    dataBody,
  });
}

async function openRecommendations({ page, main, cookie }, firstRead) {
  const pending = pendingResponse(page, firstRead);
  assert.equal((await page.goto(pageUrl)).status(), 200);
  await assertResponse(pending, firstRead);
  await main.getByRole('heading', { name: '재주문 추천', exact: true }).waitFor();
  assert.equal(page.url(), pageUrl);
  assert.ok(!(await page.evaluate(() => document.cookie)).includes(cookie.name));
}

function textIsVisible(container, text) {
  return container.getByText(text, { exact: true }).waitFor({ state: 'visible' });
}

async function assertBasis(main) {
  await textIsVisible(main, '마지막 계산');
  assert.equal(
    await main.getByText('마지막 계산', { exact: true }).locator('..').innerText(),
    '마지막 계산 2026. 12. 2. 오후 2:25',
  );
  for (const [term, value] of [
    ['판매 기간', '28일'],
    ['안전 일수', '6일'],
    ['보충 주기', '15일'],
    ['기본 납기', '없음'],
  ]) {
    const label = main.locator('dt').and(main.getByText(term, { exact: true }));
    const basis = label.locator('..');
    assert.equal(await basis.locator('dd').innerText(), value, term);
  }
}

function recommendationsTable(main) {
  return main.getByRole('table', { name: '재주문 추천 목록', exact: true });
}

function pouchRow(main) {
  return recommendationsTable(main).getByRole('row').filter({ hasText: '합성 파우치' });
}

function explanationButton(main) {
  return pouchRow(main).getByRole('button', { name: /AI 설명 요청$/ });
}

function explanationPost(response, calculatedAt = CALCULATED_AT) {
  return {
    method: 'POST',
    target: EXPLANATION_TARGET,
    operator: OWNER_ID,
    body: { skuId: SKU_ID, calculatedAt },
    ...response,
  };
}

const jobRead = {
  method: 'GET',
  target: jobTarget,
  status: 200,
  dataBody: {
    jobId,
    type: 'REORDER_EXPLANATION',
    typeName: '재주문 추천 설명',
    status: { code: 'SUCCEEDED', name: '성공', description: '작업이 완료되었습니다.' },
    progressPercent: 100,
    progressMessage: null,
    notice: null,
    cancellable: false,
    requestedAt: '2026-12-02T05:30:00Z',
    finishedAt: '2026-12-02T05:31:00Z',
  },
};

const runningJob = {
  ...jobRead,
  dataBody: {
    ...jobRead.dataBody,
    status: { code: 'RUNNING', name: '실행 중', description: '작업을 실행 중입니다.' },
    progressPercent: 50,
    finishedAt: null,
  },
};

const failedJob = {
  ...jobRead,
  dataBody: {
    ...jobRead.dataBody,
    status: { code: 'FAILED', name: '실패', description: '작업이 실패했습니다.' },
    notice: '합성 작업 실패 안내',
  },
};

async function assertRecommendations(main) {
  await assertBasis(main);
  await textIsVisible(main, '2건');
  const table = recommendationsTable(main);
  await table.waitFor();
  assert.deepEqual(await table.getByRole('rowheader').getByRole('link').allTextContents(), [
    '합성 파우치',
    '합성 수납함',
  ]);

  const pouch = pouchRow(main);
  for (const label of ['색상: 남색 · 크기: M', '지금 주문 필요', '9일', '상품별 납기', '665개']) {
    await textIsVisible(pouch, label);
  }
  assert.equal(await pouch.getByRole('cell').nth(1).innerText(), '1,307개');
  assert.equal(await pouch.getByRole('cell').nth(3).innerText(), '41개');
  assert.equal(await pouch.getByRole('cell').nth(4).innerText(), '0일');
  assert.equal(await pouch.getByRole('cell').nth(6).innerText(), '모름');
  const reasons = await pouch.getByRole('listitem').allTextContents();
  // 각 이름 뒤에 스크린 리더용 설명이 붙는다.
  assert.deepEqual(
    reasons.map((reason) => reason.split(': ', 1)[0]),
    ['입고 예정 모름', '판매 기간 짧음'],
  );

  const unconfigured = table.getByRole('row').filter({ hasText: '합성 수납함' });
  for (const label of ['기본', '납기 입력 필요', '납기 없음']) {
    await textIsVisible(unconfigured, label);
  }
  await unconfigured
    .getByRole('button', { name: '합성 수납함 기본 — 납기를 입력하면 계산됩니다', exact: true })
    .waitFor();
  assert.equal(
    await unconfigured.getByRole('cell').nth(1).innerText(),
    '납기를 입력하면 계산됩니다',
  );
  assert.equal(await unconfigured.getByRole('cell').nth(2).innerText(), '—');
  await textIsVisible(unconfigured.getByRole('cell').nth(8), '—');
  assert.equal(await unconfigured.getByRole('listitem').count(), 0);
}

async function openSetting({ page, main }, firstRead = initialRead) {
  const pending = pendingResponse(page, firstRead);
  await pouchRow(main)
    .getByRole('button', { name: '합성 파우치 색상: 남색 · 크기: M 재주문 설정', exact: true })
    .click();
  await assertResponse(pending, firstRead);
  const panel = main.getByRole('region', { name: '재주문 설정', exact: true });
  await textIsVisible(panel, '합성 파우치 · 색상: 남색 · 크기: M');
  await assertSettingFields(panel, firstRead.dataBody);
  return panel;
}

async function assertSettingFields(panel, { leadTimeDays, incomingQuantity }) {
  assert.equal(
    await panel.getByLabel('납기 (일)', { exact: true }).inputValue(),
    String(leadTimeDays ?? ''),
  );
  assert.equal(
    await panel.getByLabel('입고 예정 수량', { exact: true }).inputValue(),
    incomingQuantity === null ? '' : String(incomingQuantity),
  );
}

async function submitSetting(panel, { leadTimeDays, incomingQuantity }) {
  await panel.getByLabel('납기 (일)', { exact: true }).fill(String(leadTimeDays));
  await panel.getByLabel('입고 예정 수량', { exact: true }).fill(String(incomingQuantity));
  await panel.getByRole('button', { name: '저장', exact: true }).click();
}

test(
  '서버가 계산한 SKU별 수량과 계산 기준, 납기 출처, 상태 및 확인할 점을 표시한다',
  { timeout: 30_000 },
  async () => {
    const read = listRead();
    await withScreen([read], async (screen) => {
      await openRecommendations(screen, read);
      await assertRecommendations(screen.main);
    });
  },
);

test(
  '합성 게이트웨이의 목록 GET 403을 BFF가 전달하면 권한 안내를 표시한다',
  { timeout: 30_000 },
  async () => {
    const read = listRead({ status: 403, code: 'SECURITY_005' });
    await withScreen([read], async (screen) => {
      await openRecommendations(screen, read);
      const { main } = screen;
      await textIsVisible(main.getByRole('status'), forbiddenLabel);
      assert.equal(await recommendationsTable(main).count(), 0);
      assert.equal(await main.getByText(emptyLabel, { exact: true }).count(), 0);
      assert.equal(
        await main.getByRole('button', { name: '다시 불러오기', exact: true }).count(),
        0,
      );
    });
  },
);

test(
  '저장된 설명은 해당 SKU의 확인할 점에만 표시하고 새 필터 응답과 권한 거절을 반영한다',
  { timeout: 30_000 },
  async () => {
    const [pouch, bin] = snapshot().suggestions.contents;
    const explanation = '<strong>입고 예정 확인</strong> · 999개';
    const explanationGeneratedAt = '2026-12-02T05:30:00.123456Z';
    const missingTime = '생성 시각이 없는 설명';
    const filteredExplanation = '수납함의 납기를 입력해 주세요.';
    const filteredGeneratedAt = '2026-12-02T05:45:00Z';
    const read = listRead({
      status: 200,
      dataBody: snapshot([
        { ...pouch, explanation, explanationGeneratedAt },
        { ...bin, explanation: missingTime },
      ]),
    });
    const filteredRead = listRead({
      target: leadTimeMissingTarget,
      status: 200,
      dataBody: snapshot([
        {
          ...bin,
          explanation: filteredExplanation,
          explanationGeneratedAt: filteredGeneratedAt,
        },
      ]),
    });
    const denied = listRead({
      target: leadTimeMissingTarget,
      status: 403,
      code: 'SECURITY_005',
    });

    await withScreen([read, filteredRead, denied], async (screen) => {
      const { page, main } = screen;
      await openRecommendations(screen, read);
      const notes = pouchRow(main).getByRole('cell').nth(8);
      await textIsVisible(notes, 'AI 설명');
      await textIsVisible(notes, explanation);
      assert.equal(await notes.locator('strong').count(), 0);
      assert.equal(
        await notes.locator('time').getAttribute('datetime'),
        '2026-12-02T05:30:00.123Z',
      );
      assert.equal(await notes.locator('time').innerText(), '2026. 12. 2. 오후 2:30');
      assert.equal(await pouchRow(main).getByRole('cell').nth(1).innerText(), '1,307개');
      assert.equal(await main.getByText(missingTime, { exact: true }).count(), 0);
      await textIsVisible(main, '2건');

      const pendingFilter = pendingResponse(page, filteredRead);
      await main.getByRole('link', { name: '납기 입력 필요', exact: true }).click();
      await assertResponse(pendingFilter, filteredRead);
      const binRow = recommendationsTable(main).getByRole('row').filter({ hasText: '합성 수납함' });
      await textIsVisible(binRow.getByRole('cell').nth(8), filteredExplanation);
      assert.equal(
        await binRow.locator('time').getAttribute('datetime'),
        '2026-12-02T05:45:00.000Z',
      );
      assert.equal(await pouchRow(main).count(), 0);
      assert.equal(await main.getByText(explanation, { exact: true }).count(), 0);
      await textIsVisible(main, '1건');

      const pendingDenial = pendingResponse(page, denied);
      await main.getByRole('button', { name: '새로 고침', exact: true }).click();
      await assertResponse(pendingDenial, denied);
      await textIsVisible(main.getByRole('status'), forbiddenLabel);
      assert.equal(await main.getByText(filteredExplanation, { exact: true }).count(), 0);
      assert.equal(await recommendationsTable(main).count(), 0);
    });
  },
);

test(
  '계산이 끝난 빈 목록에서는 계산 기준과 빈 목록 안내를 표시한다',
  { timeout: 30_000 },
  async () => {
    const read = listRead({ status: 200, dataBody: snapshot([]) });
    await withScreen([read], async (screen) => {
      await openRecommendations(screen, read);
      const { main } = screen;
      await assertBasis(main);
      await textIsVisible(main, emptyLabel);
      assert.equal(await recommendationsTable(main).count(), 0);
      assert.equal(await main.getByText('아직 계산 전입니다.', { exact: true }).count(), 0);
      assert.equal(await main.getByRole('alert').count(), 0);
    });
  },
);

test(
  '목록 GET 503은 실패 안내를 표시하고 다시 불러오기를 눌러 같은 목록을 읽는다',
  { timeout: 30_000 },
  async () => {
    const failed = listRead({ status: 503, code: 'GATEWAY_002' });
    const recovered = listRead();
    await withScreen([failed, recovered], async (screen) => {
      await openRecommendations(screen, failed);
      const { page, main } = screen;
      const alert = main.getByRole('alert');
      await textIsVisible(alert, loadFailed);
      assert.equal(await recommendationsTable(main).count(), 0);
      assert.equal(await main.getByText(emptyLabel, { exact: true }).count(), 0);
      await page.clock.fastForward(10_000);
      await assertTrace(screen, [failed]);

      const pending = pendingResponse(page, recovered);
      await alert.getByRole('button', { name: '다시 불러오기', exact: true }).click();
      await assertResponse(pending, recovered);
      await assertRecommendations(main);
      assert.equal(await alert.count(), 0);
      assert.equal(page.url(), pageUrl);
    });
  },
);

test(
  '선택한 SKU의 설정을 저장하면 새 설정과 기존 추천 스냅숏을 표시한다',
  { timeout: 30_000 },
  async () => {
    const read = listRead();
    const unconfiguredRead = { ...initialRead, dataBody: setting(null, null, null) };
    const body = { leadTimeDays: 31, incomingQuantity: 0 };
    const put = {
      method: 'PUT',
      target: SETTING_TARGET,
      body,
      status: 200,
      dataBody: setting(31, 0, '2026-12-02T06:00:00Z'),
    };
    await withScreen([read, unconfiguredRead, put], async (screen) => {
      await openRecommendations(screen, read);
      const panel = await openSetting(screen, unconfiguredRead);
      const clear = panel.getByRole('button', { name: '설정 지우기', exact: true });
      assert.equal(await clear.count(), 0);
      const pending = pendingResponse(screen.page, put);
      await submitSetting(panel, body);
      await assertResponse(pending, put);
      await textIsVisible(panel.getByRole('status'), savedLabel);
      await assertSettingFields(panel, put.dataBody);
      await clear.waitFor({ state: 'visible' });
      await screen.page.clock.fastForward(10_000);
      await assertRecommendations(screen.main);
    });
  },
);

test(
  '설정 PUT 409이면 같은 SKU의 최신 값을 GET하고 추가 PUT 없이 입력을 갱신한다',
  { timeout: 30_000 },
  async () => {
    const read = listRead();
    const body = { leadTimeDays: 16, incomingQuantity: 19 };
    const put = {
      method: 'PUT',
      target: SETTING_TARGET,
      body,
      status: 409,
      code: 'STOCK_REORDER_002',
    };
    const latestRead = {
      ...initialRead,
      dataBody: setting(13, 21, '2026-12-02T06:05:00Z'),
    };
    await withScreen([read, initialRead, put, latestRead], async (screen) => {
      await openRecommendations(screen, read);
      const panel = await openSetting(screen);
      const pendingPut = pendingResponse(screen.page, put);
      const pendingLatest = pendingResponse(screen.page, latestRead);
      await submitSetting(panel, body);
      await assertResponse(pendingPut, put);
      await assertResponse(pendingLatest, latestRead);
      await textIsVisible(panel.getByRole('status'), conflictLabel);
      await assertSettingFields(panel, latestRead.dataBody);
      assert.ok(await panel.getByRole('button', { name: '저장', exact: true }).isEnabled());
      await screen.page.clock.fastForward(10_000);
      await assertRecommendations(screen.main);
    });
  },
);

test(
  '대표 운영자의 연속 클릭은 원래 계산 시각으로 한 번만 접수되고 기존 작업 상세를 연다',
  { timeout: 30_000 },
  async () => {
    const read = listRead();
    const held = Promise.withResolvers();
    const heldObservation = Promise.withResolvers();
    const post = explanationPost({ status: 202, dataBody: { jobId }, hold: held.promise });
    const observation = { ...jobRead, hold: heldObservation.promise };
    await withScreen(
      [read, post, observation, jobRead],
      async (screen) => {
        const { page, main } = screen;
        try {
          await openRecommendations(screen, read);
          const button = explanationButton(main);
          const pending = pendingResponse(page, post);
          await button.evaluate((element) => {
            element.click();
            element.click();
          });
          await textIsVisible(pouchRow(main), '요청 중…');
          assert.ok(await button.isDisabled());
          assert.equal(await main.getByRole('link', { name: /작업 상태 보기$/ }).count(), 0);
          const observing = page.waitForRequest(
            (request) => request.url() === origin + jobTarget && request.method() === 'GET',
          );
          void observing.catch(() => {});
          held.resolve();
          await assertResponse(pending, post);
          await observing;

          const receipt = pouchRow(main).getByRole('link', { name: /작업 상태 보기$/ });
          assert.equal(await receipt.getAttribute('href'), `/jobs/${jobId}`);
          const pendingJob = pendingResponse(page, jobRead);
          await receipt.click();
          await assertResponse(pendingJob, jobRead);
          assert.equal(page.url(), `${origin}/jobs/${jobId}`);
          await main.getByRole('heading', { name: '재주문 추천 설명', exact: true }).waitFor();
          await main.getByText('성공', { exact: true }).first().waitFor();
          const pendingOldJob = pendingResponse(page, observation);
          heldObservation.resolve();
          await assertResponse(pendingOldJob, observation);
          await page.clock.fastForward(10_000);
        } finally {
          held.resolve();
          heldObservation.resolve();
        }
      },
      'OWNER',
    );
  },
);

for (const terminal of [jobRead, failedJob]) {
  const succeeded = terminal.dataBody.status.code === 'SUCCEEDED';
  const outcomeLabel = succeeded
    ? '설명 생성 작업이 완료되었습니다.'
    : '설명 생성 작업이 실패했습니다.';
  test(
    `추천 화면에 머물면 설명 작업 ${terminal.dataBody.status.code} 뒤 저장 목록을 한 번 읽는다`,
    { timeout: 30_000 },
    async () => {
      const read = listRead();
      const post = explanationPost({ status: 202, dataBody: { jobId } });
      const [pouch, bin] = snapshot().suggestions.contents;
      const explanation = '입고 예정과 납기를 확인하세요. 합성 설명의 수량은 999개입니다.';
      const explanationGeneratedAt = '2026-12-02T05:32:00Z';
      const reloaded = succeeded
        ? listRead({
            status: 200,
            dataBody: snapshot([{ ...pouch, explanation, explanationGeneratedAt }, bin]),
          })
        : listRead();
      await withScreen(
        [read, post, runningJob, terminal, reloaded],
        async (screen) => {
          const { page, main } = screen;
          await openRecommendations(screen, read);
          const pendingPost = pendingResponse(page, post);
          const pendingRunning = pendingResponse(page, runningJob);
          await explanationButton(main).click();
          await assertResponse(pendingPost, post);
          await assertResponse(pendingRunning, runningJob);
          const pouch = pouchRow(main);
          const notes = pouch.getByRole('cell').nth(8);
          await notes
            .getByRole('status')
            .filter({ hasText: '설명 요청을 접수했습니다.' })
            .waitFor();
          assert.equal(await notes.getByText('AI 설명', { exact: true }).count(), 0);
          assert.equal(await notes.locator('time').count(), 0);
          assert.equal(await pouch.getByRole('cell').nth(1).innerText(), '1,307개');
          await assertTrace(screen, [read, post, runningJob]);

          const pendingTerminal = pendingResponse(page, terminal);
          const pendingReload = pendingResponse(page, reloaded);
          await page.clock.runFor(3_500);
          await assertResponse(pendingTerminal, terminal);
          await assertResponse(pendingReload, reloaded);
          await notes.getByRole('status').filter({ hasText: outcomeLabel }).waitFor();
          assert.equal(await page.url(), pageUrl);
          assert.equal(await pouch.getByRole('cell').nth(1).innerText(), '1,307개');
          assert.equal(await explanationButton(main).count(), 0);
          assert.equal(
            await notes.getByRole('link', { name: /작업 상태 보기$/ }).getAttribute('href'),
            `/jobs/${jobId}`,
          );
          if (succeeded) {
            await textIsVisible(notes, explanation);
            assert.equal(
              await notes.locator('time').getAttribute('datetime'),
              '2026-12-02T05:32:00.000Z',
            );
          } else {
            assert.equal(await notes.getByText('AI 설명', { exact: true }).count(), 0);
            assert.equal(await notes.locator('time').count(), 0);
            assert.equal(
              await notes.getByText(terminal.dataBody.notice, { exact: true }).count(),
              0,
            );
          }
          await page.clock.fastForward(10_000);
        },
        'OWNER',
      );
    },
  );
}

test(
  '설명 요청 409가 오면 목록만 새로 읽고 다음 클릭부터 새 계산 시각으로 요청한다',
  { timeout: 30_000 },
  async () => {
    const read = listRead();
    const conflict = explanationPost({ status: 409, code: 'STOCK_REORDER_006' });
    const held = Promise.withResolvers();
    const newCalculatedAt = '2026-12-02T06:25:00.123456Z';
    const latest = listRead({
      status: 200,
      dataBody: { ...snapshot(), calculatedAt: newCalculatedAt },
      hold: held.promise,
    });
    const retry = explanationPost({ status: 202, dataBody: { jobId } }, newCalculatedAt);
    await withScreen(
      [read, conflict, latest, retry, runningJob],
      async (screen) => {
        const { page, main } = screen;
        try {
          await openRecommendations(screen, read);
          const pendingPost = pendingResponse(page, conflict);
          const pendingRead = pendingResponse(page, latest);
          await explanationButton(main).click();
          await assertResponse(pendingPost, conflict);
          await textIsVisible(main.getByRole('alert'), explanationConflictLabel);
          assert.equal(await explanationButton(main).count(), 0);
          held.resolve();
          await assertResponse(pendingRead, latest);
          await explanationButton(main).waitFor();
          await page.clock.fastForward(10_000);
          await assertTrace(screen, [read, conflict, latest]);

          const pendingRetry = pendingResponse(page, retry);
          const pendingObservation = pendingResponse(page, runningJob);
          await explanationButton(main).click();
          await assertResponse(pendingRetry, retry);
          await assertResponse(pendingObservation, runningJob);
          await pouchRow(main)
            .getByRole('link', { name: /작업 상태 보기$/ })
            .waitFor();
        } finally {
          held.resolve();
        }
      },
      'OWNER',
    );
  },
);

for (const [status, code, notice] of [
  [403, 'SECURITY_005', '권한이 없어 처리하지 못했습니다.'],
  [503, 'STOCK_REORDER_007', '지금은 설명을 요청할 수 없습니다. 잠시 후 다시 시도해 주세요.'],
]) {
  test(
    `설명 요청 ${status}는 일반 안내를 보여 주고 자동으로 요청하지 않는다`,
    { timeout: 30_000 },
    async () => {
      const read = listRead();
      const post = explanationPost({ status, code });
      await withScreen(
        [read, post],
        async (screen) => {
          const { page, main } = screen;
          await openRecommendations(screen, read);
          const pending = pendingResponse(page, post);
          await explanationButton(main).click();
          await assertResponse(pending, post);
          await textIsVisible(main.getByRole('alert'), notice);
          assert.equal(await main.getByText(code, { exact: true }).count(), 0);
          assert.equal(await main.getByRole('link', { name: /작업 상태 보기$/ }).count(), 0);
          assert.equal(await explanationButton(main).count(), status === 403 ? 0 : 1);
          await page.clock.fastForward(10_000);
        },
        'OWNER',
      );
    },
  );
}

test(
  '매니저는 추천 목록을 읽을 수 있지만 AI 설명 요청 버튼이 없다',
  { timeout: 30_000 },
  async () => {
    const read = listRead();
    await withScreen(
      [read],
      async (screen) => {
        await openRecommendations(screen, read);
        await assertRecommendations(screen.main);
        assert.equal(await screen.main.getByRole('button', { name: /AI 설명 요청$/ }).count(), 0);
        await screen.page.clock.fastForward(10_000);
      },
      'MANAGER',
    );
  },
);
