// 매출 문장 질문(홈 · 결과 화면)과 탐지 결과 AI 설명의 브라우저 시험. 자료는 모두 합성이다.
// Node 24, 프런트엔드 pnpm 설치, Chromium과 NODE_PATH로 제공하는 playwright-core가 필요하다.
// 저장소 루트에서 CHROMIUM_PATH=/usr/bin/chromium node --test frontend/apps/admin/src/components/assistant/AssistantJobs.browser.mjs
// CF_SHOTS_DIR을 주면 그 폴더에 1280px · 390px 화면을 저장한다.

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { join, resolve } from 'node:path';
import { json as readJson } from 'node:stream/consumers';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const LOOPBACK = '127.0.0.1';
const API = '/api/v1/admin/assistant';
const INQUIRIES = API + '/sales-inquiries';
const EXPLANATIONS = API + '/finding-explanations';
const ID = '9250000000000001';
const QUESTION = '지난주 카테고리별 매출과 합성 문장';
const WIDTHS = [1280, 390];
const meta = (code, name = '', description = '') => ({ code, name, description });
const token = (role, sub = '501') =>
  'eyJhbGciOiJIUzI1NiJ9.' +
  Buffer.from(JSON.stringify({ sub, role })).toString('base64url') +
  '.synthetic';

const row = (rank, name, quantity, amount, currency) => ({
  rank,
  name,
  quantity,
  amount: { amount, currency },
});
const answer = {
  kind: meta('CATEGORY_SALES', '카테고리별 매출', '환불을 빼지 않은 주문 금액입니다.'),
  unsupportedReason: null,
  period: {
    code: 'LAST_WEEK',
    name: '지난주',
    startDate: '2026-12-21',
    endDate: '2026-12-27',
    zone: 'Asia/Seoul',
    clamped: false,
  },
  requestedCurrency: null,
  evidence: meta('PARTIAL', '일부 날짜 기록', '매출 기록이 있는 날짜만 계산했습니다.'),
  periodDays: 7,
  recordedDays: 6,
  missingDates: ['2026-12-25'],
  truncatedDates: [],
  currencies: [
    {
      currency: 'KRW',
      netSales: null,
      orderCount: null,
      rows: [
        row(1, '합성 카테고리 가', 1200, 1234567890, 'KRW'),
        row(2, '띄어쓰기없이아주길게이어지는합성카테고리이름'.repeat(3), 3, 45000, 'KRW'),
      ],
    },
    {
      currency: 'USD',
      netSales: null,
      orderCount: null,
      rows: [row(1, '합성 카테고리 나', 2, 8950, 'USD')],
    },
  ],
  text: '2026-12-21 ~ 2026-12-27 중 매출 기록이 있는 6일의 카테고리별 주문 금액입니다. 환불을 빼지 않은 주문 금액 기준입니다.',
  notices: ['매출 기록이 없는 날짜가 있습니다.', '카테고리는 집계할 때의 카테고리입니다.'],
  answeredAt: '2026-12-30T01:00:00Z',
};
const explanation = {
  countedAt: '2026-12-30T01:00:00Z',
  scanState: meta('INCOMPLETE', '끝까지 실행하지 못함'),
  lastCompleteScanAt: '2026-12-29T01:00:00Z',
  openCount: 12,
  severityCounts: [
    { severity: meta('CRITICAL', '긴급'), count: 2 },
    { severity: meta('WARNING', '주의'), count: 10 },
    { severity: meta('INFO', '안내'), count: 0 },
  ],
  sentences: [
    { code: 'COUNT', text: '확인이 필요한 ‘출고 지연 주문’ 탐지 결과는 12건입니다.' },
    { code: 'RULE', text: '결제 후 48시간이 지나도록 출고되지 않은 주문을 찾는 규칙입니다.' },
    { code: 'NEXT', text: '탐지 결과 목록에서 주문을 하나씩 열어 확인해 주세요.' },
  ],
  notices: [
    '정해진 규칙에 걸린 목록이며, 문제가 있다고 판정한 것은 아닙니다.',
    '마지막 탐지를 끝까지 실행하지 못해 빠진 건이 있을 수 있습니다.',
    '지금 목록과 다를 수 있습니다.',
  ],
};
const overdue = meta('OVERDUE_FULFILLMENT', '출고 지연 주문');
const finding = {
  findingId: '7001',
  type: overdue,
  status: meta('OPEN', '확인 필요'),
  severity: meta('WARNING', '주의'),
  sourceId: '9001',
  linkPath: '/admin/orders/9001',
  occurredAt: '2026-12-25T02:00:00Z',
  firstDetectedAt: '2026-12-27T03:00:00Z',
  lastSeenAt: '2026-12-30T00:50:00Z',
  resolvedAt: null,
};

/** 접수마다 `replies` 에서 상태를 하나 꺼낸다(기본 202). 조회는 첫 번째만 진행 중이다. */
function syntheticGateway() {
  const posts = [];
  const reads = [];
  const replies = [];
  const server = createServer(async (request, response) => {
    const url = new URL(request.url, 'http://gateway.invalid');
    let status = 404;
    let resultCode = null;
    let dataBody = null;
    const collection = [INQUIRIES, EXPLANATIONS].find((path) => url.pathname.startsWith(path));
    if (collection && request.method === 'POST') {
      const body = await readJson(request);
      posts.push({ path: url.pathname, key: request.headers['idempotency-key'], body });
      [status, resultCode] = replies.shift() ?? [202, null];
      if (status === 202) {
        dataBody =
          collection === INQUIRIES
            ? { inquiryId: ID, replayed: false }
            : { explanationId: ID, replayed: false, type: overdue };
      }
    } else if (collection) {
      reads.push(url.pathname);
      status = 200;
      const running = posts.length > 0 && reads.length === 1;
      const common = {
        status: running
          ? meta('RUNNING', '확인 중', '값을 찾고 있습니다.')
          : meta('SUCCEEDED', '완료', '결과를 만들었습니다.'),
        retryScheduledAt: null,
        failureNotice: null,
      };
      dataBody =
        collection === INQUIRIES
          ? { inquiryId: ID, ...common, answer: running ? null : answer }
          : {
              explanationId: ID,
              type: overdue,
              ...common,
              explanation: running ? null : explanation,
            };
    } else if (url.pathname === API + '/findings') {
      status = 200;
      dataBody = { contents: [finding], page: 0, size: 20, totalElements: 45, totalPages: 3 };
    }
    response.writeHead(status, {
      'content-type': 'application/json',
      'cache-control': 'no-store',
    });
    response.end(
      JSON.stringify({
        dataHeader: { success: status < 400, resultCode, resultMessage: null },
        dataBody,
      }),
    );
  });
  return {
    server,
    posts,
    reads,
    replies,
    reset: () => [posts, reads, replies].forEach((list) => list.splice(0)),
  };
}

async function startAdmin(t, gatewayUrl) {
  const child = spawn(
    process.execPath,
    [require.resolve('next/dist/bin/next'), 'dev', '-H', LOOPBACK, '-p', '0'],
    {
      cwd: resolve(import.meta.dirname, '../../..'),
      env: {
        ...process.env,
        GATEWAY_URL: gatewayUrl,
        NEXT_TELEMETRY_DISABLED: '1',
        FORCE_COLOR: '0',
      },
      stdio: ['ignore', 'pipe', 'pipe'],
    },
  );
  const ready = Promise.withResolvers();
  const closed = once(child, 'exit');
  t.after(async () => {
    if (child.exitCode === null && child.signalCode === null) child.kill('SIGTERM');
    await closed;
  });
  let logs = '';
  for (const stream of [child.stdout, child.stderr]) {
    stream.on('data', (chunk) => {
      logs = (logs + chunk).slice(-8000);
      const origin = /Local:\s+(http:\/\/127\.0\.0\.1:\d+)/.exec(logs)?.[1];
      if (origin && logs.includes('Ready in')) ready.resolve(origin);
    });
  }
  closed.then(() => ready.reject(new Error(logs)), ready.reject);
  return Promise.race([
    ready.promise,
    delay(30_000, null, { ref: false }).then(() => assert.fail(logs)),
  ]);
}

async function capture(page, target, name) {
  for (const width of WIDTHS) {
    await page.setViewportSize({ width, height: 900 });
    const overflow = await page.evaluate(() => {
      const { scrollWidth, clientWidth } = document.documentElement;
      return scrollWidth - clientWidth;
    });
    assert.ok(overflow <= 0, `${name} ${width}px 에서 가로로 ${overflow}px 넘친다`);
    const box = await target.evaluate((node) => ({
      right: node.getBoundingClientRect().right,
      inner: node.scrollWidth - node.clientWidth,
    }));
    assert.ok(box.right <= width && box.inner <= 0, `${name} ${width}px 구역이 넘친다`);
    if (process.env.CF_SHOTS_DIR) {
      await target.screenshot({ path: join(process.env.CF_SHOTS_DIR, `${name}-${width}.png`) });
    }
  }
  await page.setViewportSize({ width: 1280, height: 900 });
}

test('매출 문장 질문과 탐지 결과 설명', { timeout: 300_000 }, async (t) => {
  const gateway = syntheticGateway();
  gateway.server.listen(0, LOOPBACK);
  await once(gateway.server, 'listening');
  t.after(() => {
    gateway.server.closeAllConnections();
    gateway.server.close();
  });
  const origin = await startAdmin(t, `http://${LOOPBACK}:${gateway.server.address().port}`);
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE 127.0.0.1'],
  });
  t.after(() => browser.close());

  async function withPage(role, run, options = {}) {
    gateway.reset();
    const context = await browser.newContext({ serviceWorkers: 'block', ...options });
    try {
      context.setDefaultTimeout(30_000);
      await context.addInitScript(() =>
        localStorage.setItem('cf_admin_tour_seen', '["console-v1"]'),
      );
      await context.addCookies([
        { name: 'cf_admin_at', value: token(role), url: origin, httpOnly: true },
      ]);
      const page = await context.newPage();
      const addresses = [];
      page.on('request', (request) => addresses.push(request.url()));
      page.on('framenavigated', (frame) => addresses.push(frame.url()));
      await run(page, addresses);
    } finally {
      await context.close();
    }
  }
  const assertNoSentence = (addresses) => {
    for (const address of addresses) {
      assert.ok(!decodeURIComponent(address.replace(/\+/g, ' ')).includes('합성 문장'), address);
    }
  };

  await t.test('홈에서 접수 → 진행 → 답을 보고 결과 화면을 연다', () =>
    withPage('MANAGER', async (page, addresses) => {
      await page.goto(origin);
      const section = page.getByRole('region', { name: '매출을 문장으로 묻기', exact: true });
      const submit = section.getByRole('button', { name: '매출 물어보기' });
      await capture(page, section, 'inquiry-form');
      const input = section.getByRole('textbox', { name: '매출 질문' });
      assert.equal(await input.getAttribute('name'), null);
      await input.fill(QUESTION);
      await submit.dblclick();
      await section.getByText('확인 중 — 값을 찾고 있습니다.').waitFor();
      await section.getByText(QUESTION, { exact: true }).waitFor();
      assert.equal(await submit.getAttribute('aria-disabled'), 'true');
      await capture(page, section, 'inquiry-running');
      await section.getByRole('table').nth(1).waitFor();
      assert.equal(await section.getByRole('table').count(), 2);
      assert.equal(gateway.posts.length, 1);
      assert.deepEqual(gateway.posts[0].body, { question: QUESTION });
      assert.equal(new URL(page.url()).href, origin + '/');
      await capture(page, section, 'inquiry-answer');
      const stored = await page.evaluate(() =>
        JSON.stringify([{ ...localStorage }, { ...sessionStorage }, history.state]),
      );
      assert.ok(!stored.includes('합성 문장'));

      await section.getByRole('link', { name: '결과 화면 열기' }).click();
      await page.waitForURL(origin + '/assistant/sales-inquiries/' + ID);
      const main = page.getByRole('main');
      await main.getByRole('table').nth(1).waitFor();
      await main.getByText('질문 문장은 서버가 돌려주지 않아').waitFor();
      assert.equal(await main.getByText(QUESTION).count(), 0);
      await capture(page, main, 'inquiry-result-page');
      assertNoSentence(addresses);
    }),
  );

  await t.test('결과를 모르면 같은 키로 다시 확인하고, 꺼져 있으면 안내만 남긴다', () =>
    withPage('MANAGER', async (page, addresses) => {
      gateway.replies.push([502, 'GATEWAY_002'], [202, null], [503, 'OPERATIONS_ASSISTANT_502']);
      await page.goto(origin);
      const section = page.getByRole('region', { name: '매출을 문장으로 묻기', exact: true });
      const input = section.getByRole('textbox', { name: '매출 질문' });
      await input.fill(QUESTION);
      await input.press('Enter');
      const notice = section
        .getByRole('alert')
        .filter({ hasText: '질문이 접수됐는지 확인하지 못했습니다.' });
      await notice.waitFor();
      assert.equal(
        await page.evaluate(() => document.activeElement?.getAttribute('role')),
        'alert',
      );
      await delay(4_000);
      assert.equal(gateway.posts.length, 1);
      await capture(page, section, 'inquiry-unknown');
      await section.getByRole('button', { name: '접수 결과 다시 확인' }).click();
      await section.getByRole('table').first().waitFor();
      assert.equal(gateway.posts.length, 2);
      assert.deepEqual(gateway.posts[1], gateway.posts[0]);

      await input.fill(QUESTION);
      await section.getByRole('button', { name: '매출 물어보기' }).click();
      await section.getByText('지금은 매출을 문장으로 물을 수 없습니다.').waitFor();
      assert.equal(await section.getByRole('textbox').count(), 0);
      // 앞서 받은 답은 남는다
      assert.equal(await section.getByRole('table').count(), 2);
      await capture(page, section, 'inquiry-disabled');
      assertNoSentence(addresses);
    }),
  );

  await t.test('스크립트가 없을 때 폼을 보내도 문장이 주소에 남지 않는다', () =>
    withPage(
      'MANAGER',
      async (page, addresses) => {
        await page.goto(origin);
        // 스트리밍으로 늦게 온 구역은 스크립트가 없으면 숨은 채라 직접 보낸다.
        const submitted = page.waitForNavigation();
        await page.locator('form[aria-label="매출을 문장으로 묻기"]').evaluate((form, question) => {
          form.querySelector('input').value = question;
          form.requestSubmit();
        }, QUESTION);
        await submitted;
        assert.equal(new URL(page.url()).pathname, '/');
        assertNoSentence([...addresses, page.url()]);
        assert.equal(gateway.posts.length, 0);
      },
      { javaScriptEnabled: false },
    ),
  );

  await t.test('탐지 결과 설명은 목록 조건이 바뀌어도 남고, 꺼져 있어도 목록은 보인다', () =>
    withPage('MANAGER', async (page) => {
      await page.goto(origin + '/assistant/findings?type=OVERDUE_FULFILLMENT');
      const main = page.getByRole('main');
      const section = page.getByRole('region', { name: 'AI 설명', exact: true });
      const select = section.getByRole('combobox', { name: '설명할 종류' });
      assert.equal(await select.inputValue(), 'OVERDUE_FULFILLMENT');
      assert.equal(await select.locator('option[value="PAYMENT_FAILURE_SPIKE"]').count(), 0);
      await capture(page, section, 'explanation-form');
      await section.getByRole('button', { name: '설명 요청' }).dblclick();
      await section.getByText('확인 중 — 값을 찾고 있습니다.').waitFor();
      await section.getByText(explanation.sentences[0].text).waitFor();
      assert.equal(gateway.posts.length, 1);
      assert.deepEqual(await section.getByRole('listitem').allTextContents(), [
        ...explanation.sentences.map(({ text }) => text),
        ...explanation.notices,
      ]);
      await capture(page, section, 'explanation-result');

      await main.getByRole('link', { name: '다음' }).click();
      await page.waitForURL((url) => url.searchParams.get('page') === '1');
      await main.getByText('2 / 3').waitFor();
      await section.getByText(explanation.sentences[0].text).waitFor();
      assert.equal(gateway.reads.length, 2);

      gateway.replies.push([503, 'ASSISTANT_FINDING_502']);
      await section.getByRole('button', { name: '설명 요청' }).click();
      await section.getByText('지금은 AI 설명을 쓸 수 없습니다.').waitFor();
      await capture(page, section, 'explanation-disabled');
      await main.getByRole('table').waitFor();
      await main.getByRole('button', { name: '검색' }).click();
      await page.waitForURL((url) => !url.searchParams.has('page'));
      await main.getByRole('table').waitFor();
      if (process.env.CF_SHOTS_DIR) {
        await page.screenshot({ path: join(process.env.CF_SHOTS_DIR, 'findings-page-1280.png') });
      }
    }),
  );

  await t.test('STAFF 에게는 두 구역과 결과 화면을 보이지 않고 접수 · 조회도 하지 않는다', () =>
    withPage('STAFF', async (page) => {
      await page.goto(origin);
      await page.getByText('질문하려면 매출 리포트 조회 권한이 필요합니다.').waitFor();
      assert.equal(await page.getByText('매출을 문장으로 묻기').count(), 0);
      await page.goto(origin + '/assistant/findings');
      await page.getByRole('main').getByRole('table').waitFor();
      assert.equal(await page.getByText('AI 설명').count(), 0);
      await page.goto(origin + '/assistant/sales-inquiries/' + ID);
      await page.getByText('이 기능을 사용할 권한이 없습니다.').waitFor();
      assert.deepEqual([gateway.posts, gateway.reads], [[], []]);
    }),
  );
});
