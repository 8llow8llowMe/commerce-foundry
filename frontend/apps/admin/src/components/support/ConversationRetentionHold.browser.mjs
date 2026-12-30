// frontend/ 에서 pnpm --filter @cf/admin build 뒤 실행한다. Node 24와 로컬 Chromium이 필요하다.
// driver_dir=$(mktemp -d)
// npm install --prefix "$driver_dir" --no-audit --no-fund playwright-core@1.62.1
// NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//   node --test apps/admin/src/components/support/ConversationRetentionHold.browser.mjs
// 포트 3475를 사용 중이면 CF_SUPPORT_HOLD_PORT로 다른 로컬 포트를 지정한다.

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
  HOLDS_PATH,
  INITIAL_MESSAGE,
  LOOPBACK,
  MESSAGES_PATH,
  OTHER_OPERATOR_ID,
  PREVIOUS_HOLD,
  operatorCookie,
  startHoldGateway,
} from './conversation-retention-hold-browser-gateway.mjs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const port = Number(process.env.CF_SUPPORT_HOLD_PORT ?? 3475);
assert.ok(Number.isInteger(port) && port > 0 && port <= 65535, 'Invalid CF_SUPPORT_HOLD_PORT');
const origin = `http://${LOOPBACK}:${port}`;
const pageUrl = `${origin}/support/conversations/${CONVERSATION_ID}`;
const placeLabel = '보류 걸기';
const releaseLabel = '보류 풀기';
const noHold = '보류 없음 — 보존 기간이 지나면 본문이 지워질 수 있습니다.';
const holding = '보류 중 — 풀기 전까지 본문을 지우지 않습니다.';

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
  gateway = await startHoldGateway();
  const app = resolve(import.meta.dirname, '../../..');
  runtime = await mkdtemp(resolve(tmpdir(), 'cf-support-hold-'));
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

async function openConversation(role, viewport) {
  const context = await browser.newContext({ serviceWorkers: 'block', viewport });
  await context.route('**/*', (route) =>
    new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
  );
  await context.addCookies([operatorCookie(origin, role)]);
  const page = await context.newPage();
  page.setDefaultTimeout(8_000);
  assert.equal((await page.goto(pageUrl)).status(), 200);
  const hold = page.getByRole('region', { name: '본문 삭제 보류' });
  const history = page.getByRole('region', { name: '대화 이력' });
  await history.getByText(INITIAL_MESSAGE, { exact: true }).waitFor();
  return { context, page, hold, history };
}

const button = (hold, name) => hold.getByRole('button', { name, exact: true });

function assertFocused(locator) {
  return locator.and(locator.page().locator(':focus')).waitFor();
}

async function assertNoHorizontalOverflow(page) {
  const overflow = await page.evaluate(() => {
    const region = document
      .getElementById('conversation-retention-hold')
      .closest('section[aria-labelledby]');
    return [document.documentElement, region, ...region.querySelectorAll('*')]
      .filter((node) => node.clientWidth > 0 && node.scrollWidth > node.clientWidth)
      .map((node) => node.outerHTML.slice(0, 120));
  });
  assert.deepEqual(overflow, []);
}

test(
  '키보드로 보류를 걸면 새로고침 뒤에도 남고, 풀면 이력에 남는다',
  { timeout: 45_000 },
  async () => {
    const scenario = gateway.use({ holds: [PREVIOUS_HOLD] });
    const { context, page, hold } = await openConversation('MANAGER');
    try {
      await hold.getByText(noHold, { exact: true }).waitFor();
      assert.equal(await hold.getByRole('listitem').count(), 1);

      // 사유를 고르지 않으면 보내지 않는다
      await button(hold, placeLabel).focus();
      await page.keyboard.press('Enter');
      const reasons = hold.getByRole('radio');
      assert.equal(await reasons.count(), 4);
      await assertFocused(reasons.first());
      await page.keyboard.press('Enter');
      await hold.getByText('사유를 선택해 주세요.', { exact: true }).waitFor();
      assert.deepEqual(scenario.writes, []);

      // Escape 는 연 버튼으로 돌아간다
      await page.keyboard.press('Escape');
      await assertFocused(button(hold, placeLabel));

      await page.keyboard.press('Enter');
      await assertFocused(reasons.first());
      await page.keyboard.press('Space');
      await page.keyboard.press('Tab');
      await assertFocused(button(hold, placeLabel));
      await page.keyboard.press('Enter');
      await hold.getByText(holding, { exact: true }).waitFor();
      const saved = hold.getByRole('status').getByText('보류가 걸려 있습니다.', { exact: true });
      await saved.waitFor();
      await assertFocused(hold.getByRole('status'));

      await page.reload();
      await hold.getByText(holding, { exact: true }).waitFor();
      assert.equal(await saved.count(), 0);
      assert.equal(await hold.getByRole('listitem').count(), 2);
      assert.equal(await button(hold, placeLabel).count(), 0);

      await button(hold, releaseLabel).focus();
      await page.keyboard.press('Enter');
      await hold
        .getByText('풀면 다음 정리부터 본문이 지워질 수 있습니다.', { exact: true })
        .waitFor();
      await assertFocused(reasons.first());
      await page.keyboard.press('ArrowDown');
      assert.equal(await hold.getByRole('radio', { name: '잘못 등록' }).isChecked(), true);
      await page.keyboard.press('ArrowUp');
      await page.keyboard.press('Enter');
      await hold.getByText(noHold, { exact: true }).waitFor();
      const [latest, previous] = await hold.getByRole('listitem').allTextContents();
      assert.match(latest, /^고객 분쟁걸기 · 나 · .+풀기 · 보류 사유 종료 · 나 · /);
      assert.ok(previous.includes(`운영자 ID ${OTHER_OPERATOR_ID}`));

      const [placed, released, ...rest] = scenario.writes;
      assert.deepEqual(placed, { pathname: HOLDS_PATH, body: { reason: 'CUSTOMER_DISPUTE' } });
      assert.match(released.pathname.slice(HOLDS_PATH.length), /^\/\d+\/release$/);
      assert.deepEqual(released.body, { reason: 'REASON_ENDED' });
      assert.deepEqual(rest, []);
    } finally {
      await context.close();
    }
  },
);

test('STAFF 에게는 상태 · 이력만 보이고 버튼을 두지 않는다', { timeout: 35_000 }, async () => {
  const scenario = gateway.use({ holds: [{ ...PREVIOUS_HOLD, release: null }] });
  const { context, hold } = await openConversation('STAFF');
  try {
    await hold.getByText(holding, { exact: true }).waitFor();
    await hold.getByText('보류를 걸거나 풀 권한이 없습니다.', { exact: true }).waitFor();
    assert.equal(await hold.getByRole('listitem').count(), 1);
    assert.deepEqual(await hold.getByRole('button').allTextContents(), ['보류 상태 새로고침']);
    assert.deepEqual(scenario.writes, []);
  } finally {
    await context.close();
  }
});

test('보류 API 가 500 이어도 답장을 보낼 수 있다', { timeout: 35_000 }, async () => {
  const scenario = gateway.use({ holdsUnavailable: true });
  const { context, page, hold, history } = await openConversation('MANAGER');
  try {
    await hold
      .getByRole('alert')
      .getByText('보류 상태를 불러오지 못했습니다. 상담의 다른 기능은 그대로 쓸 수 있습니다.', {
        exact: true,
      })
      .waitFor();
    assert.equal(await hold.getByText('보류 없음').count(), 0);
    assert.deepEqual(await hold.getByRole('button').allTextContents(), ['다시 불러오기']);

    const content = '보류와 관계없는 합성 답장입니다.';
    const actions = page.getByRole('region', { name: '상담 처리' });
    const draft = actions.getByRole('textbox', { name: '답장 내용' });
    await draft.fill(content);
    const retried = page.waitForResponse((response) => response.url() === origin + HOLDS_PATH);
    await button(hold, '보류 상태 다시 불러오기').click();
    assert.equal((await retried).status(), 500);
    assert.equal(await draft.inputValue(), content);
    await actions.getByRole('button', { name: '답장 보내기', exact: true }).click();
    await history.getByText(content, { exact: true }).waitFor();
    assert.deepEqual(scenario.writes, [{ pathname: MESSAGES_PATH, body: { content } }]);
  } finally {
    await context.close();
  }
});

test('모바일 폭에서 가로로 넘치지 않는다', { timeout: 35_000 }, async () => {
  gateway.use({ holds: [{ ...PREVIOUS_HOLD, release: null }] });
  const { context, page, hold } = await openConversation('MANAGER', { width: 360, height: 740 });
  try {
    await hold.getByText(holding, { exact: true }).waitFor();
    await assertNoHorizontalOverflow(page);
    await button(hold, releaseLabel).click();
    await assertNoHorizontalOverflow(page);
    await hold.getByRole('radio').first().check();
    await button(hold, releaseLabel).click();
    await hold.getByText(noHold, { exact: true }).waitFor();
    await button(hold, placeLabel).click();
    assert.equal(await hold.getByRole('radio').count(), 4);
    await assertNoHorizontalOverflow(page);
  } finally {
    await context.close();
  }
});
