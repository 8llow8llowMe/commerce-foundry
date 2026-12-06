// frontend/ 에서 pnpm --filter @cf/admin build 뒤 실행한다. Node 24와 로컬 Chromium이 필요하다.
// driver_dir=$(mktemp -d)
// npm install --prefix "$driver_dir" --no-audit --no-fund playwright-core@1.62.1
// NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//   node --test apps/admin/src/components/support/ConversationRefresh.browser.mjs
// 포트 3474를 사용 중이면 CF_SUPPORT_REFRESH_PORT로 다른 로컬 포트를 지정한다.

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { resolve } from 'node:path';
import { after, before, test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import {
  CONVERSATION_ID,
  CONVERSATIONS_PATH,
  DETAIL_PATH,
  LOOPBACK,
  OPERATOR_HEADER,
  OPERATOR_ID,
  holdResponse,
  messagePage,
  messagesTarget,
  operatorCookie,
  startRefreshGateway,
} from './conversation-refresh-browser-gateway.mjs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const port = Number(process.env.CF_SUPPORT_REFRESH_PORT ?? 3474);
assert.ok(Number.isInteger(port) && port > 0 && port <= 65535, 'Invalid CF_SUPPORT_REFRESH_PORT');
const origin = `http://${LOOPBACK}:${port}`;
const pageUrl = `${origin}/support/conversations/${CONVERSATION_ID}`;
const initial = '처음 저장된 합성 메시지';
const initialPage = messagePage(0, [[1, initial]], 1);
const forbiddenLabel = '이 기능을 사용할 권한이 없습니다.';
const refreshLabel = '새 메시지 확인';
const pollMs = 10_000;
const catchUpMs = 1_000;

let gateway;
let runtime;
let next;
let browser;

async function withDeadline(promise, seconds, message) {
  return Promise.race([
    promise,
    delay(seconds * 1000, null, { ref: false }).then(() => assert.fail(message)),
  ]);
}

before(async () => {
  gateway = await startRefreshGateway();
  const app = resolve(import.meta.dirname, '../../..');
  runtime = await mkdtemp(resolve(tmpdir(), 'cf-support-refresh-'));
  const standalone = resolve(runtime, 'apps/admin');
  await cp(resolve(app, '.next/standalone'), runtime, { recursive: true, verbatimSymlinks: true });
  await cp(resolve(app, '.next/static'), resolve(standalone, '.next/static'), { recursive: true });
  next = spawn(process.execPath, ['server.js'], {
    cwd: standalone,
    env: {
      HOSTNAME: LOOPBACK,
      PORT: String(port),
      GATEWAY_URL: gateway.origin,
      NEXT_TELEMETRY_DISABLED: '1',
    },
    stdio: ['ignore', 'pipe', 'inherit'],
  });
  const ready = Promise.withResolvers();
  let output = '';
  next.stdout.on('data', (chunk) => {
    output += chunk;
    if (output.includes('Ready in')) ready.resolve();
  });
  next.once('error', ready.reject);
  next.once('exit', (code) => ready.reject(new Error(`어드민 실행 종료 (${code})\n${output}`)));
  await withDeadline(ready.promise, 30, '어드민 시작 시간 초과');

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
      if (next?.pid && next.exitCode === null && next.signalCode === null) {
        const stopped = once(next, 'exit');
        next.kill();
        await stopped;
      }
    } finally {
      await gateway?.close();
      if (runtime) await rm(runtime, { recursive: true, force: true });
    }
  }
});

async function staffContext() {
  const context = await browser.newContext({ serviceWorkers: 'block' });
  await context.route('**/*', (route) => {
    const url = new URL(route.request().url());
    // 콘솔 셸의 알림 스트림은 상담 조회 테스트에서 연결하지 않는다.
    return url.origin !== origin || url.pathname === '/api/v1/admin/notifications/stream'
      ? route.abort()
      : route.continue();
  });
  await context.addCookies([operatorCookie(origin)]);
  return context;
}

function supportResponse(page, target) {
  const response = page.waitForResponse(
    (result) => result.request().method() === 'GET' && result.url() === origin + target,
  );
  // 다른 검증이 먼저 실패하면 정리 중에 닫히는 응답 대기까지 거절될 수 있다.
  void response.catch(() => {});
  return response;
}

async function assertSupportResponse(pending, status) {
  const response = await pending;
  assert.equal(response.status(), status, response.url());
  assert.equal(await response.headerValue('cache-control'), 'private, no-store');
  assert.equal(await response.finished(), null);
  return response;
}

async function openConversation(context) {
  const page = await context.newPage();
  page.setDefaultTimeout(8_000);
  await page.clock.install({ time: new Date('2026-01-01T00:00:00Z') });
  await page.clock.pauseAt(new Date('2026-01-01T00:01:00Z'));
  const requests = [];
  page.on('request', (request) => {
    if (new URL(request.url()).pathname.startsWith(CONVERSATIONS_PATH)) requests.push(request);
  });
  const detailRead = supportResponse(page, DETAIL_PATH);
  const historyRead = supportResponse(page, messagesTarget(0));
  assert.equal((await page.goto(pageUrl)).status(), 200);
  await assertSupportResponse(detailRead, 200);
  await assertSupportResponse(historyRead, 200);
  const overview = page.getByRole('region', { name: '상담 정보' });
  const history = page.getByRole('region', { name: '대화 이력' });
  await overview.getByText('내 담당', { exact: true }).waitFor();
  await assertHistory(history, [initial]);
  await history.getByRole('button', { name: refreshLabel, exact: true }).waitFor();
  return { page, overview, history, requests };
}

async function assertHistory(history, expected) {
  await history.getByText(expected.at(-1), { exact: true }).first().waitFor();
  assert.deepEqual(
    await history.getByRole('listitem').locator('p:last-child').allTextContents(),
    expected,
  );
}

async function assertTrace(screen, scenario, cursors) {
  const targets = [DETAIL_PATH, ...cursors.map(messagesTarget)];
  assert.deepEqual(
    screen.requests.map((request) => [request.method(), request.url()]),
    targets.map((target) => ['GET', origin + target]),
    'Chromium → 어드민 BFF',
  );
  for (const request of screen.requests) {
    assert.equal(await request.headerValue(OPERATOR_HEADER), OPERATOR_ID);
  }
  assert.deepEqual(
    scenario.requests,
    targets.map((target) => ({
      method: 'GET',
      target,
      operator: OPERATOR_ID,
      cookie: null,
      guard: null,
    })),
    '어드민 BFF → 합성 게이트웨이',
  );
}

async function assertAutomaticRead(screen, scenario, previousCursors, cursor, wait, status = 200) {
  const response = supportResponse(screen.page, messagesTarget(cursor));
  await screen.page.clock.runFor(wait - 1);
  await assertTrace(screen, scenario, previousCursors);
  await screen.page.clock.runFor(1);
  return assertSupportResponse(response, status);
}

test(
  '마지막 페이지 이후 자동 GET으로 밀린 페이지를 읽고 메시지를 순번대로 한 번씩 표시한다',
  { timeout: 45_000 },
  async () => {
    const second = '따라잡은 두 번째 메시지';
    const third = '따라잡은 세 번째 메시지';
    const fourth = '따라잡은 네 번째 메시지';
    const fifth = '따라잡은 다섯 번째 메시지';
    const scenario = gateway.use([
      initialPage,
      // 순서가 뒤섞이고 경계 순번이 반복돼도 대화 이력에는 순번대로 한 번씩만 나와야 한다.
      messagePage(
        1,
        [
          [3, third],
          [2, second],
        ],
        3,
        5,
      ),
      messagePage(
        3,
        [
          [5, fifth],
          [3, third],
          [4, fourth],
        ],
        5,
      ),
    ]);
    const context = await staffContext();
    try {
      const screen = await openConversation(context);
      await assertAutomaticRead(screen, scenario, [0], 1, pollMs);
      await assertHistory(screen.history, [initial, second, third]);
      await screen.history.getByRole('button', { name: '다음 메시지 보기', exact: true }).waitFor();

      await assertAutomaticRead(screen, scenario, [0, 1], 3, catchUpMs);
      await assertHistory(screen.history, [initial, second, third, fourth, fifth]);
      await screen.history.getByRole('button', { name: refreshLabel, exact: true }).waitFor();
      await assertTrace(screen, scenario, [0, 1, 3]);
    } finally {
      await context.close();
    }
  },
);

test(
  '자동 GET이 429이면 Retry-After 이후에도 멈추고 같은 커서의 수동 GET이 성공하면 자동 조회를 재개한다',
  { timeout: 45_000 },
  async () => {
    const recovered = '수동 재시도로 합류한 메시지';
    const subsequent = '자동 조회 재개 후 합류한 메시지';
    const scenario = gateway.use([
      initialPage,
      { cursor: 1, status: 429, code: 'GATEWAY_006', headers: { 'retry-after': '2' } },
      messagePage(1, [[2, recovered]], 2),
      messagePage(2, [[3, subsequent]], 3),
    ]);
    const context = await staffContext();
    try {
      const screen = await openConversation(context);
      const { page, history } = screen;
      const limited = await assertAutomaticRead(screen, scenario, [0], 1, pollMs, 429);
      assert.equal(await limited.headerValue('retry-after'), '2');
      assert.equal((await limited.json()).dataHeader.resultCode, 'GATEWAY_006');
      const notice = history
        .getByRole('alert')
        .getByText('요청이 많습니다. 잠시 후 다시 시도해 주세요.');
      await notice.waitFor();
      await assertHistory(history, [initial]);
      const retry = history.getByRole('button', { name: '다시 불러오기', exact: true });
      assert.ok(await retry.isDisabled());

      await page.clock.runFor(1_999);
      assert.ok(await retry.isDisabled());
      await page.clock.runFor(1);
      await retry.and(page.locator('button:enabled')).waitFor();
      await page.clock.runFor(3 * pollMs);
      await notice.waitFor();
      await assertTrace(screen, scenario, [0, 1]);

      const manual = supportResponse(page, messagesTarget(1));
      await retry.click();
      await assertSupportResponse(manual, 200);
      await assertHistory(history, [initial, recovered]);
      assert.equal(await notice.count(), 0);

      await assertAutomaticRead(screen, scenario, [0, 1, 1], 2, pollMs);
      await assertHistory(history, [initial, recovered, subsequent]);
      await assertTrace(screen, scenario, [0, 1, 1, 2]);
    } finally {
      await context.close();
    }
  },
);

test(
  '메시지 GET이 403이면 상담 정보와 이력이 사라지고 늦은 GET 응답 뒤에도 비어 있다',
  { timeout: 45_000 },
  async () => {
    const stale = '권한 거부 뒤에 반환되는 합성 메시지';
    const held = holdResponse(messagePage(1, [[2, stale]], 2));
    const scenario = gateway.use([
      initialPage,
      held,
      { cursor: 1, status: 403, code: 'SECURITY_005' },
    ]);
    const context = await staffContext();
    try {
      const screen = await openConversation(context);
      const { page, overview, history } = screen;
      await page.clock.runFor(pollMs);
      await withDeadline(held.arrived, 8, '자동 GET이 합성 게이트웨이에 도착하지 않았습니다.');
      await assertTrace(screen, scenario, [0, 1]);
      const automatic = screen.requests.at(-1);
      const canceled = page.waitForEvent('requestfailed', (request) => request === automatic);
      void canceled.catch(() => {});

      // 자동 조회가 응답을 기다리는 동안 보이는 새 메시지 확인 버튼으로 같은 커서를 다시 읽는다.
      const denied = supportResponse(page, messagesTarget(1));
      await history.getByRole('button', { name: refreshLabel, exact: true }).click();
      const rejected = await assertSupportResponse(denied, 403);
      assert.equal((await rejected.json()).dataHeader.resultCode, 'SECURITY_005');
      assert.equal((await canceled).failure()?.errorText, 'net::ERR_ABORTED');
      const deniedNotice = page.getByRole('status').getByText(forbiddenLabel, { exact: true });
      await deniedNotice.waitFor();
      assert.equal(await overview.count(), 0);
      assert.equal(await history.count(), 0);
      assert.equal(await page.getByText(initial, { exact: true }).count(), 0);

      // Chromium에서 취소됐던 요청의 200 응답은 안내가 표시된 뒤에 게이트웨이에서 내보낸다.
      held.release();
      assert.equal(
        await withDeadline(held.finished, 8, '합성 게이트웨이가 늦은 응답을 보내지 못했습니다.'),
        200,
      );
      assert.equal(await automatic.response(), null);
      await page.clock.runFor(3 * pollMs);
      await deniedNotice.waitFor();
      assert.equal(page.url(), pageUrl);
      assert.equal(await overview.count(), 0);
      assert.equal(await history.count(), 0);
      assert.equal(await page.getByText(initial, { exact: true }).count(), 0);
      assert.equal(await page.getByText(stale, { exact: true }).count(), 0);
      await assertTrace(screen, scenario, [0, 1, 1]);
    } finally {
      held.release();
      await context.close();
    }
  },
);
