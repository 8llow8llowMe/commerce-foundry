// frontend/ 에서 pnpm build 뒤 실행한다. 테스트 도구는 워크스페이스 밖에 설치한다.
// tools_dir=$(mktemp -d)
// npm install --prefix "$tools_dir" --no-save playwright-core@1.65.2
// NODE_PATH="$tools_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium node --test apps/storefront/src/components/support/support-widget-roundtrip.browser.mjs
// 포트 3419를 이미 사용 중이면 CF_SUPPORT_BROWSER_PORT 로 다른 로컬 포트를 지정한다.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp } from 'node:fs/promises';
import { createServer } from 'node:http';
import { createRequire } from 'node:module';
import { resolve } from 'node:path';
import { createInterface } from 'node:readline';
import { after, before, test } from 'node:test';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const loopback = '127.0.0.1';
const storefrontPort = Number(process.env.CF_SUPPORT_BROWSER_PORT ?? 3419);
assert.ok(
  Number.isInteger(storefrontPort) && storefrontPort > 0 && storefrontPort <= 65535,
  'CF_SUPPORT_BROWSER_PORT 는 1–65535 사이의 정수여야 합니다.',
);
const storefrontOrigin = 'http://localhost:' + storefrontPort;
const conversations = '/api/v1/support/conversations';
const detail = conversations + '/301';
const messages = detail + '/messages';
const nextDetail = conversations + '/302';
const faqAnswerId = '402';
const memberToken = 'fixture-member';
const cases = {
  ko: {
    path: '/customer-care',
    guide: '합성 배송 안내',
    entry: '상담으로 문의하기',
    dialog: '고객 상담',
    topic: '사이즈',
    input: '메시지',
    draft: '상품 사이즈를 문의하고 싶어요.',
    send: '보내기',
    error: '요청을 완료하지 못했습니다. 잠시 후 다시 시도해 주세요.',
    receipt: '메시지가 접수되었습니다.',
    refresh: '대화 새로고침',
    history: '상담 대화',
    customer: '나',
    agent: '상담원',
    reply: '합성 사이즈 답변입니다.',
    followup: '추가 합성 답변입니다.',
    ai: '자동 답변',
    faq: '합성 자동 답변입니다.',
    resolve: '해결됐어요(상담 종료)',
    ended: '상담이 종료되었습니다.',
    notResolved: '새 내용이 있어 상담을 종료하지 않았습니다.',
    startNew: '새 상담 시작',
    empty: '아직 대화가 없습니다.',
  },
  en: {
    path: '/en/customer-care',
    guide: 'Synthetic delivery guide',
    entry: 'Open customer support',
    dialog: 'Customer support',
    topic: 'Sizing',
    input: 'Message',
    draft: 'I have a question about product sizing.',
    send: 'Send',
    error: 'The request could not be completed. Try again shortly.',
    receipt: 'Your message was received.',
    refresh: 'Refresh conversation',
    history: 'Support conversation',
    customer: 'You',
    agent: 'Support agent',
    reply: 'Synthetic sizing reply.',
    followup: 'Synthetic follow-up reply.',
    ai: 'Automated reply',
    faq: 'Synthetic automated reply.',
    resolve: 'This solved it (end conversation)',
    ended: 'This conversation has ended.',
    notResolved: 'There is something new, so your conversation was not ended.',
    startNew: 'Start a new conversation',
    empty: 'No messages yet.',
  },
};
const profile = {
  storeName: 'Synthetic store',
  companyName: 'Synthetic company',
  representativeName: 'Synthetic',
  countryCode: 'KR',
  businessRegistrationNumber: '000-00-00000',
  address: 'Synthetic address',
  customerServiceEmail: 'support@example.test',
};

function respond(res, dataBody, status = 200, resultCode = undefined) {
  res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  res.end(JSON.stringify({ dataHeader: { success: status < 400, resultCode }, dataBody }));
}

async function readBody(req) {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  return JSON.parse(Buffer.concat(chunks));
}

let scenario;
const gateway = createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://' + loopback);
    if (url.pathname === '/api/v1/store/profile') return respond(res, profile);
    if (url.pathname === '/api/v1/store/customer-care-guides') {
      const locale = url.searchParams.get('locale');
      return respond(res, {
        locale,
        publishedAt: '2026-12-01T00:00:00Z',
        deliveryPeriodText: cases[locale].guide,
        exchangeReturnText: null,
      });
    }
    if (!url.pathname.startsWith(conversations)) return respond(res, null, 404);

    assert.equal(req.headers.authorization, 'Bearer ' + memberToken);
    const { conversation } = scenario;
    switch (req.method + ' ' + url.pathname) {
      case 'POST ' + conversations:
        scenario.opens.push((await readBody(req)).locale);
        if (conversation.status === 'RESOLVED') {
          scenario.conversation = { id: '302', status: 'AI_ACTIVE' };
        }
        return respond(res, scenario.conversation);
      case 'GET ' + nextDetail + '/messages':
        return respond(res, { messages: [], hasNext: false, nextCursor: 0, lastSeq: 0 });
      case 'POST ' + detail + '/resolve':
        assert.equal(req.headers['idempotency-key'], undefined);
        scenario.resolutions.push(await readBody(req));
        if (scenario.rejectFirstResolution && scenario.resolutions.length === 1) {
          return respond(res, null, 409, 'SUPPORT_025');
        }
        scenario.conversation = { ...conversation, status: 'RESOLVED' };
        return respond(res, scenario.conversation);
      case 'GET ' + detail:
        return respond(res, conversation);
      case 'POST ' + messages: {
        const body = await readBody(req);
        const key = req.headers['idempotency-key'];
        scenario.writes.push({ body, key });
        assert.match(key ?? '', /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/);
        const accepted = scenario.accepted.get(key);
        if (accepted) {
          assert.deepEqual(body, accepted.body);
          return respond(res, accepted.customer);
        }

        const seq = scenario.history.length + 1;
        const customer = { seq, authorType: 'CUSTOMER', content: body.content };
        scenario.accepted.set(key, { body, customer });
        if (scenario.faq) {
          // 자동 답변은 이 응답과 이력 조회에 같은 아이디 · 순번으로 나간다.
          const answerId = String(Number(faqAnswerId) + scenario.writes.length - 1);
          scenario.history.push(customer, {
            id: answerId,
            seq: seq + 1,
            authorType: 'AI',
            content: scenario.faq,
          });
          return respond(res, {
            ...customer,
            faqAnswer: {
              id: answerId,
              seq: seq + 1,
              sourceCustomerMessageId: '401',
              content: scenario.faq,
              documentId: '31',
              revisionNumber: 1,
            },
          });
        }
        scenario.history.push(customer, {
          seq: seq + 1,
          authorType: 'AGENT',
          content: scenario.reply,
        });
        // 첫 응답을 잃어도 Gateway에서 이미 접수한 이력과 멱등 키는 남는다.
        if (scenario.loseFirstResponse && scenario.writes.length === 1) {
          return respond(res, null, 503);
        }
        return respond(res, customer);
      }
      case 'GET ' + messages: {
        const cursor = Number(url.searchParams.get('cursor') ?? -1);
        scenario.cursors.push(cursor);
        const page = scenario.history.filter(({ seq }) => seq > cursor);
        return respond(res, {
          messages: page,
          hasNext: false,
          nextCursor: page.at(-1)?.seq ?? cursor,
          lastSeq: scenario.history.at(-1)?.seq ?? 0,
        });
      }
      default:
        return respond(res, null, 404);
    }
  } catch (error) {
    console.error('합성 게이트웨이:', error);
    respond(res, null, 500);
  }
});

let storefront;
let browser;
before(async () => {
  gateway.listen(0, loopback);
  await once(gateway, 'listening');
  const app = resolve(import.meta.dirname, '../../..');
  const standalone = resolve(app, '.next/standalone/apps/storefront');
  await cp(resolve(app, '.next/static'), resolve(standalone, '.next/static'), { recursive: true });
  storefront = spawn(process.execPath, ['server.js'], {
    cwd: standalone,
    env: {
      ...process.env,
      HOSTNAME: 'localhost',
      PORT: String(storefrontPort),
      GATEWAY_URL: 'http://' + loopback + ':' + gateway.address().port,
      STOREFRONT_SUPPORT_WIDGET_ENABLED: 'true',
      STOREFRONT_SUPPORT_REALTIME_ENABLED: 'false',
      VISIT_ANALYTICS_ENABLED: 'false',
      LOCALE_HOSTS: '',
      NEXT_TELEMETRY_DISABLED: '1',
    },
    stdio: ['ignore', 'pipe', 'inherit'],
  });
  const output = createInterface({ input: storefront.stdout });
  await new Promise((accept, reject) => {
    const timeout = setTimeout(() => reject(new Error('Next 서버 시작 시간 초과')), 30_000);
    const ready = (error) => {
      clearTimeout(timeout);
      if (error) reject(error);
      else accept();
    };
    storefront.once('error', ready);
    storefront.once('exit', (code) => ready(new Error('Next 서버 종료: ' + code)));
    output.on('line', (line) => {
      if (/Ready in/.test(line)) ready();
    });
  });
  browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
  });
});

after(async () => {
  await browser?.close();
  if (storefront && storefront.exitCode === null && storefront.signalCode === null) {
    const stopped = once(storefront, 'exit');
    storefront.kill();
    await stopped;
  }
  if (gateway.listening) await new Promise((done) => gateway.close(done));
});

const contextOptions = { viewport: { width: 390, height: 844 }, serviceWorkers: 'block' };

async function newMemberPage(context) {
  await context.route('**/*', (route) =>
    new URL(route.request().url()).origin === storefrontOrigin ? route.continue() : route.abort(),
  );
  await context.addCookies([
    {
      url: storefrontOrigin,
      name: 'cf_at',
      value: memberToken,
      httpOnly: true,
      sameSite: 'Lax',
    },
  ]);
  const page = await context.newPage();
  page.setDefaultTimeout(15_000);
  return page;
}

function testRoundtrip(locale, labels, loseFirstResponse) {
  const title = loseFirstResponse
    ? '회원 문의 접수 후 503을 같은 본문과 키로 재시도해 한 건만 복원한다'
    : '회원 위젯 문의 접수·복원';
  test(locale + ' ' + title, { timeout: 60_000 }, async () => {
    scenario = {
      conversation: { id: '301', status: 'HUMAN_ACTIVE' },
      reply: labels.reply,
      loseFirstResponse,
      accepted: new Map(),
      opens: [],
      writes: [],
      history: [],
      cursors: [],
    };
    const context = await browser.newContext(contextOptions);
    try {
      const page = await newMemberPage(context);
      if (loseFirstResponse) await page.clock.install();
      const browserWrites = [];
      page.on('request', (req) => {
        if (req.method() === 'POST' && new URL(req.url()).pathname === messages) {
          browserWrites.push(req.url());
        }
      });
      const dialog = page.getByRole('dialog', { name: labels.dialog, exact: true });
      const input = dialog.getByRole('textbox', { name: labels.input, exact: true });
      const send = dialog.getByRole('button', { name: labels.send, exact: true });
      const alert = dialog.getByRole('alert');
      const receipt = dialog.getByText(labels.receipt, { exact: true });
      const refresh = dialog.getByRole('button', { name: labels.refresh, exact: true });
      const list = dialog.getByRole('list', { name: labels.history, exact: true });
      const sendMessage = async () => {
        const response = page.waitForResponse(
          (res) => res.request().method() === 'POST' && res.url() === storefrontOrigin + messages,
        );
        await send.click();
        return response;
      };
      const openWidget = async () => {
        assert.equal(await page.locator('html').getAttribute('lang'), locale);
        await page.getByText(labels.guide, { exact: true }).waitFor();
        await page.getByRole('button', { name: labels.entry, exact: true }).click();
        await input.waitFor();
      };
      const refreshHistory = async (cursor) => {
        const response = page.waitForResponse(
          (res) =>
            res.request().method() === 'GET' &&
            res.url() === storefrontOrigin + messages + '?cursor=' + cursor,
        );
        await refresh.click();
        assert.equal((await response).status(), 200);
        await refresh.and(dialog.locator('button:enabled')).waitFor();
      };
      const assertHistory = async (...replies) => {
        const rows = list.getByRole('listitem');
        const contents = [labels.draft, ...replies];
        for (const [index, content] of contents.entries()) {
          const row = rows.nth(index);
          await row.getByText(content, { exact: true }).waitFor();
          await row
            .getByText(index === 0 ? labels.customer : labels.agent, { exact: true })
            .waitFor();
        }
        assert.equal(await rows.count(), contents.length);
      };

      assert.equal((await page.goto(storefrontOrigin + labels.path)).status(), 200);
      await openWidget();
      await dialog.getByRole('button', { name: labels.topic, exact: true }).click();
      assert.equal(await input.inputValue(), labels.draft);
      await refreshHistory(0);
      assert.equal(await input.inputValue(), labels.draft);
      assert.deepEqual(browserWrites, []);
      assert.deepEqual(scenario.writes, []);

      let storedAfterFailure;
      if (loseFirstResponse) {
        const failure = await sendMessage();
        assert.equal(failure.status(), 503);
        await alert.getByText(labels.error, { exact: true }).waitFor();
        await send.and(dialog.locator('button:enabled')).waitFor();
        await page.clock.runFor(30_000);
        assert.deepEqual(browserWrites, [storefrontOrigin + messages]);
        assert.equal(scenario.writes.length, 1);
        assert.equal(scenario.accepted.size, 1);
        const [customer] = scenario.history.filter(({ authorType }) => authorType === 'CUSTOMER');
        assert.deepEqual(customer, { seq: 1, authorType: 'CUSTOMER', content: labels.draft });
        storedAfterFailure = customer;
        assert.equal(await input.inputValue(), labels.draft);
        assert.equal(await receipt.count(), 0);
        assert.equal(await list.getByRole('listitem').count(), 0);
      }

      const success = await sendMessage();
      assert.equal(success.status(), 200);
      const { dataBody } = await success.json();
      if (loseFirstResponse) assert.deepEqual(dataBody, storedAfterFailure);
      await receipt.waitFor();
      await alert.waitFor({ state: 'hidden' });
      await assertHistory(labels.reply);
      assert.equal(await input.inputValue(), '');
      scenario.history.push({ seq: 3, authorType: 'AGENT', content: labels.followup });
      await refreshHistory(2);
      await assertHistory(labels.reply, labels.followup);

      assert.equal((await page.reload()).status(), 200);
      await openWidget();
      await assertHistory(labels.reply, labels.followup);
      assert.equal(await input.inputValue(), '');
      const expectedWrites = loseFirstResponse ? 2 : 1;
      assert.deepEqual(browserWrites, Array(expectedWrites).fill(storefrontOrigin + messages));
      assert.equal(scenario.writes.length, expectedWrites);
      const [first, second] = scenario.writes;
      assert.deepEqual(first.body, { content: labels.draft, includeFaqAnswer: true });
      if (loseFirstResponse) assert.deepEqual(second, first);
      assert.equal(scenario.accepted.size, 1);
      assert.deepEqual(
        scenario.history.filter(({ authorType }) => authorType === 'CUSTOMER'),
        [dataBody],
      );
      assert.deepEqual(scenario.opens, [locale.toUpperCase(), locale.toUpperCase()]);
      assert.deepEqual(scenario.cursors, [0, 0, 0, 2, 0]);
    } finally {
      await context.close();
    }
  });
}

function testRejectedResolution(locale, labels) {
  const title = ' 해결 확인이 거절되면 이유를 알리고 새 답변 뒤에 다시 확인한다';
  test(locale + title, { timeout: 60_000 }, async () => {
    scenario = {
      conversation: { id: '301', status: 'AI_ACTIVE' },
      faq: labels.faq,
      rejectFirstResolution: true,
      accepted: new Map(),
      opens: [],
      writes: [],
      resolutions: [],
      history: [],
      cursors: [],
    };
    const context = await browser.newContext(contextOptions);
    try {
      const page = await newMemberPage(context);
      const dialog = page.getByRole('dialog', { name: labels.dialog, exact: true });
      const action = (name) => dialog.getByRole('button', { name, exact: true });
      const input = dialog.getByRole('textbox', { name: labels.input, exact: true });
      const notice = dialog.getByRole('status').getByText(labels.notResolved, { exact: true });
      const rows = dialog
        .getByRole('list', { name: labels.history, exact: true })
        .getByRole('listitem');

      assert.equal((await page.goto(storefrontOrigin + labels.path)).status(), 200);
      await page.getByRole('button', { name: labels.entry, exact: true }).click();
      await action(labels.topic).click();
      await action(labels.send).click();
      await action(labels.resolve).click();

      await notice.waitFor();
      assert.equal(await dialog.getByText(labels.ended, { exact: true }).count(), 0);
      assert.equal(await dialog.getByRole('alert').count(), 0);
      assert.equal(await action(labels.resolve).count(), 0);
      assert.equal(await rows.count(), 2);
      assert.ok(await dialog.evaluate((node) => node.scrollWidth <= node.clientWidth));

      await input.fill(labels.draft);
      await action(labels.send).click();
      await action(labels.resolve).waitFor();
      assert.equal(await notice.count(), 0);
      assert.equal(await rows.count(), 4);
      await action(labels.resolve).click();
      await dialog.getByText(labels.ended, { exact: true }).waitFor();
      assert.deepEqual(scenario.resolutions, [
        { answerMessageId: faqAnswerId },
        { answerMessageId: String(Number(faqAnswerId) + 1) },
      ]);
    } finally {
      await context.close();
    }
  });
}

function testResolution(locale, labels) {
  test(locale + ' 자동 답변으로 해결을 확인하고 새 상담을 연다', { timeout: 60_000 }, async () => {
    scenario = {
      conversation: { id: '301', status: 'AI_ACTIVE' },
      faq: labels.faq,
      accepted: new Map(),
      opens: [],
      writes: [],
      resolutions: [],
      history: [],
      cursors: [],
    };
    const context = await browser.newContext(contextOptions);
    try {
      const page = await newMemberPage(context);
      const dialog = page.getByRole('dialog', { name: labels.dialog, exact: true });
      const action = (name) => dialog.getByRole('button', { name, exact: true });
      const rows = dialog
        .getByRole('list', { name: labels.history, exact: true })
        .getByRole('listitem');
      const assertAnswered = async () => {
        await rows.nth(1).getByText(labels.faq, { exact: true }).waitFor();
        await rows.nth(1).getByText(labels.ai, { exact: true }).waitFor();
        await rows.nth(0).getByText(labels.draft, { exact: true }).waitFor();
        assert.equal(await rows.count(), 2);
      };

      assert.equal((await page.goto(storefrontOrigin + labels.path)).status(), 200);
      await page.getByRole('button', { name: labels.entry, exact: true }).click();
      await action(labels.topic).click();
      assert.equal(await action(labels.resolve).count(), 0);
      await action(labels.send).click();
      await assertAnswered();

      const refresh = page.waitForResponse(
        (res) => res.url() === storefrontOrigin + messages + '?cursor=2',
      );
      await action(labels.refresh).click();
      assert.equal((await refresh).status(), 200);
      await assertAnswered();

      // 페이지를 새로 불러와도 같은 답변을 이력에서 복원하고 해결을 확인할 수 있다.
      assert.equal((await page.reload()).status(), 200);
      await page.getByRole('button', { name: labels.entry, exact: true }).click();
      await assertAnswered();

      await action(labels.resolve).click();
      await dialog.getByText(labels.ended, { exact: true }).waitFor();
      assert.equal(await action(labels.resolve).count(), 0);
      assert.equal(await dialog.getByRole('textbox').count(), 0);
      await assertAnswered();

      await action(labels.startNew).click();
      await dialog.getByText(labels.empty, { exact: true }).waitFor();
      await dialog.getByRole('textbox', { name: labels.input, exact: true }).waitFor();
      assert.equal(await rows.count(), 0);
      assert.deepEqual(
        scenario.writes.map(({ body }) => body),
        [{ content: labels.draft, includeFaqAnswer: true }],
      );
      assert.deepEqual(scenario.resolutions, [{ answerMessageId: faqAnswerId }]);
      assert.deepEqual(scenario.opens, Array(3).fill(locale.toUpperCase()));
    } finally {
      await context.close();
    }
  });
}

for (const [locale, labels] of Object.entries(cases)) {
  testResolution(locale, labels);
  testRejectedResolution(locale, labels);
  testRoundtrip(locale, labels, false);
  testRoundtrip(locale, labels, true);
}
