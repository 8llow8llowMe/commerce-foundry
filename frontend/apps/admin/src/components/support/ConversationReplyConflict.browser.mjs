// frontend/ 에서 pnpm --filter @cf/admin build 뒤 실행한다. Node 24와 로컬 Chromium이 필요하다.
// driver_dir=$(mktemp -d)
// npm install --prefix "$driver_dir" --no-audit --no-fund playwright-core@1.62.1
// NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//   node --test apps/admin/src/components/support/ConversationReplyConflict.browser.mjs
// 포트 3473을 사용 중이면 CF_SUPPORT_REPLY_PORT로 다른 로컬 포트를 지정한다.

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
  ASSIGN_PATH,
  CONVERSATION_ID,
  DETAIL_PATH,
  FIRST_OPERATOR,
  INITIAL_MESSAGE,
  LOOPBACK,
  MESSAGES_PATH,
  NEW_MESSAGE,
  OPERATOR_HEADER,
  REPLY_KEY,
  SECOND_OPERATOR,
  operatorCookie,
  startReplyGateway,
} from './conversation-reply-browser-gateway.mjs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const port = Number(process.env.CF_SUPPORT_REPLY_PORT ?? 3473);
assert.ok(Number.isInteger(port) && port > 0 && port <= 65535, 'Invalid CF_SUPPORT_REPLY_PORT');
const origin = `http://${LOOPBACK}:${port}`;
const pageUrl = `${origin}/support/conversations/${CONVERSATION_ID}`;
const conflictDraft = '담당 변경 전에 작성한 합성 답장입니다.\n두 번째 줄입니다.';
const deniedDraft = '쓰기 권한 확인용 합성 답장입니다.';
const sendLabel = '답장 보내기';
const retryLabel = '같은 답장 다시 보내기';
const closeLabel = '상담 종료';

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
  gateway = await startReplyGateway();
  const app = resolve(import.meta.dirname, '../../..');
  runtime = await mkdtemp(resolve(tmpdir(), 'cf-support-reply-'));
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

async function operatorContext(id) {
  const context = await browser.newContext({ serviceWorkers: 'block' });
  await context.route('**/*', (route) =>
    new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
  );
  await context.addCookies([operatorCookie(origin, id)]);
  return context;
}

function supportResponse(page, method, pathname, cursor) {
  const response = page.waitForResponse((result) => {
    const url = new URL(result.url());
    return (
      result.request().method() === method &&
      url.pathname === pathname &&
      url.origin === origin &&
      (cursor === undefined || url.searchParams.get('cursor') === String(cursor))
    );
  });
  // 다른 검증이 먼저 실패하면 정리 과정에서 닫히는 응답 대기까지 거절될 수 있다.
  void response.catch(() => {});
  return response;
}

async function pausePolling(page) {
  await page.clock.pauseAt(new Date((await page.evaluate(() => Date.now())) + 500));
}

async function waitForNextPoll(page, cursor) {
  const response = supportResponse(page, 'GET', MESSAGES_PATH, cursor);
  await page.clock.runFor(10_000);
  const poll = await response;
  assert.equal(poll.status(), 200);
  await poll.finished();
}

async function assertError(response, status, code) {
  assert.equal(response.status(), status);
  assert.equal((await response.json()).dataHeader.resultCode, code);
}

async function openReply(context, text) {
  const page = await context.newPage();
  page.setDefaultTimeout(8_000);
  await page.clock.install();
  const replies = [];
  page.on('request', (request) => {
    if (request.method() === 'POST' && new URL(request.url()).pathname === MESSAGES_PATH) {
      replies.push(request);
    }
  });

  const detailRead = supportResponse(page, 'GET', DETAIL_PATH);
  const historyRead = supportResponse(page, 'GET', MESSAGES_PATH);
  assert.equal((await page.goto(pageUrl)).status(), 200);
  assert.equal((await detailRead).status(), 200);
  assert.equal((await historyRead).status(), 200);
  const overview = page.getByRole('region', { name: '상담 정보' });
  const history = page.getByRole('region', { name: '대화 이력' });
  const actions = page.getByRole('region', { name: '상담 처리' });
  const draft = actions.getByRole('textbox', { name: '답장 내용' });
  const send = actions.getByRole('button', { name: sendLabel, exact: true });
  await overview.getByText('내 담당', { exact: true }).waitFor();
  await history.getByText(INITIAL_MESSAGE, { exact: true }).waitFor();
  await draft.fill(text);
  assert.ok(await send.isEnabled());
  assert.equal(replies.length, 0);
  return { page, overview, history, actions, draft, send, replies };
}

async function assertDraftLocked(screen, text) {
  const { actions, draft, page } = screen;
  await draft.and(page.locator('textarea[readonly]')).waitFor();
  assert.equal(await draft.inputValue(), text);
  for (const name of [
    sendLabel,
    retryLabel,
    closeLabel,
    '종료 확인',
    '해결 처리',
    '해결 확인',
    '내가 수락하기',
  ]) {
    assert.equal(await page.getByRole('button', { name, exact: true }).count(), 0, name);
  }
  assert.equal(await actions.getByRole('status').count(), 0);
  assert.equal(page.url(), pageUrl);
}

async function assertSingleReply(screen, scenario, content) {
  assert.equal(screen.replies.length, 1, '브라우저에서 답장 POST 1건만 전송해야 합니다.');
  const [reply] = screen.replies;
  assert.equal(reply.url(), origin + MESSAGES_PATH);
  assert.equal(await reply.headerValue(OPERATOR_HEADER), FIRST_OPERATOR);
  const key = await reply.headerValue('idempotency-key');
  assert.match(key, REPLY_KEY);
  assert.deepEqual(reply.postDataJSON(), { content });
  assert.deepEqual(
    scenario.requests.filter(
      ({ method, pathname }) => method === 'POST' && pathname === MESSAGES_PATH,
    ),
    [{ method: 'POST', pathname: MESSAGES_PATH, actor: FIRST_OPERATOR, body: { content }, key }],
  );
}

test(
  '다른 운영자의 재배정과 답장 연속 제출이 겹치면 상세와 이력을 다시 읽는다',
  { timeout: 45_000 },
  async () => {
    const scenario = gateway.use({ holdReply: true });
    const first = await operatorContext(FIRST_OPERATOR);
    const second = await operatorContext(SECOND_OPERATOR);
    try {
      const screen = await openReply(first, conflictDraft);
      const { page, overview, history, actions, draft, send } = screen;
      // 답장 응답으로 시작한 조회와 10초 주기 메시지 조회를 구분한다.
      await pausePolling(page);

      const replyResponse = supportResponse(page, 'POST', MESSAGES_PATH);
      const submissions = await send.evaluate((button) => {
        let count = 0;
        const form = button.form;
        const record = () => count++;
        form.addEventListener('submit', record);
        form.requestSubmit(button);
        form.requestSubmit(button);
        form.removeEventListener('submit', record);
        return count;
      });
      assert.equal(submissions, 2, '응답이 보류된 동안 두 번의 제출 이벤트가 있어야 합니다.');
      await withDeadline(scenario.replyArrived, 8, '답장 POST가 게이트웨이에 도착하지 않았습니다.');
      await draft.and(page.locator('textarea[readonly]')).waitFor();
      assert.ok(await send.isDisabled());
      await assertSingleReply(screen, scenario, conflictDraft);

      const assignment = await second.request.post(origin + ASSIGN_PATH, {
        headers: { origin, 'sec-fetch-site': 'same-origin', [OPERATOR_HEADER]: SECOND_OPERATOR },
        data: { assigneeMemberId: SECOND_OPERATOR },
        maxRedirects: 0,
      });
      assert.equal(assignment.status(), 200);
      assert.equal(
        (await assignment.json()).dataBody.conversation.assigneeMemberId,
        SECOND_OPERATOR,
      );
      assert.deepEqual(scenario.requests.at(-1), {
        method: 'POST',
        pathname: ASSIGN_PATH,
        actor: SECOND_OPERATOR,
        body: { assigneeMemberId: SECOND_OPERATOR },
      });
      await overview.getByText('내 담당', { exact: true }).waitFor();
      scenario.addCustomerMessage();

      const afterAssignment = scenario.requests.length;
      const freshDetail = supportResponse(page, 'GET', DETAIL_PATH);
      const freshHistory = supportResponse(page, 'GET', MESSAGES_PATH);
      scenario.releaseReply();
      await assertError(await replyResponse, 409, 'SUPPORT_023');
      await actions
        .getByRole('alert')
        .getByText('상담 상태나 담당자가 바뀌었습니다. 최신 상담 정보를 확인해 주세요.', {
          exact: true,
        })
        .waitFor();
      assert.equal((await freshDetail).status(), 200);
      assert.equal((await freshHistory).status(), 200);
      assert.deepEqual(scenario.requests.slice(afterAssignment), [
        { method: 'GET', pathname: DETAIL_PATH, actor: FIRST_OPERATOR, assignee: SECOND_OPERATOR },
        { method: 'GET', pathname: MESSAGES_PATH, actor: FIRST_OPERATOR, cursor: 1, lastSeq: 2 },
      ]);
      await overview.getByText(SECOND_OPERATOR, { exact: true }).waitFor();
      assert.equal(await overview.getByText('내 담당', { exact: true }).count(), 0);
      await history.getByText(NEW_MESSAGE, { exact: true }).waitFor();
      assert.equal(await history.getByRole('listitem').count(), 2);
      await assertDraftLocked(screen, conflictDraft);
      await waitForNextPoll(page, 2);
      await assertSingleReply(screen, scenario, conflictDraft);
    } finally {
      scenario.releaseReply();
      await Promise.all([first.close(), second.close()]);
    }
  },
);

test(
  '답장 POST만 403이면 인라인 경고와 읽기 전용 초안을 유지한다',
  { timeout: 35_000 },
  async () => {
    const scenario = gateway.use({ firstCanManage: false });
    const context = await operatorContext(FIRST_OPERATOR);
    try {
      const screen = await openReply(context, deniedDraft);
      const { page, actions, history, overview, send } = screen;
      const replyResponse = supportResponse(page, 'POST', MESSAGES_PATH);
      await send.click();
      await assertError(await replyResponse, 403, 'SECURITY_005');
      await actions
        .getByRole('alert')
        .getByText('권한이 없어 처리하지 못했습니다.', { exact: true })
        .waitFor();
      await overview.getByText('내 담당', { exact: true }).waitFor();
      await pausePolling(page);
      scenario.addCustomerMessage();

      const historyRead = supportResponse(page, 'GET', MESSAGES_PATH, 1);
      await history.getByRole('button', { name: '새 메시지 확인', exact: true }).click();
      assert.equal((await historyRead).status(), 200);
      await history.getByText(INITIAL_MESSAGE, { exact: true }).waitFor();
      await history.getByText(NEW_MESSAGE, { exact: true }).waitFor();
      assert.equal(await history.getByRole('listitem').count(), 2);
      await assertDraftLocked(screen, deniedDraft);
      await waitForNextPoll(page, 2);
      await assertSingleReply(screen, scenario, deniedDraft);
    } finally {
      await context.close();
    }
  },
);
