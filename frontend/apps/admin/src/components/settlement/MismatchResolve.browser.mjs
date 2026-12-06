// Chromium regression for #221. Requires Node 24, local Chromium and the frontend workspace install.
// Use a separate worktree or stop the admin dev server in this worktree first.
// From the repository root, install the optional browser driver outside the workspace and run:
//   driver_dir="$(mktemp -d)"
//   npm install --prefix "$driver_dir" --no-audit --no-fund playwright-core@1.58.2
//   NODE_PATH="$driver_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium \
//     node --test frontend/apps/admin/src/components/settlement/MismatchResolve.browser.mjs

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { createRequire } from 'node:module';
import { resolve } from 'node:path';
import { after, before, describe, it } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import {
  CONFLICT_MESSAGE,
  DAYS_PATH,
  MISMATCHES_PATH,
  RESOLVED_AT,
  RESOLVE_PATH,
  SOLD_DATE,
  startSettlementGateway,
} from './settlement-browser-gateway.mjs';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const ADMIN_DIR = resolve(import.meta.dirname, '../../..');
const SETTLEMENTS_URL = `/settlements?from=${SOLD_DATE}&to=${SOLD_DATE}`;
const SUCCESS = '불일치를 해소했습니다.';
const AMOUNTS = {
  expected: { amount: 12_000, currency: 'KRW' },
  actual: { amount: 11_500, currency: 'KRW' },
};

async function withDeadline(promise, ms, message) {
  return Promise.race([promise, delay(ms, null, { ref: false }).then(() => assert.fail(message))]);
}

function startNext(gatewayUrl) {
  const next = spawn(
    process.execPath,
    [require.resolve('next/dist/bin/next'), 'dev', '-H', '127.0.0.1', '-p', '0'],
    {
      cwd: ADMIN_DIR,
      env: {
        ...process.env,
        NODE_ENV: 'development',
        GATEWAY_URL: gatewayUrl,
        NEXT_TELEMETRY_DISABLED: '1',
        FORCE_COLOR: '0',
      },
      stdio: ['ignore', 'pipe', 'pipe'],
    },
  );
  let output = '';
  let exited = false;
  const ready = Promise.withResolvers();
  const closed = new Promise((done) => {
    next.once('close', (code, signal) => {
      exited = true;
      done();
      ready.reject(new Error(`Next exited (${code ?? signal})\n${output}`));
    });
  });
  next.once('error', ready.reject);
  for (const stream of [next.stdout, next.stderr]) {
    stream.on('data', (chunk) => {
      output = (output + chunk).slice(-8_000);
      const origin = output.match(/Local:\s+(http:\/\/127\.0\.0\.1:\d+)/)?.[1];
      if (origin && /Ready in/.test(output)) ready.resolve(origin);
    });
  }
  return {
    async waitForOrigin() {
      try {
        return await withDeadline(ready.promise, 45_000, 'Next did not become ready');
      } catch (cause) {
        throw new Error(`Failed to start the local admin app\n${output}`, { cause });
      }
    },
    async close() {
      if (exited) return;
      next.kill('SIGTERM');
      await Promise.race([closed, delay(5_000, null, { ref: false })]);
      if (!exited) next.kill('SIGKILL');
      await closed;
    },
  };
}

function mismatchRow(page) {
  return page
    .getByRole('table', { name: '대사 불일치 목록' })
    .getByRole('row')
    .filter({ has: page.getByRole('cell', { name: 'fixture2***', exact: true }) });
}

async function visitSettlements(page, origin) {
  const url = `${origin}${SETTLEMENTS_URL}`;
  const response = await page.goto(url, { waitUntil: 'domcontentloaded' });
  assert.equal(response?.status(), 200);
  assert.equal(page.url(), url);
  await page.getByRole('heading', { name: '정산 조회', exact: true }).waitFor();
  await page.getByRole('table', { name: '일별 정산 요약' }).waitFor();
  await mismatchRow(page).waitFor();
}

async function assertRow(page, note) {
  const row = mismatchRow(page);
  await row.getByRole('cell', { name: note ? '해결' : '미해결', exact: true }).waitFor();
  const headers = await page
    .getByRole('table', { name: '대사 불일치 목록' })
    .getByRole('columnheader')
    .allTextContents();
  const column = (name) => {
    const index = headers.indexOf(name);
    assert.notEqual(index, -1, `Missing column: ${name}`);
    return row.locator('th, td').nth(index);
  };
  assert.equal(await column('결제 기록 금액').textContent(), '12,000원');
  assert.equal(await column('PG 금액').textContent(), '11,500원');
  const resolveButton = row.getByRole('button', { name: /^직접 해소/ });
  if (note) {
    await row.getByRole('cell', { name: '직접 확인 후 해소', exact: true }).waitFor();
    await row.getByRole('cell', { name: note, exact: true }).waitFor();
    assert.equal(
      await column('해소 시각 (KST)').locator('time').getAttribute('datetime'),
      RESOLVED_AT,
    );
    assert.equal(await resolveButton.count(), 0);
  } else {
    await resolveButton.waitFor();
    for (const name of ['해소 방법', '해소 시각 (KST)', '해소 사유']) {
      assert.equal(await column(name).textContent(), '—');
    }
  }
}

async function openPanel(page, input) {
  await mismatchRow(page)
    .getByRole('button', { name: /^직접 해소/ })
    .click();
  const panel = page.getByRole('group', { name: '불일치 직접 해소' });
  const reason = panel.getByRole('textbox', { name: '해소 사유' });
  await reason.fill(input);
  return { panel, reason };
}

async function submit(page, origin, session, panel) {
  const response = page.waitForResponse(
    (result) => result.url() === `${origin}${RESOLVE_PATH}` && result.request().method() === 'POST',
  );
  // The gateway deliberately holds the response until the caller releases it.
  void response.catch(() => {});
  await panel.getByRole('button', { name: '직접 해소', exact: true }).click();
  await withDeadline(session.received.promise, 10_000, 'Resolve POST did not reach the gateway');
  return { response };
}

function assertAttempts(session, reason, status) {
  assert.deepEqual(session.attempts, [{ body: { reason }, status }]);
}

function assertFreshRead(session, afterIndex, note) {
  const reads = session.reads.slice(afterIndex);
  assert.ok(
    reads.some(({ path }) => path === DAYS_PATH),
    'Daily summary did not reach the gateway',
  );
  const latest = reads.filter(({ path }) => path === MISMATCHES_PATH).at(-1)?.row;
  assert.ok(latest, 'Mismatch list did not reach the gateway');
  assert.equal(latest.status.code, note ? 'RESOLVED' : 'OPEN');
  assert.equal(latest.resolution?.code ?? null, note ? 'MANUAL' : null);
  assert.equal(latest.resolvedAt, note ? RESOLVED_AT : null);
  assert.equal(latest.resolutionNote, note);
  assert.deepEqual({ expected: latest.expected, actual: latest.actual }, AMOUNTS);
}

describe('#221 settlement resolution through Chromium and the admin BFF', () => {
  let gateway;
  let next;
  let origin;
  let browser;

  before(async () => {
    gateway = await startSettlementGateway();
    next = startNext(gateway.origin);
    origin = await next.waitForOrigin();
    const health = await fetch(`${origin}/api/health`, { signal: AbortSignal.timeout(20_000) });
    assert.equal(health.status, 200);
    assert.deepEqual(await health.json(), { app: 'UP', gateway: 'UP' });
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
        await next?.close();
      } finally {
        await gateway?.close();
      }
    }
  });

  async function assertAfterReopening(page, context, session, note) {
    const beforeReopening = session.reads.length;
    await page.close();
    const reopened = await context.newPage();
    await visitSettlements(reopened, origin);
    await assertRow(reopened, note);
    assertFreshRead(session, beforeReopening, note);
    assert.equal(await reopened.getByText(SUCCESS, { exact: true }).count(), 0);
  }

  async function scenario(run, options) {
    const session = gateway.createSession(options);
    const context = await browser.newContext({ serviceWorkers: 'block' });
    const browserWrites = [];
    const offOrigin = [];
    context.on('request', (request) => {
      const url = new URL(request.url());
      if (url.origin !== origin) offOrigin.push(url.origin);
      if (!['GET', 'HEAD', 'OPTIONS'].includes(request.method())) {
        browserWrites.push([request.method(), url.pathname]);
      }
    });
    try {
      await context.addCookies([
        { name: 'cf_admin_at', value: session.token, url: origin, httpOnly: true, sameSite: 'Lax' },
      ]);
      const page = await context.newPage();
      await visitSettlements(page, origin);
      await assertRow(page, null);
      assert.doesNotMatch(await page.evaluate(() => document.cookie), /cf_admin_at/);
      await run(page, context, session);
      assert.deepEqual(browserWrites, [['POST', RESOLVE_PATH]]);
      assert.deepEqual(offOrigin, [], 'Browser requests must stay on the admin origin');
    } finally {
      session.reply.resolve();
      await context.close();
    }
  }

  it('saves one trimmed reason and reads the persisted resolution in a new document', async () => {
    await scenario(async (page, context, session) => {
      const note = '합성 정산서 확인';
      const { panel, reason } = await openPanel(page, `  ${note}\u3000`);
      const { response } = await submit(page, origin, session, panel);
      const pending = panel.getByRole('button', { name: '보내는 중…', exact: true });
      await pending.waitFor();
      assert.equal(await pending.getAttribute('aria-disabled'), 'true');
      await reason.press('Enter');

      const beforeRefresh = session.reads.length;
      session.reply.resolve();
      assert.equal((await response).status(), 200);
      await page.getByText(SUCCESS, { exact: true }).waitFor();
      await assertRow(page, note);
      await page.getByRole('table', { name: '일별 정산 요약' }).waitFor();
      assertFreshRead(session, beforeRefresh, note);

      await assertAfterReopening(page, context, session, note);
      assertAttempts(session, note, 200);
      assert.deepEqual(session.writes, [{ actor: 'requester', note }]);
    });
  });

  it('reports a 409 conflict and reloads only the competing resolution', async () => {
    await scenario(async (page, _context, session) => {
      const reason = '합성 요청자 확인';
      const competitorNote = '합성 다른 관리자 확인';
      const { panel } = await openPanel(page, reason);
      const { response } = await submit(page, origin, session, panel);
      session.save(competitorNote, 'competitor');
      session.reply.resolve();

      const conflict = await response;
      assert.equal(conflict.status(), 409);
      assert.equal((await conflict.json()).dataHeader.resultCode, 'SETTLEMENT_007');
      await panel.getByRole('alert').getByText(CONFLICT_MESSAGE, { exact: true }).waitFor();
      assert.equal(await panel.getByRole('button', { name: '직접 해소', exact: true }).count(), 0);
      assert.equal(await page.getByText(SUCCESS, { exact: true }).count(), 0);

      const beforeRefresh = session.reads.length;
      await panel.getByRole('button', { name: '목록 다시 불러오기', exact: true }).click();
      await assertRow(page, competitorNote);
      await page.getByRole('table', { name: '일별 정산 요약' }).waitFor();
      assertFreshRead(session, beforeRefresh, competitorNote);
      assert.equal(await page.getByText(reason, { exact: true }).count(), 0);
      assert.equal(await page.getByText(SUCCESS, { exact: true }).count(), 0);
      assertAttempts(session, reason, 409);
      assert.deepEqual(session.writes, [{ actor: 'competitor', note: competitorNote }]);
    });
  });

  it('honors a backend 403 and keeps the mismatch open after reopening', async () => {
    await scenario(
      async (page, context, session) => {
        const reason = '합성 권한 거절 확인';
        const { panel } = await openPanel(page, reason);
        const { response } = await submit(page, origin, session, panel);
        session.reply.resolve();

        const forbidden = await response;
        assert.equal(forbidden.status(), 403);
        assert.equal((await forbidden.json()).dataHeader.resultCode, 'SECURITY_005');
        await panel.getByText('이 기능을 사용할 권한이 없습니다.', { exact: true }).waitFor();
        assert.equal(
          await panel.getByRole('button', { name: '직접 해소', exact: true }).count(),
          0,
        );
        assert.equal(await page.getByText(SUCCESS, { exact: true }).count(), 0);
        await assertRow(page, null);

        await assertAfterReopening(page, context, session, null);
        assertAttempts(session, reason, 403);
        assert.deepEqual(session.writes, []);
      },
      { canWrite: false },
    );
  });
});
