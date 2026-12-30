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
  INBOX_TARGET,
  LOOPBACK,
  MINE_TARGET,
  OPERATOR_HEADER,
  OPERATOR_ID,
  handoffDetail,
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
const resumeLabel = '메시지 자동 갱신 다시 시작';
const previousMessagesLabel = '이전에 확인한 메시지입니다.';
const emptyMessagesLabel = '조회된 고객·상담원 메시지가 없습니다.';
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

async function operatorContext(role = 'STAFF', viewport, { notifications = false } = {}) {
  const context = await browser.newContext({ serviceWorkers: 'block', viewport });
  await context.route('**/*', (route) => {
    const url = new URL(route.request().url());
    // 콘솔 셸의 알림 스트림은 상담 조회 테스트에서 연결하지 않는다.
    return url.origin !== origin ||
      (!notifications && url.pathname === '/api/v1/admin/notifications/stream')
      ? route.abort()
      : route.continue();
  });
  await context.addCookies([operatorCookie(origin, role)]);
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

async function assertSupportResponse(pending, status, cacheControl = 'private, no-store') {
  const response = await pending;
  assert.equal(response.status(), status, response.url());
  assert.equal(await response.headerValue('cache-control'), cacheControl);
  assert.equal(await response.finished(), null);
  return response;
}

/** 상담 목록 · 상세 · 메시지 조회. 따로 읽는 AI 답변(#472) · 본문 삭제 보류는 이 시험의 순서와 관계없다 */
function isConversationRead(request) {
  const { pathname } = new URL(request.url());
  return (
    pathname.startsWith(CONVERSATIONS_PATH) && !/\/(?:ai-answers|retention-holds)$/.test(pathname)
  );
}

async function openConversation(context, expected = [initial], buttonLabel = refreshLabel) {
  const page = await context.newPage();
  page.setDefaultTimeout(8_000);
  await page.clock.install({ time: new Date('2026-01-01T00:00:00Z') });
  await page.clock.pauseAt(new Date('2026-01-01T00:01:00Z'));
  const requests = [];
  page.on('request', (request) => {
    if (isConversationRead(request)) requests.push(request);
  });
  const detailRead = supportResponse(page, DETAIL_PATH);
  const historyRead = supportResponse(page, messagesTarget(0));
  assert.equal((await page.goto(pageUrl)).status(), 200);
  await assertSupportResponse(detailRead, 200);
  await assertSupportResponse(historyRead, 200);
  const overview = page.getByRole('region', { name: '상담 정보' });
  const history = page.getByRole('region', { name: '대화 이력' });
  await overview.getByText('내 담당', { exact: true }).waitFor();
  await assertHistory(history, expected);
  await history.getByRole('button', { name: buttonLabel, exact: true }).waitFor();
  return { page, overview, history, requests };
}

async function assertHistory(history, expected) {
  await history.getByText(expected.at(-1), { exact: true }).first().waitFor();
  assert.deepEqual(
    await history.getByRole('listitem').locator('p:last-child').allTextContents(),
    expected,
  );
}

/**
 * 처음 상세 조회 뒤의 상세 GET 은 자동 재조회(30초 · 새 메시지)라 메시지 조회와 순서가 섞인다.
 * 메시지 조회의 커서 순서만 그대로 맞춰 보고, 상세 재조회는 계정 헤더 · 전달 내용만 확인한다.
 */
function withoutDetailRefresh(entries, targetOf) {
  return entries.filter((entry, index) => index === 0 || targetOf(entry) !== DETAIL_PATH);
}

/** 게이트웨이에 닿은 조회. 쿠키 · 화면 계정 헤더는 BFF 에서 떼고 운영자 토큰만 싣는다 */
function forwarded(target) {
  return { method: 'GET', target, operator: OPERATOR_ID, cookie: null, guard: null };
}

async function assertTrace(screen, scenario, cursors) {
  const targets = [DETAIL_PATH, ...cursors.map((cursor) => messagesTarget(cursor))];
  assert.deepEqual(
    withoutDetailRefresh(screen.requests, (request) => request.url().slice(origin.length)).map(
      (request) => [request.method(), request.url()],
    ),
    targets.map((target) => ['GET', origin + target]),
    'Chromium → 어드민 BFF',
  );
  for (const request of screen.requests) {
    assert.equal(await request.headerValue(OPERATOR_HEADER), OPERATOR_ID);
  }
  assert.deepEqual(
    withoutDetailRefresh(scenario.requests, ({ target }) => target),
    targets.map(forwarded),
    '어드민 BFF → 합성 게이트웨이',
  );
  for (const request of scenario.requests.filter(({ target }) => target === DETAIL_PATH)) {
    assert.deepEqual(request, forwarded(DETAIL_PATH));
  }
}

async function assertAutomaticRead(screen, scenario, previousCursors, cursor, wait, status = 200) {
  const response = supportResponse(screen.page, messagesTarget(cursor));
  await screen.page.clock.runFor(wait - 1);
  await assertTrace(screen, scenario, previousCursors);
  await screen.page.clock.runFor(1);
  return assertSupportResponse(response, status);
}

async function setConnectivity(context, page, offline) {
  const event = offline ? 'offline' : 'online';
  await page.evaluate((event) => {
    window.__supportConnectivity = new Promise((resolve) =>
      window.addEventListener(event, resolve, { once: true }),
    );
  }, event);
  await context.setOffline(offline);
  await withDeadline(
    page.evaluate(() => window.__supportConnectivity),
    8,
    `${event} 시간 초과`,
  );
  assert.equal(await page.evaluate(() => navigator.onLine), !offline);
}

test(
  '브라우저 재연결은 보류 중인 자동 조회를 취소하고 마지막 커서부터 복구한다',
  { timeout: 45_000 },
  async () => {
    const followup = '이어서 찾은 고객의 합성 메시지';
    const backlog = Array.from({ length: 20 }, (_, index) => {
      const seq = index + 4;
      const author = index % 2 ? ['AGENT', '상담원'] : ['CUSTOMER', '고객'];
      return [seq, `재연결 후 합성 메시지 ${seq}`, author];
    });
    const recovered = [initial, ...backlog.map(([, content]) => content)];
    // 공개되지 않는 순번이 뒤에 있어도 공개 메시지의 마지막 페이지일 수 있다.
    const initialTail = messagePage(0, [[1, initial]], 1, 3);
    initialTail.dataBody.hasNext = false;
    const late = holdResponse(messagePage(1, [backlog[0]], 4));
    const last = messagePage(23, [[25, followup]], 25, 26);
    last.dataBody.hasNext = false;
    const scenario = gateway.use([
      initialTail,
      late,
      { cursor: 1, status: 503 },
      messagePage(1, backlog, 23, 26),
      last,
    ]);
    const context = await operatorContext();
    try {
      const screen = await openConversation(context);
      const { page, history, requests } = screen;
      await page.clock.runFor(pollMs);
      await withDeadline(late.arrived, 8, '연결 중 기존 자동 GET이 도착하지 않았습니다.');
      const previous = requests.at(-1);
      const canceled = page.waitForEvent('requestfailed', (request) => request === previous);
      void canceled.catch(() => {});

      await setConnectivity(context, page, true);
      await page.clock.runFor(pollMs * 2);
      await assertTrace(screen, scenario, [0, 1]);
      await assertHistory(history, [initial]);

      const reopened = supportResponse(page, messagesTarget(1));
      await setConnectivity(context, page, false);
      await page.clock.runFor(1);
      await assertSupportResponse(reopened, 503);
      assert.equal((await canceled).failure()?.errorText, 'net::ERR_ABORTED');
      const failure = history
        .getByRole('alert')
        .getByText('메시지를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.');
      await failure.waitFor();
      await history.getByText(previousMessagesLabel, { exact: true }).waitFor();
      await assertHistory(history, [initial]);

      // 이미 취소한 요청이 서버에서 뒤늦게 끝나도 화면의 오류 상태나 조회 커서를 바꾸지 않는다.
      late.release();
      assert.equal(
        await withDeadline(late.finished, 8, '이전 자동 GET의 응답 종료 시간 초과'),
        200,
      );
      assert.equal(await previous.response(), null);
      assert.equal(await failure.isVisible(), true);
      await assertHistory(history, [initial]);
      await assertAutomaticRead(screen, scenario, [0, 1, 1], 1, pollMs);
      await assertHistory(history, recovered);
      await history.getByRole('alert').waitFor({ state: 'hidden' });
      await assertAutomaticRead(screen, scenario, [0, 1, 1, 1], 23, catchUpMs);
      await assertHistory(history, [...recovered, followup]);
      assert.deepEqual(
        await history.getByRole('listitem').locator('p:first-child').allTextContents(),
        ['고객', ...backlog.map(([, , [, author]]) => author), '고객'],
      );
      assert.equal(await history.getByText(previousMessagesLabel, { exact: true }).count(), 0);
      await assertTrace(screen, scenario, [0, 1, 1, 1, 23]);
    } finally {
      late.release();
      await context.close();
    }
  },
);

for (const hasNext of [false, true]) {
  const buttonLabel = hasNext ? '다음 메시지 보기' : refreshLabel;
  test(
    `수동 이력 조회 중 연결이 끊기면 마지막 커서부터 다시 읽는다 (${buttonLabel})`,
    { timeout: 45_000 },
    async () => {
      const customer = '연결 복구 뒤 읽은 고객 메시지';
      const agent = '연결 복구 뒤 읽은 상담원 메시지';
      const entries = hasNext
        ? Array.from({ length: 20 }, (_, index) => [index + 1, `저장된 합성 메시지 ${index + 1}`])
        : [[1, initial]];
      const existing = entries.map(([, content]) => content);
      const cursor = entries.at(-1)[0];
      const customerRow = [cursor + 1, customer];
      const recoveredCursor = cursor + 3;
      const late = holdResponse(messagePage(cursor, [customerRow], cursor + 1));
      const scenario = gateway.use([
        messagePage(0, entries, cursor, cursor + Number(hasNext)),
        late,
        messagePage(
          cursor,
          [customerRow, [recoveredCursor, agent, ['AGENT', '상담원']]],
          recoveredCursor,
        ),
        messagePage(recoveredCursor, [], recoveredCursor),
      ]);
      const context = await operatorContext();
      try {
        const screen = await openConversation(context, existing, buttonLabel);
        const { page, history, requests } = screen;
        await history.getByRole('button', { name: buttonLabel, exact: true }).click();
        await withDeadline(late.arrived, 8, '수동 GET이 도착하지 않았습니다.');
        const interrupted = requests.at(-1);
        const canceled = page.waitForEvent('requestfailed', (request) => request === interrupted);
        void canceled.catch(() => {});

        await setConnectivity(context, page, true);
        await page.clock.runFor(pollMs * 2);
        await assertTrace(screen, scenario, [0, cursor]);
        await assertHistory(history, existing);

        const resumed = supportResponse(page, messagesTarget(cursor));
        await setConnectivity(context, page, false);
        await page.clock.runFor(1);
        await assertSupportResponse(resumed, 200);
        assert.equal((await canceled).failure()?.errorText, 'net::ERR_ABORTED');
        await assertHistory(history, [...existing, customer, agent]);
        assert.deepEqual(
          await history.getByRole('listitem').locator('p:first-child').allTextContents(),
          [...entries.map(() => '고객'), '고객', '상담원'],
        );
        const refresh = history.getByRole('button', { name: refreshLabel, exact: true });
        assert.equal(await refresh.evaluate((button) => button === document.activeElement), true);
        assert.equal(await refresh.isEnabled(), true);

        late.release();
        assert.equal(await withDeadline(late.finished, 8, '이전 수동 응답 종료 시간 초과'), 200);
        assert.equal(await interrupted.response(), null);
        await assertHistory(history, [...existing, customer, agent]);
        await assertAutomaticRead(screen, scenario, [0, cursor, cursor], recoveredCursor, pollMs);
        await assertTrace(screen, scenario, [0, cursor, cursor, recoveredCursor]);
      } finally {
        late.release();
        await context.close();
      }
    },
  );
}

test(
  '마지막 페이지 이후 자동 GET으로 밀린 페이지를 읽고 메시지를 순번대로 한 번씩 표시한다',
  { timeout: 45_000 },
  async () => {
    const second = '따라잡은 두 번째 메시지';
    const third = '따라잡은 세 번째 메시지';
    const fourth = '따라잡은 네 번째 메시지';
    const fifth = '따라잡은 다섯 번째 메시지';
    const scenario = gateway.use(
      [
        initialPage,
        // 순서가 뒤섞이고 경계 순번이 반복돼도 대화 이력에는 순번대로 한 번씩만 나와야 한다.
        messagePage(
          1,
          [
            [3, third, ['AGENT', '상담원']],
            [2, second],
          ],
          3,
          5,
        ),
        messagePage(
          3,
          [
            [5, fifth],
            [3, third, ['AGENT', '상담원']],
            [4, fourth],
          ],
          5,
        ),
      ],
      {
        conversations: [
          handoffDetail(CONVERSATION_ID, {
            reason: ['AI_FAILURE', 'AI 응답 실패'],
            actorType: ['SYSTEM', '자동 처리'],
            requestedAt: '2026-01-01T00:00:01Z',
            assigneeMemberId: OPERATOR_ID,
          }),
        ],
      },
    );
    const context = await operatorContext();
    try {
      const screen = await openConversation(context);
      const nextPage = screen.history.getByRole('button', {
        name: '다음 메시지 보기',
        exact: true,
      });
      const refresh = screen.history.getByRole('button', { name: refreshLabel, exact: true });
      const events = screen.page.getByRole('region', { name: '처리 이력' });
      await events.getByText(/자동 처리 · AI 응답 실패/).waitFor();
      await refresh.focus();
      await assertAutomaticRead(screen, scenario, [0], 1, pollMs);
      await assertHistory(screen.history, [initial, second, third]);
      await nextPage.waitFor();
      assert.equal(await nextPage.evaluate((node) => node === document.activeElement), true);

      await assertAutomaticRead(screen, scenario, [0, 1], 3, catchUpMs);
      await assertHistory(screen.history, [initial, second, third, fourth, fifth]);
      await refresh.waitFor();
      assert.equal(await refresh.evaluate((node) => node === document.activeElement), true);
      assert.deepEqual(
        await screen.history.getByRole('listitem').locator('p:first-child').allTextContents(),
        ['고객', '고객', '상담원', '고객', '고객'],
      );
      assert.equal(await events.getByText(/자동 처리 · AI 응답 실패/).count(), 1);
      await assertTrace(screen, scenario, [0, 1, 3]);
    } finally {
      await context.close();
    }
  },
);

test(
  '갱신 응답에 AI·시스템 본문이 섞여도 고객·상담원 대화와 시스템 처리 이력만 표시한다',
  { timeout: 45_000 },
  async () => {
    const agent = '화면에 표시할 합성 상담원 답변';
    const scenario = gateway.use(
      [
        initialPage,
        // 현재 계약에 없는 작성자가 섞인 응답도 본문을 노출하지 않는다.
        messagePage(
          1,
          [
            [2, '비표시 합성 AI 답변', ['AI', 'AI']],
            [3, '비표시 합성 시스템 본문', ['SYSTEM', '시스템']],
            [4, agent, ['AGENT', '상담원']],
          ],
          4,
        ),
      ],
      {
        conversations: [
          handoffDetail(CONVERSATION_ID, {
            reason: ['AI_FAILURE', 'AI 응답 실패'],
            actorType: ['SYSTEM', '자동 처리'],
            requestedAt: '2026-01-01T00:00:01Z',
            assigneeMemberId: OPERATOR_ID,
          }),
        ],
      },
    );
    const context = await operatorContext();
    try {
      const screen = await openConversation(context);
      await assertAutomaticRead(screen, scenario, [0], 1, pollMs);
      await assertHistory(screen.history, [initial, agent]);
      assert.deepEqual(
        await screen.history.getByRole('listitem').locator('p:first-child').allTextContents(),
        ['고객', '상담원'],
      );
      await screen.page
        .getByRole('region', { name: '처리 이력' })
        .getByText(/자동 처리 · AI 응답 실패/)
        .waitFor();
      assert.equal(await screen.page.getByText(/비표시 합성/).count(), 0);
      await assertTrace(screen, scenario, [0, 1]);
    } finally {
      await context.close();
    }
  },
);

test(
  '자동 GET이 429이면 수동 재개가 실패한 뒤에도 멈추고 같은 커서의 수동 GET이 성공하면 재개한다',
  { timeout: 45_000 },
  async () => {
    const recovered = '수동 재시도로 합류한 메시지';
    const subsequent = '자동 조회 재개 후 합류한 메시지';
    const scenario = gateway.use([
      initialPage,
      { cursor: 1, status: 429, code: 'GATEWAY_006', headers: { 'retry-after': '2' } },
      { cursor: 1, status: 503, code: 'SUPPORT_FIXTURE_UNAVAILABLE' },
      messagePage(1, [[2, recovered]], 2),
      messagePage(2, [[3, subsequent]], 3),
    ]);
    const context = await operatorContext();
    try {
      const screen = await openConversation(context);
      const { page, history } = screen;
      await history.getByRole('button', { name: refreshLabel, exact: true }).focus();
      const limited = await assertAutomaticRead(screen, scenario, [0], 1, pollMs, 429);
      assert.equal(await limited.headerValue('retry-after'), '2');
      assert.equal((await limited.json()).dataHeader.resultCode, 'GATEWAY_006');
      const notice = history
        .getByRole('alert')
        .getByText('요청이 많아 메시지 자동 갱신을 일시 중지했습니다. 잠시 후 다시 시작해 주세요.');
      await notice.waitFor();
      await assertHistory(history, [initial]);
      const previous = history.getByText(previousMessagesLabel, { exact: true });
      await previous.waitFor();
      const retry = history.getByRole('button', { name: resumeLabel, exact: true });
      assert.ok(await retry.isDisabled());
      assert.equal(await retry.evaluate((node) => node === document.activeElement), true);
      await page.keyboard.press('Enter');
      await assertTrace(screen, scenario, [0, 1]);

      await page.clock.runFor(1_999);
      assert.ok(await retry.isDisabled());
      await page.clock.runFor(1);
      await retry.and(page.locator('button:not([aria-disabled="true"]):enabled')).waitFor();
      assert.equal(await retry.evaluate((node) => node === document.activeElement), true);
      await page.clock.runFor(3 * pollMs);
      await notice.waitFor();
      await assertTrace(screen, scenario, [0, 1]);

      const failed = supportResponse(page, messagesTarget(1));
      await page.keyboard.press('Enter');
      await assertSupportResponse(failed, 503);
      await history
        .getByRole('alert')
        .getByText('메시지를 불러오지 못했습니다. 자동 갱신이 일시 중지된 상태입니다.')
        .waitFor();
      await previous.waitFor();
      await assertHistory(history, [initial]);
      await page.evaluate(() => {
        window.dispatchEvent(new Event('online'));
        document.dispatchEvent(new Event('visibilitychange'));
      });
      await page.clock.runFor(3 * pollMs);
      await assertTrace(screen, scenario, [0, 1, 1]);

      const manual = supportResponse(page, messagesTarget(1));
      await page.keyboard.press('Enter');
      await assertSupportResponse(manual, 200);
      await assertHistory(history, [initial, recovered]);
      assert.equal(
        await history
          .getByRole('button', { name: refreshLabel, exact: true })
          .evaluate((node) => node === document.activeElement),
        true,
      );
      assert.equal(await notice.count(), 0);
      assert.equal(await previous.count(), 0);

      await assertAutomaticRead(screen, scenario, [0, 1, 1, 1], 2, pollMs);
      await assertHistory(history, [initial, recovered, subsequent]);
      await assertTrace(screen, scenario, [0, 1, 1, 1, 2]);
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
    const context = await operatorContext();
    try {
      const screen = await openConversation(context);
      const { page, overview, history } = screen;
      await page.clock.runFor(pollMs);
      await withDeadline(held.arrived, 8, '자동 GET이 합성 게이트웨이에 도착하지 않았습니다.');
      await assertTrace(screen, scenario, [0, 1]);
      await history.getByRole('status').getByText('메시지를 갱신하는 중…').waitFor();
      await history.getByText(previousMessagesLabel, { exact: true }).waitFor();
      await assertHistory(history, [initial]);
      const automatic = screen.requests.at(-1);
      const canceled = page.waitForEvent('requestfailed', (request) => request === automatic);
      void canceled.catch(() => {});

      // 자동 조회가 응답을 기다리는 동안 보이는 새 메시지 확인 버튼으로 같은 커서를 다시 읽는다.
      const denied = supportResponse(page, messagesTarget(1));
      await history.getByRole('button', { name: refreshLabel, exact: true }).focus();
      await page.keyboard.press('Enter');
      const rejected = await assertSupportResponse(denied, 403);
      assert.equal((await rejected.json()).dataHeader.resultCode, 'SECURITY_005');
      assert.equal((await canceled).failure()?.errorText, 'net::ERR_ABORTED');
      const deniedNotice = page.getByRole('status').getByText(forbiddenLabel, { exact: true });
      await deniedNotice.waitFor();
      const aiAnswerReads = [];
      page.on('request', (request) => {
        if (request.url().includes('/ai-answers')) aiAnswerReads.push(request.url());
      });
      const heading = page.getByRole('heading', { name: `상담 상세 #${CONVERSATION_ID}` });
      assert.equal(await heading.evaluate((node) => node === document.activeElement), true);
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
      // 권한이 거부된 뒤에는 상세 자동 재조회(30초)도 AI 답변 조회도 하지 않는다.
      assert.equal(scenario.requests.filter(({ target }) => target === DETAIL_PATH).length, 1);
      assert.deepEqual(aiAnswerReads, []);
    } finally {
      held.release();
      await context.close();
    }
  },
);

test(
  '상담 상세 GET의 일시 실패를 빈 이관 근거와 구분하고 같은 상담의 조회만 재시도한다',
  { timeout: 45_000 },
  async () => {
    const emptyId = '474';
    const emptyPath = `${CONVERSATIONS_PATH}/${emptyId}`;
    const emptyMessages = messagesTarget(0, emptyId);
    const hiddenMemberId = '9007199254740913';
    const current = handoffDetail(CONVERSATION_ID, {
      reason: ['CUSTOMER_REQUEST', '고객 요청'],
      actorType: ['CUSTOMER', '회원 고객'],
      requestedAt: '2026-01-01T00:00:01Z',
    });
    current.conversation.memberId = hiddenMemberId;
    current.conversation.messageCount = 1;
    current.events[0].actorMemberId = hiddenMemberId;
    current.conversation.customerType = current.events[0].actorType;
    const inboxSummary = handoffDetail(CONVERSATION_ID, {
      reason: ['AI_FAILURE', 'AI 응답 실패'],
      actorType: ['SYSTEM', '자동 처리'],
      requestedAt: '2025-12-31T23:55:00Z',
    }).conversation;
    inboxSummary.memberId = current.conversation.memberId;
    inboxSummary.messageCount = current.conversation.messageCount;
    inboxSummary.customerType = current.conversation.customerType;
    const empty = {
      conversation: {
        ...current.conversation,
        id: emptyId,
        memberId: '202',
        status: current.events[0].fromStatus,
        handoffReason: null,
        handoffRequestedAt: null,
        messageCount: 0,
      },
      events: [],
    };
    const emptyPage = { ...messagePage(0, [], 0), conversationId: emptyId };
    const returning = holdResponse({ dataBody: empty });
    const unavailable = 'SUPPORT_FIXTURE_UNAVAILABLE';
    const scenario = gateway.use([emptyPage, initialPage, emptyPage], {
      conversations: [],
      inbox: [inboxSummary],
      lists: new Map([
        [DETAIL_PATH, [{ status: 503, code: unavailable }, { dataBody: current }]],
        [emptyPath, [{ dataBody: empty }, returning]],
      ]),
    });
    const context = await operatorContext('MANAGER');
    try {
      const page = await context.newPage();
      page.setDefaultTimeout(8_000);
      await page.clock.install({ time: new Date('2026-01-01T00:00:00Z') });
      await page.clock.pauseAt(new Date('2026-01-01T00:01:00Z'));
      const writes = captureGuideWrites(page);
      const requests = [];
      page.on('request', (request) => {
        if (isConversationRead(request)) requests.push(request);
      });
      const main = page.getByRole('main');
      const overview = main.getByRole('region', { name: '상담 정보' });
      const events = main.getByRole('region', { name: '처리 이력' });
      const history = main.getByRole('region', { name: '대화 이력' });
      const noHandoff = main.getByText('현재 이관 요청이 없습니다.', { exact: true });
      const noEvents = main.getByText('아직 처리 이력이 없습니다.', { exact: true });
      const noMessages = history.getByText(emptyMessagesLabel, { exact: true });
      const requestActor = overview
        .locator('dl > div')
        .filter({ has: page.getByText('이관 요청 주체', { exact: true }) })
        .locator('dd');
      const previousReason = main.getByText(inboxSummary.handoffReason.name);
      const previousTime = main.locator(`time[datetime="${inboxSummary.handoffRequestedAt}"]`);
      const failure = main
        .getByRole('alert')
        .getByText('상담 상세를 불러오지 못했습니다. 잠시 후 다시 시도해 주세요.');
      const retry = main.getByRole('button', { name: '다시 불러오기', exact: true });
      const accept = main.getByRole('button', { name: '내가 수락하기', exact: true });
      const emptyUrl = `${origin}/support/conversations/${emptyId}`;
      const firstEmptyRead = supportResponse(page, emptyPath);
      const firstEmptyMessages = supportResponse(page, emptyMessages);
      assert.equal((await page.goto(emptyUrl)).status(), 200);
      await assertSupportResponse(firstEmptyRead, 200);
      await assertSupportResponse(firstEmptyMessages, 200);
      await noHandoff.waitFor();
      await noEvents.waitFor();
      await noMessages.waitFor();
      assert.equal(await failure.count(), 0);
      await page.evaluate(() => {
        window.__supportNavigationFixture = true;
      });

      const inbox = supportResponse(page, INBOX_TARGET);
      await main.getByRole('link', { name: '상담 인박스', exact: true }).click();
      await assertSupportResponse(inbox, 200, 'no-store');
      await previousTime.waitFor();
      const detailRead = supportResponse(page, DETAIL_PATH);
      await main.getByRole('link', { name: `#${CONVERSATION_ID}`, exact: true }).click();
      const failedRead = await assertSupportResponse(detailRead, 503);
      assert.equal((await failedRead.json()).dataHeader.resultCode, unavailable);
      await failure.waitFor();
      assert.equal(page.url(), pageUrl);
      for (const absent of [overview, events, history, noHandoff, noEvents, accept, previousTime]) {
        assert.equal(await absent.count(), 0);
      }
      await page.clock.runFor(2 * pollMs);
      assert.equal(requests.length, 4);
      assert.equal(scenario.requests.length, 4);

      const retried = supportResponse(page, DETAIL_PATH);
      const messages = supportResponse(page, messagesTarget(0));
      await retry.focus();
      await page.keyboard.press('Enter');
      const recovered = await assertSupportResponse(retried, 200);
      assert.deepEqual((await recovered.json()).dataBody, current);
      await assertSupportResponse(messages, 200);
      await accept.waitFor();
      assert.equal(page.url(), pageUrl);
      await overview.getByText('고객 요청', { exact: true }).waitFor();
      assert.equal(await requestActor.textContent(), '회원 고객');
      assert.equal(
        await overview.locator('time').getAttribute('datetime'),
        current.conversation.handoffRequestedAt,
      );
      const event = events.getByRole('listitem');
      assert.equal(await event.count(), 1);
      await event.getByText('상담원 연결 요청', { exact: true }).waitFor();
      await event
        .getByText('AI 상담 중 → 상담원 대기 · 회원 고객 · 고객 요청', { exact: true })
        .waitFor();
      assert.equal(
        await event.locator('time').getAttribute('datetime'),
        current.events[0].occurredAt,
      );
      await assertHistory(history, [initial]);
      for (const absent of [
        failure,
        retry,
        noHandoff,
        noEvents,
        previousReason,
        previousTime,
        main.getByText(hiddenMemberId),
      ]) {
        assert.equal(await absent.count(), 0);
      }

      const reopenedInbox = supportResponse(page, INBOX_TARGET);
      await page.goBack();
      await assertSupportResponse(reopenedInbox, 200, 'no-store');
      const emptyRead = supportResponse(page, emptyPath);
      const emptyHistoryRead = supportResponse(page, emptyMessages);
      await page.goBack();
      await main.getByRole('heading', { name: `상담 상세 #${emptyId}`, exact: true }).waitFor();
      assert.equal(await page.evaluate(() => window.__supportNavigationFixture), true);
      await withDeadline(returning.arrived, 8, '돌아온 상담의 상세 GET이 도착하지 않았습니다.');
      await main.getByRole('status').getByText('상담을 불러오는 중…', { exact: true }).waitFor();
      for (const absent of [overview, events, history, noHandoff, noEvents]) {
        assert.equal(await absent.count(), 0);
      }
      returning.release();
      const restored = await assertSupportResponse(emptyRead, 200);
      assert.deepEqual((await restored.json()).dataBody, empty);
      await assertSupportResponse(emptyHistoryRead, 200);
      await noHandoff.waitFor();
      await noEvents.waitFor();
      await noMessages.waitFor();
      for (const stale of ['고객 요청', '상담원 연결 요청', initial]) {
        assert.equal(await main.getByText(stale, { exact: true }).count(), 0);
      }
      assert.equal(await requestActor.count(), 0);
      assert.equal(await failure.count(), 0);
      assert.equal(await events.getByRole('listitem').count(), 0);

      const targets = [
        emptyPath,
        emptyMessages,
        INBOX_TARGET,
        DETAIL_PATH,
        DETAIL_PATH,
        messagesTarget(0),
        INBOX_TARGET,
        emptyPath,
        emptyMessages,
      ];
      assert.deepEqual(
        await Promise.all(
          requests.map(async (request) => [
            request.method(),
            request.url(),
            await request.headerValue(OPERATOR_HEADER),
          ]),
        ),
        targets.map((target) => [
          'GET',
          origin + target,
          target === INBOX_TARGET ? null : OPERATOR_ID,
        ]),
        'Chromium → 어드민 BFF',
      );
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
      assert.deepEqual(writes, [], '관리자 API 쓰기 요청');
    } finally {
      returning.release();
      await context.close();
    }
  },
);

test(
  '상담 인박스로 다른 상담을 열면 늦은 메시지 응답이 취소되고 해당 상담의 근거만 보인다',
  { timeout: 45_000 },
  async () => {
    const nextId = '474';
    const nextDetailPath = `${CONVERSATIONS_PATH}/${nextId}`;
    const first = handoffDetail(CONVERSATION_ID, {
      reason: ['AI_FAILURE', 'AI 응답 실패'],
      actorType: ['SYSTEM', '자동 처리'],
      requestedAt: '2026-01-01T00:00:01Z',
      assigneeMemberId: OPERATOR_ID,
    });
    const second = handoffDetail(nextId, {
      reason: ['CUSTOMER_REQUEST', '고객 요청'],
      actorType: ['CUSTOMER', '회원 고객'],
      requestedAt: '2026-01-01T00:00:05Z',
    });
    const agentReply = '첫 상담의 합성 답장';
    const lateMessage = '이전 상담에서 늦게 반환한 합성 메시지';
    const late = holdResponse(messagePage(2, [[3, lateMessage]], 3));
    const emptyPage = messagePage(0, [], 0, second.conversation.messageCount);
    const nextInitial = holdResponse({
      ...emptyPage,
      conversationId: nextId,
      dataBody: { ...emptyPage.dataBody, hasNext: false },
    });
    const firstMessages = [initial, agentReply];
    const scenario = gateway.use(
      [
        messagePage(
          0,
          [
            [1, initial],
            [2, agentReply, ['AGENT', '상담원']],
          ],
          2,
        ),
        late,
        nextInitial,
      ],
      { conversations: [first, second], inbox: [second.conversation] },
    );
    const context = await operatorContext();
    try {
      const { page, overview, history, requests } = await openConversation(context, firstMessages);
      const events = page.getByRole('region', { name: '처리 이력' });
      await overview.getByText('AI 응답 실패', { exact: true }).waitFor();
      await overview.getByText('자동 처리', { exact: true }).waitFor();
      assert.equal(
        await overview.locator('time').getAttribute('datetime'),
        first.conversation.handoffRequestedAt,
      );
      await events.getByText(`배정된 담당자 ID ${OPERATOR_ID}`, { exact: true }).waitFor();
      assert.deepEqual(
        await events.getByRole('listitem').locator('p:first-child').allTextContents(),
        ['상담원 연결 요청', '상담원 배정'],
      );
      assert.deepEqual(
        await history.getByRole('listitem').locator('p:first-child').allTextContents(),
        ['고객', '상담원'],
      );

      await page.evaluate(() => {
        window.__supportNavigationFixture = true;
      });
      await page.clock.runFor(pollMs);
      await withDeadline(late.arrived, 8, '이전 상담의 자동 GET이 도착하지 않았습니다.');
      await history.getByRole('status').getByText('메시지를 갱신하는 중…').waitFor();
      await history.getByText(previousMessagesLabel, { exact: true }).waitFor();
      const oldRequest = requests.at(-1);
      const canceled = page.waitForEvent('requestfailed', (request) => request === oldRequest);
      void canceled.catch(() => {});

      await page.getByRole('main').getByRole('link', { name: '상담 인박스', exact: true }).click();
      await page.getByRole('heading', { name: '상담 인박스', exact: true }).waitFor();
      const nextRead = supportResponse(page, nextDetailPath);
      const nextMessagesRead = supportResponse(page, messagesTarget(0, nextId));
      await page.getByRole('link', { name: `#${nextId}`, exact: true }).click();
      await page.getByRole('heading', { name: `상담 상세 #${nextId}` }).waitFor();
      assert.equal(await page.evaluate(() => window.__supportNavigationFixture), true);
      assert.equal((await canceled).failure()?.errorText, 'net::ERR_ABORTED');
      await assertSupportResponse(nextRead, 200);
      await withDeadline(nextInitial.arrived, 8, '새 상담의 메시지 GET이 도착하지 않았습니다.');
      await history.getByRole('status').getByText('메시지를 불러오는 중…').waitFor();
      assert.equal(await history.getByText(emptyMessagesLabel, { exact: true }).count(), 0);
      assert.equal(await history.getByRole('listitem').count(), 0);

      late.release();
      assert.equal(
        await withDeadline(late.finished, 8, '이전 상담의 지연 응답 전송 시간 초과'),
        200,
      );
      assert.equal(await oldRequest.response(), null);
      nextInitial.release();
      await assertSupportResponse(nextMessagesRead, 200);
      await history.getByText(emptyMessagesLabel, { exact: true }).waitFor();
      await overview.getByText('미지정', { exact: true }).waitFor();
      await overview.getByText('고객 요청', { exact: true }).waitFor();
      await overview.getByText('회원 고객', { exact: true }).waitFor();
      assert.equal(
        await overview.locator('time').getAttribute('datetime'),
        second.conversation.handoffRequestedAt,
      );
      assert.equal(await events.getByRole('listitem').count(), 1);
      assert.match(await events.getByRole('listitem').innerText(), /회원 고객 · 고객 요청/);
      for (const stale of [
        initial,
        agentReply,
        lateMessage,
        '자동 처리',
        'AI 응답 실패',
        previousMessagesLabel,
      ]) {
        assert.equal(await page.getByText(stale, { exact: true }).count(), 0);
      }
      const targets = [
        DETAIL_PATH,
        messagesTarget(0),
        messagesTarget(2),
        INBOX_TARGET,
        nextDetailPath,
        messagesTarget(0, nextId),
      ];
      assert.deepEqual(
        scenario.requests.map(({ target, method }) => [method, target]),
        targets.map((target) => ['GET', target]),
      );
      assert.deepEqual(
        requests.map((request) => request.url()),
        targets.map((target) => origin + target),
      );
    } finally {
      late.release();
      nextInitial.release();
      await context.close();
    }
  },
);

const inboxPath = '/support/conversations';
const waitAsOf = '2026-01-01T00:10:00Z';
const waitingSearch = new URLSearchParams({
  status: 'WAITING_AGENT',
  page: '1',
  wait: '5-to-15',
  waitAsOf,
});
const filteredWaiting = `${inboxPath}?${waitingSearch}`;
const filteredWaitingTarget = `${CONVERSATIONS_PATH}?status=WAITING_AGENT&page=1&size=20&waitMinMinutes=5&waitMaxMinutes=15&waitAsOf=${encodeURIComponent(waitAsOf)}`;
const activeTarget = `${CONVERSATIONS_PATH}?status=HUMAN_ACTIVE&page=0&size=20`;
const mineAtSecondPage = `${inboxPath}?status=HUMAN_ACTIVE&assignee=ME&page=1`;
const mineAtSecondPageTarget = MINE_TARGET.replace('page=0', 'page=1');

function queuePage(conversation, page) {
  return {
    dataBody: { contents: [conversation], page, size: 20, totalElements: 21, totalPages: 2 },
  };
}

function queueConversation(id, assigneeMemberId = null) {
  return handoffDetail(id, {
    reason: ['CUSTOMER_REQUEST', '고객 요청'],
    actorType: ['CUSTOMER', '회원 고객'],
    requestedAt: '2026-01-01T00:02:00Z',
    assigneeMemberId,
  });
}

test(
  '다른 큐 조회 도중 뒤로가도 이전 결과를 표시하지 않고 URL의 대기 필터를 복원한다',
  { timeout: 35_000 },
  async () => {
    const previous = queueConversation('475').conversation;
    const fresh = queueConversation('476').conversation;
    const active = queueConversation('477', OPERATOR_ID).conversation;
    const oldActive = holdResponse(queuePage(active, 0));
    const freshWaiting = holdResponse(queuePage(fresh, 1));
    const scenario = gateway.use([], {
      lists: new Map([
        [filteredWaitingTarget, [queuePage(previous, 1), freshWaiting, queuePage(fresh, 1)]],
        [activeTarget, [oldActive]],
      ]),
    });
    const context = await operatorContext();
    try {
      const page = await context.newPage();
      page.setDefaultTimeout(8_000);
      const previousRow = page.getByRole('link', { name: '#475', exact: true });
      const freshRow = page.getByRole('link', { name: '#476', exact: true });
      const activeRow = page.getByRole('link', { name: '#477', exact: true });
      const waitingFilter = page.getByRole('combobox', { name: '대기 시간' });
      const initialRead = supportResponse(page, filteredWaitingTarget);
      assert.equal((await page.goto(origin + filteredWaiting)).status(), 200);
      await assertSupportResponse(initialRead, 200, 'no-store');
      await previousRow.waitFor();
      assert.equal(await waitingFilter.inputValue(), '5-to-15');
      assert.equal(await page.locator(`time[datetime="${waitAsOf}"]`).count(), 1);

      const canceled = page.waitForEvent(
        'requestfailed',
        (request) => request.url() === origin + activeTarget,
      );
      void canceled.catch(() => {});
      await page.getByRole('link', { name: '상담 진행', exact: true }).click();
      await withDeadline(oldActive.arrived, 8, '진행 목록 요청 시간 초과');
      await page.getByRole('navigation', { name: '상담 담당자' }).waitFor();
      assert.equal(await previousRow.count(), 0);

      const resumed = supportResponse(page, filteredWaitingTarget);
      await page.goBack();
      await page.waitForURL(origin + filteredWaiting);
      await withDeadline(freshWaiting.arrived, 8, '복원 목록 요청 시간 초과');
      assert.equal(await waitingFilter.inputValue(), '5-to-15');
      assert.equal(await previousRow.count(), 0, '재검증 전에 이전 대기 목록을 노출했습니다.');
      assert.equal(await activeRow.count(), 0);
      await page.getByRole('status').getByText('불러오는 중…', { exact: true }).waitFor();
      assert.equal((await canceled).failure()?.errorText, 'net::ERR_ABORTED');

      oldActive.release();
      freshWaiting.release();
      await assertSupportResponse(resumed, 200, 'no-store');
      await freshRow.waitFor();
      assert.equal(await previousRow.count(), 0);
      assert.equal(await activeRow.count(), 0);
      const reloaded = supportResponse(page, filteredWaitingTarget);
      await page.reload();
      await assertSupportResponse(reloaded, 200, 'no-store');
      await freshRow.waitFor();
      assert.equal(await waitingFilter.inputValue(), '5-to-15');
      assert.equal(await page.locator(`time[datetime="${waitAsOf}"]`).count(), 1);
      assert.deepEqual(
        scenario.requests.map(({ method, target }) => [method, target]),
        [filteredWaitingTarget, activeTarget, filteredWaitingTarget, filteredWaitingTarget].map(
          (target) => ['GET', target],
        ),
      );
    } finally {
      oldActive.release();
      freshWaiting.release();
      await context.close();
    }
  },
);

test(
  '자동 수신 중 상세에서 나온 뒤 대기 시간과 내 담당 목록의 URL을 복원한다',
  { timeout: 45_000 },
  async () => {
    const nextId = '474';
    const waiting = queueConversation(CONVERSATION_ID);
    const own = queueConversation(nextId, OPERATOR_ID);
    const lateText = '이전 상세의 늦은 합성 답장';
    const ownText = '다른 담당 상담의 합성 답장';
    const held = holdResponse(messagePage(1, [[2, lateText]], 2));
    const scenario = gateway.use(
      [initialPage, held, { ...messagePage(0, [[1, ownText]], 1), conversationId: nextId }],
      {
        conversations: [waiting, own],
        lists: new Map([
          [
            filteredWaitingTarget,
            [queuePage(waiting.conversation, 1), queuePage(waiting.conversation, 1)],
          ],
          [activeTarget, [queuePage(own.conversation, 0)]],
          [MINE_TARGET, [queuePage(own.conversation, 0)]],
          [
            mineAtSecondPageTarget,
            [queuePage(own.conversation, 1), queuePage(own.conversation, 1)],
          ],
        ]),
      },
    );
    const context = await operatorContext();
    try {
      const page = await context.newPage();
      page.setDefaultTimeout(8_000);
      await page.clock.install({ time: new Date('2026-01-01T00:00:00Z') });
      await page.clock.pauseAt(new Date('2026-01-01T00:01:00Z'));
      const currentHistory = page.getByRole('region', { name: '대화 이력' });
      const inbox = page.getByRole('main').getByRole('link', { name: '상담 인박스', exact: true });
      await page.goto(origin + filteredWaiting);
      const first = page.getByRole('link', { name: `#${CONVERSATION_ID}`, exact: true });
      await first.click();
      await assertHistory(currentHistory, [initial]);

      const canceled = page.waitForEvent(
        'requestfailed',
        (request) => request.url() === origin + messagesTarget(1),
      );
      void canceled.catch(() => {});
      await page.clock.runFor(pollMs);
      await withDeadline(held.arrived, 8, '이전 상세의 자동 GET 요청 시간 초과');
      assert.equal(await inbox.getAttribute('href'), filteredWaiting);
      await inbox.click();
      await page.waitForURL(origin + filteredWaiting);
      await first.waitFor();
      assert.equal(await page.getByRole('combobox', { name: '대기 시간' }).inputValue(), '5-to-15');
      assert.equal((await canceled).failure()?.errorText, 'net::ERR_ABORTED');

      const activeRead = supportResponse(page, activeTarget);
      await page.getByRole('link', { name: '상담 진행', exact: true }).click();
      await assertSupportResponse(activeRead, 200, 'no-store');
      const mineRead = supportResponse(page, MINE_TARGET);
      const mine = page.getByRole('link', { name: '내 담당', exact: true });
      await mine.click();
      await assertSupportResponse(mineRead, 200, 'no-store');
      assert.equal(await mine.getAttribute('aria-current'), 'page');
      await page.getByRole('link', { name: '다음', exact: true }).click();
      await page.waitForURL(origin + mineAtSecondPage);
      const second = page.getByRole('link', { name: `#${nextId}`, exact: true });
      await second.click();
      await assertHistory(currentHistory, [ownText]);
      assert.equal(await inbox.getAttribute('href'), mineAtSecondPage);
      held.release();
      await withDeadline(held.finished, 8, '이전 상세의 지연 응답 전송 시간 초과');
      assert.equal(await page.getByText(lateText, { exact: true }).count(), 0);
      assert.equal(await page.getByText(initial, { exact: true }).count(), 0);
      await inbox.click();
      await page.waitForURL(origin + mineAtSecondPage);
      await second.waitFor();
      assert.equal(await mine.getAttribute('aria-current'), 'page');
      assert.deepEqual(
        scenario.requests.map(({ method, target }) => [method, target]),
        [
          filteredWaitingTarget,
          DETAIL_PATH,
          messagesTarget(0),
          messagesTarget(1),
          filteredWaitingTarget,
          activeTarget,
          MINE_TARGET,
          mineAtSecondPageTarget,
          `${CONVERSATIONS_PATH}/${nextId}`,
          messagesTarget(0, nextId),
          mineAtSecondPageTarget,
        ].map((target) => ['GET', target]),
      );
    } finally {
      held.release();
      await context.close();
    }
  },
);

const refreshedAsOf = '2026-01-01T00:20:00.000Z';
const refreshedWaiting = `${inboxPath}?${new URLSearchParams({
  status: 'WAITING_AGENT',
  page: '0',
  wait: '5-to-15',
  waitAsOf: refreshedAsOf,
})}`;
const refreshedWaitingTarget = filteredWaitingTarget
  .replace('page=1', 'page=0')
  .replace(encodeURIComponent(waitAsOf), encodeURIComponent(refreshedAsOf));
const longerWaiting = refreshedWaiting.replace('wait=5-to-15', 'wait=15-plus');
const longerWaitingTarget = `${INBOX_TARGET}&waitMinMinutes=15&waitAsOf=${encodeURIComponent(refreshedAsOf)}`;
const activeInbox = inboxPath + '?status=HUMAN_ACTIVE&page=0';

async function holdQueueNavigation(page, destination) {
  const expected = new URL(destination, origin);
  const arrived = Promise.withResolvers();
  const release = Promise.withResolvers();
  await page.route(
    (url) =>
      url.pathname === expected.pathname &&
      [...expected.searchParams].every(([key, value]) => url.searchParams.get(key) === value),
    async (route) => {
      const headers = route.request().headers();
      if (headers.rsc !== '1') return route.continue();
      if (headers['next-router-prefetch'] || headers['next-router-segment-prefetch'])
        return route.abort();
      arrived.resolve();
      await release.promise;
      await route.continue();
    },
  );
  return { arrived: arrived.promise, release: release.resolve };
}

for (const [name, destination, target] of [
  ['대기 시간 필터', longerWaiting, longerWaitingTarget],
  ['진행 대기열', activeInbox, activeTarget],
]) {
  test(`전환 중 새로고침이 ${name} 선택을 덮지 않는다`, { timeout: 35_000 }, async () => {
    const selectedRow = queueConversation('476', target === activeTarget ? OPERATOR_ID : null);
    const previousRow = queueConversation('475');
    const scenario = gateway.use([], {
      lists: new Map([
        [filteredWaitingTarget, [queuePage(previousRow.conversation, 1)]],
        [refreshedWaitingTarget, [queuePage(previousRow.conversation, 0)]],
        [target, [queuePage(selectedRow.conversation, 0)]],
      ]),
    });
    const context = await operatorContext();
    const page = await context.newPage();
    const held = await holdQueueNavigation(page, destination);
    try {
      page.setDefaultTimeout(8_000);
      await page.clock.install({ time: new Date('2026-01-01T00:19:00Z') });
      await page.clock.pauseAt(new Date(refreshedAsOf));
      await page.goto(origin + filteredWaiting);
      const previous = page.getByRole('link', { name: '#475', exact: true });
      const selected = page.getByRole('link', { name: '#476', exact: true });
      const refresh = page.getByRole('button', { name: '새로고침', exact: true });
      await previous.waitFor();

      if (target === activeTarget) {
        await page.getByRole('link', { name: '상담 진행', exact: true }).click();
      } else {
        await page.getByLabel('대기 시간').selectOption('15-plus');
      }
      await withDeadline(held.arrived, 8, '선택한 조회 URL의 요청 시간 초과');
      // 새 조건의 렌더가 끝나기 전에도 화면에 남은 새로고침 버튼을 조작한다.
      await refresh.evaluate((button) => button.click());
      held.release();
      await page.waitForURL(origin + destination).catch(() => {
        assert.fail('새로고침이 선택을 덮었습니다. 현재 주소 ' + page.url());
      });
      await selected.waitFor();
      assert.equal(await previous.count(), 0);
      assert.deepEqual(
        scenario.requests.map(({ target }) => target),
        [filteredWaitingTarget, target],
      );
    } finally {
      held.release();
      await context.close();
    }
  });
}

test(
  '수동 갱신 도중 알림을 받아도 새 기준 시각과 현재 대기열을 유지한다',
  { timeout: 35_000 },
  async () => {
    const waiting = queueConversation('475').conversation;
    const refreshed = queueConversation('476').conversation;
    const active = queueConversation('477', '202').conversation;
    const assignedToMe = queueConversation('478', OPERATOR_ID).conversation;
    const late = holdResponse(queuePage(refreshed, 0));
    const scenario = gateway.handoff(
      [],
      [],
      [],
      new Map([
        [filteredWaitingTarget, [queuePage(waiting, 1)]],
        [refreshedWaitingTarget, [late]],
        [activeTarget, [queuePage(active, 0)]],
        [MINE_TARGET, [queuePage(assignedToMe, 0)]],
      ]),
    );
    const context = await operatorContext('STAFF', undefined, { notifications: true });
    const page = await context.newPage();
    const held = await holdQueueNavigation(page, refreshedWaiting);
    try {
      page.setDefaultTimeout(8_000);
      await page.clock.install({ time: new Date('2026-01-01T00:19:00Z') });
      await page.clock.pauseAt(new Date(refreshedAsOf));
      await page.goto(origin + filteredWaiting);
      await withDeadline(scenario.handoff.connected.promise, 8, '알림 SSE 연결 시간 초과');
      const oldRow = page.getByRole('link', { name: '#475', exact: true });
      const refresh = page.getByRole('button', { name: '새로고침', exact: true });
      await oldRow.waitFor();
      await refresh.click();
      await withDeadline(held.arrived, 8, '새 기준 시각의 URL 요청 시간 초과');
      const shownDuringNavigation = await oldRow.count();
      const canRefreshAgain = await refresh.isEnabled();

      const title = '갱신 중 도착한 합성 상담 이관';
      scenario.handoff.publish({
        notificationId: '809',
        kind: { code: 'CS_HANDOFF', name: 'CS 이관', description: '' },
        severity: { code: 'INFO', name: '안내', description: '' },
        title,
        linkPath: `/admin/support/conversations/${CONVERSATION_ID}`,
        read: false,
        createdAt: refreshedAsOf,
      });
      await page.getByRole('link', { name: '대기 목록 보기', exact: true }).waitFor();
      assert.equal(page.url(), origin + filteredWaiting);
      assert.deepEqual(
        scenario.requests.map(({ target }) => target),
        [filteredWaitingTarget],
      );
      assert.equal(shownDuringNavigation, 0, '새 기준 시각을 조회하는 동안 이전 행이 보였습니다.');
      assert.equal(canRefreshAgain, false);

      const canceled = page.waitForEvent(
        'requestfailed',
        (request) => request.url() === origin + refreshedWaitingTarget,
      );
      void canceled.catch(() => {});
      held.release();
      await page.waitForURL(origin + refreshedWaiting);
      await withDeadline(late.arrived, 8, '갱신된 기준 시각의 목록 요청 시간 초과');
      assert.equal(await page.getByLabel('대기 시간').inputValue(), '5-to-15');
      const activeRead = supportResponse(page, activeTarget);
      await page.getByRole('link', { name: '상담 진행', exact: true }).click();
      await assertSupportResponse(activeRead, 200, 'no-store');
      const mineRead = supportResponse(page, MINE_TARGET);
      const mine = page.getByRole('link', { name: '내 담당', exact: true });
      await mine.click();
      await assertSupportResponse(mineRead, 200, 'no-store');
      assert.equal((await canceled).failure()?.errorText, 'net::ERR_ABORTED');
      late.release();
      await withDeadline(late.finished, 8, '이전 목록의 응답을 끝내지 못했습니다.');
      await page.getByRole('link', { name: '#478', exact: true }).waitFor();
      assert.equal(await page.getByRole('link', { name: '#477', exact: true }).count(), 0);
      assert.equal(await oldRow.count(), 0);
      assert.equal(await page.getByRole('link', { name: '#476', exact: true }).count(), 0);
      assert.equal(await mine.getAttribute('aria-current'), 'page');
      assert.deepEqual(
        scenario.requests.map(({ target }) => target),
        [filteredWaitingTarget, refreshedWaitingTarget, activeTarget, MINE_TARGET],
      );
    } finally {
      held.release();
      late.release();
      await context.close();
    }
  },
);

test(
  '이관 알림과 대기 목록, 상세 수락 및 경합 뒤의 권한을 같은 화면 이동에서 확인한다',
  { timeout: 45_000 },
  async () => {
    const otherId = '474';
    const withdrawnId = '475';
    const context = await operatorContext('MANAGER', undefined, { notifications: true });
    const requestedAt = '2026-01-01T00:00:05Z';
    const request = {
      reason: ['CUSTOMER_REQUEST', '고객 요청'],
      actorType: ['CUSTOMER', '회원 고객'],
      requestedAt,
    };
    const waiting = (id) => handoffDetail(id, request);
    const assigned = (id, assigneeMemberId) => handoffDetail(id, { ...request, assigneeMemberId });
    const otherPath = `${CONVERSATIONS_PATH}/${otherId}`;
    const title = '합성 상담원 연결 요청이 도착했습니다.';
    const scenario = gateway.handoff(
      [
        initialPage,
        { ...messagePage(0, [[1, '두 번째 상담의 합성 메시지']], 1), conversationId: otherId },
      ],
      [waiting(CONVERSATION_ID), waiting(otherId), waiting(withdrawnId)],
      [assigned(CONVERSATION_ID, OPERATOR_ID)],
    );

    try {
      const page = await context.newPage();
      page.setDefaultTimeout(8_000);
      const failures = [];
      page.on('pageerror', (error) => failures.push(error.message));
      const main = page.getByRole('main');
      const waitingRow = (id) => main.getByRole('row', { name: new RegExp(`^#${id} `) });
      const backToInbox = () =>
        main.getByRole('link', { name: '상담 인박스', exact: true }).click();
      const reopenNotice = async () => {
        await page.getByRole('button', { name: /^알림(,|$)/ }).click();
        await page.getByRole('link', { name: title, exact: true }).click();
      };
      const overview = main.getByRole('region', { name: '상담 정보' });
      const events = main.getByRole('region', { name: '처리 이력' });
      const accept = main.getByRole('button', { name: '내가 수락하기' });
      const read = page.waitForResponse(
        (response) =>
          response.url().endsWith('/api/v1/admin/notifications/801/read') &&
          response.request().method() === 'POST',
      );
      void read.catch(() => {});

      await page.goto(origin + '/support/conversations');
      await waitingRow(withdrawnId).waitFor();
      await main.getByLabel('대기 시간').selectOption('under-5');
      await main.getByText('선택한 대기 시간에 해당하는 상담이 없습니다.').waitFor();
      await withDeadline(scenario.handoff.connected.promise, 8, '알림 SSE가 연결되지 않았습니다.');
      await page.evaluate(() => {
        window.__supportNavigationFixture = true;
      });
      scenario.handoff.publish({
        notificationId: '801',
        kind: { code: 'CS_HANDOFF', name: 'CS 이관', description: '' },
        severity: { code: 'INFO', name: '안내', description: '' },
        title,
        linkPath: `/admin/support/conversations/${CONVERSATION_ID}`,
        read: false,
        createdAt: requestedAt,
      });
      const toast = page.getByRole('link', { name: '대기 목록 보기' });
      await toast.click();
      assert.equal((await read).status(), 200);
      await page.waitForURL(
        '**/support/conversations?status=WAITING_AGENT&page=0&handoffNotice=801',
      );
      await waitingRow(withdrawnId).waitFor();
      assert.equal(await main.getByLabel('대기 시간').inputValue(), '');
      assert.equal(
        await waitingRow(CONVERSATION_ID).locator('time').getAttribute('datetime'),
        requestedAt,
      );
      assert.match(await waitingRow(CONVERSATION_ID).innerText(), /상담원 대기.*미지정.*대기/s);

      // 같은 알림을 다시 열기 전에 큐에서 한 행이 빠진 상태를 만든다.
      scenario.details.delete(`${CONVERSATIONS_PATH}/${withdrawnId}`);
      const refreshed = supportResponse(page, INBOX_TARGET);
      await reopenNotice();
      assert.equal((await refreshed).status(), 200);
      await waitingRow(withdrawnId).waitFor({ state: 'hidden' });
      await waitingRow(CONVERSATION_ID).waitFor();

      const detailRead = supportResponse(page, DETAIL_PATH);
      await waitingRow(CONVERSATION_ID).getByRole('link').click();
      await assertSupportResponse(detailRead, 200);
      await overview.getByText('고객 요청', { exact: true }).waitFor();
      await overview.getByText('회원 고객', { exact: true }).waitFor();
      await main
        .getByRole('region', { name: '대화 이력' })
        .getByText(initial, { exact: true })
        .waitFor();
      // 개요의 고객 마지막 문의(#473)는 대화 이력의 같은 고객 메시지를 보인다
      await overview.getByText(initial, { exact: true }).waitFor();
      assert.equal(await overview.locator('time').getAttribute('datetime'), requestedAt);
      const acceptance = page.waitForResponse(
        (response) =>
          response.url() === origin + DETAIL_PATH + '/assign' &&
          response.request().method() === 'POST',
      );
      void acceptance.catch(() => {});
      await accept.click();
      assert.equal((await acceptance).status(), 200);
      await main.getByText('상담을 수락했습니다.', { exact: true }).waitFor();
      await overview.getByText('내 담당', { exact: true }).waitFor();
      await events.getByText(`배정된 담당자 ID ${OPERATOR_ID}`, { exact: true }).waitFor();
      await accept.waitFor({ state: 'hidden' });

      await backToInbox();
      await waitingRow(otherId).waitFor();
      assert.equal(await waitingRow(CONVERSATION_ID).count(), 0);
      await main.getByRole('link', { name: '상담 진행' }).click();
      const mine = supportResponse(page, MINE_TARGET);
      await main.getByRole('link', { name: '내 담당' }).click();
      assert.equal((await mine).status(), 200);
      await waitingRow(CONVERSATION_ID).getByText(OPERATOR_ID, { exact: true }).waitFor();
      await main.getByRole('link', { name: '수락 대기' }).click();
      await waitingRow(otherId).getByRole('link').click();
      await main
        .getByRole('region', { name: '대화 이력' })
        .getByText('두 번째 상담의 합성 메시지', { exact: true })
        .waitFor();
      assert.equal(await main.getByText(initial, { exact: true }).count(), 0);

      scenario.details.set(otherPath, assigned(otherId, '102'));
      const conflict = page.waitForResponse(
        (response) =>
          response.url() === origin + otherPath + '/assign' &&
          response.request().method() === 'POST',
      );
      void conflict.catch(() => {});
      const reconciled = supportResponse(page, otherPath);
      await accept.click();
      const conflictResponse = await conflict;
      assert.equal(conflictResponse.status(), 409);
      assert.equal((await conflictResponse.json()).dataHeader.resultCode, 'SUPPORT_021');
      await assertSupportResponse(reconciled, 200);
      await overview.getByText('다른 운영자 담당', { exact: true }).waitFor();
      await main.getByText('다른 운영자가 먼저 수락했습니다.', { exact: true }).waitFor();
      await accept.waitFor({ state: 'hidden' });
      assert.equal(await main.getByRole('textbox', { name: '답장 내용' }).count(), 0);
      await backToInbox();
      await main.getByText('조건에 맞는 상담이 없습니다.').waitFor();
      assert.equal(await main.getByRole('table').count(), 0);
      scenario.details.set(`${CONVERSATIONS_PATH}/${withdrawnId}`, waiting(withdrawnId));
      await reopenNotice();
      await waitingRow(withdrawnId).waitFor();
      scenario.handoff.denied = true;
      const denied = supportResponse(page, INBOX_TARGET);
      await reopenNotice();
      const deniedResponse = await denied;
      assert.equal(deniedResponse.status(), 403);
      assert.equal((await deniedResponse.json()).dataHeader.resultCode, 'SECURITY_005');
      await main.getByText(forbiddenLabel, { exact: true }).waitFor();
      assert.equal(await main.getByRole('table').count(), 0);
      assert.equal(await overview.count(), 0);
      assert.equal(await page.evaluate(() => window.__supportNavigationFixture), true);
      assert.deepEqual(
        scenario.requests.filter(({ method }) => method === 'POST').map(({ target }) => target),
        [DETAIL_PATH + '/assign', otherPath + '/assign'],
      );
      assert.ok(
        scenario.requests.every(
          ({ operator, cookie, guard }) =>
            operator === OPERATOR_ID && cookie === null && guard === null,
        ),
      );
      assert.deepEqual(failures, []);
    } finally {
      await context.close();
    }
  },
);

test(
  '좁은 화면에서 이관 세부 사유와 긴 담당 운영자 ID 를 겹치지 않게 보이고 직전 상담으로 옮겨도 목록 조건을 잇는다',
  { timeout: 35_000 },
  async () => {
    const previousId = '474';
    const longOperatorId = '9007199254740993123';
    const previous = queueConversation(previousId, OPERATOR_ID);
    const current = handoffDetail(CONVERSATION_ID, {
      reason: ['AI_FAILURE', 'AI 응답 실패'],
      actorType: ['SYSTEM', '자동 처리'],
      requestedAt: '2026-01-01T00:03:00Z',
      assigneeMemberId: longOperatorId,
    });
    current.events[0].reasonDetail = { code: 'LOW', name: '합성 세부 사유', description: '' };
    current.previousConversation = previous.conversation;
    const previousText = '직전 상담의 합성 문의';
    const scenario = gateway.use(
      [initialPage, { ...messagePage(0, [[1, previousText]], 1), conversationId: previousId }],
      { conversations: [current, previous] },
    );
    const context = await operatorContext('STAFF', { width: 360, height: 780 });
    try {
      const page = await context.newPage();
      page.setDefaultTimeout(8_000);
      await page.clock.install({ time: new Date('2026-01-01T00:04:00Z') });
      await page.clock.pauseAt(new Date('2026-01-01T00:05:00Z'));
      const requests = [];
      page.on('request', (request) => {
        if (isConversationRead(request)) requests.push(request);
      });
      const search = '?status=HUMAN_ACTIVE&page=1';
      await page.goto(pageUrl + search);
      const main = page.getByRole('main');
      const overview = main.getByRole('region', { name: '상담 정보' });
      const history = main.getByRole('region', { name: '대화 이력' });
      await assertHistory(history, [initial]);
      await overview.getByText('AI 응답 실패 (합성 세부 사유)', { exact: true }).waitFor();
      await main
        .getByRole('region', { name: '처리 이력' })
        .getByText(/자동 처리 · AI 응답 실패 \(합성 세부 사유\)/)
        .waitFor();
      await overview.getByText(longOperatorId, { exact: true }).waitFor();
      assert.deepEqual(
        await overview
          .locator('dd')
          .evaluateAll((nodes) =>
            nodes
              .filter((node) => node.scrollWidth > node.clientWidth)
              .map((node) => node.textContent),
          ),
        [],
        '칸을 넘친 값',
      );

      const earlier = main.getByRole('region', { name: '같은 고객의 직전 상담' });
      await earlier.getByText('고객 요청', { exact: true }).waitFor();
      await earlier.getByRole('link', { name: `직전 상담 #${previousId} 열기` }).click();
      await page.waitForURL(`${origin}/support/conversations/${previousId}${search}`);
      await assertHistory(history, [previousText]);
      assert.equal(await earlier.count(), 0);
      assert.equal(await main.getByText(/합성 세부 사유/).count(), 0);
      assert.equal(
        await main
          .getByRole('link', { name: '상담 인박스', exact: true })
          .evaluate((link) => new URL(link.href).search),
        search,
      );
      assert.deepEqual(
        scenario.requests,
        [
          DETAIL_PATH,
          messagesTarget(0),
          `${CONVERSATIONS_PATH}/${previousId}`,
          messagesTarget(0, previousId),
        ].map(forwarded),
      );
      for (const request of requests) {
        assert.equal(await request.headerValue(OPERATOR_HEADER), OPERATOR_ID);
      }
    } finally {
      await context.close();
    }
  },
);

/** driver.js 는 안내를 띄운 뒤 첫 프레임이 끝나기 전에 누른 방향키를 버린다. 프레임을 넘기고 누른다 */
async function pressTourArrow(page, key) {
  await page.evaluate(
    () => new Promise((done) => requestAnimationFrame(() => requestAnimationFrame(done))),
  );
  await page.keyboard.press(key);
}

async function openAreaHelp(page) {
  const summary = page.getByRole('main').getByText('화면 도움말', { exact: true });
  await summary.focus();
  await page.keyboard.press('Enter');
  const start = page.getByRole('button', { name: '투어 시작', exact: true });
  await start.waitFor();
  return start;
}

function captureGuideWrites(page) {
  const requests = [];
  page.on('request', (request) => {
    const url = new URL(request.url());
    if (url.pathname.startsWith('/api/v1/admin/') && request.method() !== 'GET') {
      requests.push([request.method(), url.pathname]);
    }
  });
  return requests;
}

test(
  '빈 회원과 상담 목록에서 키보드로 안내를 닫고 다시 시작한다',
  { timeout: 45_000 },
  async () => {
    gateway.use([], { guideLists: true, inbox: [] });
    const context = await operatorContext('STAFF', { width: 390, height: 844 });
    try {
      const page = await context.newPage();
      page.setDefaultTimeout(8_000);
      await page.emulateMedia({ reducedMotion: 'reduce' });
      const writes = captureGuideWrites(page);
      const loaded = supportResponse(page, '/api/v1/admin/onboarding/me');
      await page.goto(origin + '/members');
      await (await loaded).finished();
      await page.getByText('아직 회원이 없습니다.', { exact: true }).waitFor();
      const tour = page.getByRole('dialog');
      assert.equal(await tour.count(), 0);
      const start = await openAreaHelp(page);
      await start.focus();
      await page.keyboard.press('Enter');
      await page.getByRole('dialog', { name: '역할로 회원 찾기', exact: true }).waitFor();
      await pressTourArrow(page, 'ArrowRight');
      await page.getByRole('dialog', { name: '회원 정보와 상태 확인', exact: true }).waitFor();
      await pressTourArrow(page, 'ArrowLeft');
      await page.getByRole('dialog', { name: '역할로 회원 찾기', exact: true }).waitFor();
      await page.keyboard.press('Escape');
      await tour.waitFor({ state: 'detached' });
      const replay = page.getByRole('button', { name: '처음부터 다시 보기', exact: true });
      assert.equal(await replay.evaluate((element) => element === document.activeElement), true);
      await page.keyboard.press('Enter');
      await page.getByRole('dialog', { name: '역할로 회원 찾기', exact: true }).waitFor();
      await tour.getByRole('button', { name: '안내 닫기' }).click();

      await page.getByRole('link', { name: '상담 인박스로 이동', exact: true }).click();
      await page.getByText('조건에 맞는 상담이 없습니다.', { exact: true }).waitFor();
      await (await openAreaHelp(page)).click();
      await page.getByRole('dialog', { name: '상태와 담당자로 문의 찾기', exact: true }).waitFor();
      await pressTourArrow(page, 'ArrowRight');
      await page.getByRole('dialog', { name: '상담 상세 열기', exact: true }).waitFor();
      await tour.getByRole('button', { name: '마치기' }).click();
      await tour.waitFor({ state: 'detached' });
      await replay.click();
      await page.getByRole('dialog', { name: '상태와 담당자로 문의 찾기', exact: true }).waitFor();
      await page.goBack();
      await page.getByRole('heading', { name: '회원', exact: true }).waitFor();
      await tour.waitFor({ state: 'detached' });

      await page.goto(origin + '/support/knowledge');
      await page.getByText('아직 문서가 없습니다.', { exact: true }).waitFor();
      await openAreaHelp(page);
      assert.equal(await page.getByText('문서 작성과 수정', { exact: true }).count(), 0);
      assert.deepEqual(writes, []);
    } finally {
      await context.close();
    }
  },
);

test(
  '본인 담당의 답장·종료와 지식 편집 안내는 관리 역할에서만 읽으며 쓰기 요청을 하지 않는다',
  { timeout: 45_000 },
  async () => {
    const scenario = gateway.use([initialPage], { guideLists: true });
    const context = await operatorContext('MANAGER');
    try {
      const page = await context.newPage();
      page.setDefaultTimeout(8_000);
      await page.emulateMedia({ reducedMotion: 'reduce' });
      const writes = captureGuideWrites(page);
      const loaded = supportResponse(page, '/api/v1/admin/onboarding/me');
      await page.goto(pageUrl);
      await (await loaded).finished();
      const draft = page.getByRole('textbox', { name: '답장 내용' });
      await draft.fill('보내지 않을 합성 초안');
      const tour = page.getByRole('dialog');
      await (await openAreaHelp(page)).click();
      await page.getByRole('dialog', { name: '상담 상태와 담당자 확인', exact: true }).waitFor();
      await pressTourArrow(page, 'ArrowRight');
      await page.getByRole('dialog', { name: '고객과 상담원 대화 확인', exact: true }).waitFor();
      await pressTourArrow(page, 'ArrowRight');
      await page.getByRole('dialog', { name: '답장 보내기 전 확인', exact: true }).waitFor();
      await pressTourArrow(page, 'ArrowRight');
      await page.getByRole('dialog', { name: '상담 종료 확인', exact: true }).waitFor();
      await page.keyboard.press('Escape');
      await tour.waitFor({ state: 'detached' });
      assert.equal(await draft.inputValue(), '보내지 않을 합성 초안');

      await page.goto(origin + '/support/knowledge');
      await openAreaHelp(page);
      await page.getByText('문서 작성과 수정', { exact: true }).waitFor();
      await page.getByText(/대표 관리자에게 넘기세요/).waitFor();
      assert.equal(await page.getByText('초안 승인과 게시', { exact: true }).count(), 0);
      assert.deepEqual(writes, []);
      assert.ok(scenario.requests.length >= 2);
      assert.ok(scenario.requests.every(({ method }) => method === 'GET'));
    } finally {
      await context.close();
    }
  },
);

test('대표 관리자 지식 안내에 승인·게시를 표시한다', { timeout: 30_000 }, async () => {
  gateway.use([], { guideLists: true });
  const context = await operatorContext('OWNER');
  try {
    const page = await context.newPage();
    page.setDefaultTimeout(8_000);
    await page.goto(origin + '/support/knowledge');
    await openAreaHelp(page);
    await page.getByText('초안 승인과 게시', { exact: true }).waitFor();
  } finally {
    await context.close();
  }
});

test('최초 콘솔 안내와 화면 투어가 겹치지 않는다', { timeout: 30_000 }, async () => {
  gateway.use([], { guideLists: true });
  const context = await operatorContext();
  const onboarding = Promise.withResolvers();
  try {
    const page = await context.newPage();
    page.setDefaultTimeout(8_000);
    await page.emulateMedia({ reducedMotion: 'reduce' });
    await page.route('**/api/v1/admin/onboarding/me', async (route) => {
      await onboarding.promise;
      await route.fulfill({
        json: { dataHeader: { success: true }, dataBody: { tours: [], tasks: [] } },
      });
    });
    await page.goto(origin + '/members');
    const start = await openAreaHelp(page);
    await start.click();
    await page.getByText('콘솔 안내를 확인 중입니다. 잠시 후 다시 시작해 주세요.').waitFor();
    const dialogs = page.getByRole('dialog');
    assert.equal(await dialogs.count(), 0);

    onboarding.resolve();
    await page.getByRole('dialog', { name: '어드민에 오신 것을 환영합니다' }).waitFor();
    assert.equal(await dialogs.count(), 1);
    await page.keyboard.press('Escape');
    await dialogs.waitFor({ state: 'detached' });
    await start.click();
    await page.getByRole('dialog', { name: '역할로 회원 찾기' }).waitFor();
    await page.keyboard.press('Escape');
    await dialogs.waitFor({ state: 'detached' });
  } finally {
    onboarding.resolve();
    await context.close();
  }
});
