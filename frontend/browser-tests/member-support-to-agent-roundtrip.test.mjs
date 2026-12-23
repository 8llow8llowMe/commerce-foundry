// Build both apps from frontend/ with an isolated GATEWAY_URL first, then run with
// NODE_PATH pointing to Playwright Core and ws, and CHROMIUM_PATH to local Chromium.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { cp, mkdtemp, rm } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { createServer } from 'node:net';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { test } from 'node:test';
import { setTimeout as delay } from 'node:timers/promises';
import {
  ASSIGN_PATH,
  CONVERSATION_ID,
  FIRST_OPERATOR,
  HANDOFF_PATH,
  HOST,
  MEMBER_API,
  MEMBER_ID,
  MEMBER_MESSAGES,
  MEMBER_TOKEN,
  MESSAGES_PATH,
  OPERATOR_HEADER,
  REPLY_KEY,
  STREAM_PATH,
  listen,
  operatorCookie,
  startMemberSupportFixture,
} from './fixtures/member-support-gateway.mjs';

const { chromium } = createRequire(import.meta.url)('playwright-core');
const inquiry = 'Synthetic inquiry about sizing.';
const reply = 'Synthetic reply written by the support agent.';
const button = (scope, name) => scope.getByRole('button', { name, exact: true });
const exact = (scope, value) => scope.getByText(value, { exact: true });

async function within(promise, label, timeout = 15_000) {
  const timer = new AbortController();
  try {
    return await Promise.race([
      promise,
      delay(timeout, undefined, { signal: timer.signal }).then(() => assert.fail(label)),
    ]);
  } finally {
    timer.abort();
  }
}

async function startNext(t, app, gatewayOrigin) {
  const runtime = await mkdtemp(join(tmpdir(), 'cf-support-roundtrip-' + app + '-'));
  let child;
  let closed;
  t.after(async () => {
    try {
      if (child?.exitCode === null && child.signalCode === null) child.kill('SIGKILL');
      await closed;
    } finally {
      await rm(runtime, { recursive: true, force: true, maxRetries: 3 });
    }
  });
  const next = join(import.meta.dirname, '../apps', app, '.next');
  const cwd = join(runtime, 'apps', app);
  await cp(join(next, 'standalone'), runtime, {
    recursive: true,
    verbatimSymlinks: true,
    filter: (source) => !/^\.env(?:\.|$)/.test(basename(source)),
  });
  await cp(join(next, 'static'), join(cwd, '.next/static'), { recursive: true });

  // Next standalone treats PORT=0 as the default port.
  const probe = createServer();
  const origin = await listen(probe);
  await new Promise((resolve) => probe.close(resolve));
  child = spawn(process.execPath, ['server.js'], {
    cwd,
    env: {
      PATH: process.env.PATH,
      NODE_OPTIONS: '--dns-result-order=ipv4first',
      NEXT_TELEMETRY_DISABLED: '1',
      GATEWAY_URL: gatewayOrigin,
      HOSTNAME: HOST,
      PORT: new URL(origin).port,
      LOCALE_HOSTS: '',
      STOREFRONT_SUPPORT_WIDGET_ENABLED: 'true',
      STOREFRONT_SUPPORT_REALTIME_ENABLED: 'true',
      VISIT_ANALYTICS_ENABLED: 'false',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  closed = once(child, 'close');
  // Spawn failures also reject events.once when the child never reaches readiness.
  void closed.catch(() => {});
  const ready = Promise.withResolvers();
  let logs = '';
  const append = (chunk) => {
    logs = (logs + chunk).slice(-8000);
    if (logs.includes('Ready in')) ready.resolve();
  };
  child.stdout.on('data', append);
  child.stderr.on('data', append);
  child.once('error', ready.reject);
  child.once('exit', (code, signal) =>
    ready.reject(new Error(app + ' closed: ' + (signal ?? code) + '\n' + logs)),
  );
  await within(ready.promise, app + ' did not start:\n' + logs, 30_000);
  return { origin, logs: () => logs };
}

async function openPage(t, origin, cookie, realtime = false) {
  // Independent Chromium processes keep each page focused while the other user acts.
  const browser = await chromium.launch({
    executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    args: ['--no-proxy-server', '--host-resolver-rules=MAP * ~NOTFOUND, EXCLUDE localhost'],
  });
  t.after(() => browser.close());
  const context = await browser.newContext({ serviceWorkers: 'block' });
  await context.route('**/*', (route) =>
    new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
  );
  await context.routeWebSocket('**/*', (route) => {
    const url = new URL(route.url());
    if (realtime && url.host === new URL(origin).host && url.pathname === STREAM_PATH) {
      route.connectToServer();
    } else {
      route.close();
    }
  });
  await context.addCookies([cookie]);
  const page = await context.newPage();
  page.setDefaultTimeout(12_000);
  await page.bringToFront();
  return page;
}

function waitForApi(page, path, method, cursor) {
  const origin = new URL(page.url()).origin;
  const response = page.waitForResponse((result) => {
    const url = new URL(result.url());
    return (
      url.origin === origin &&
      url.pathname === path &&
      result.request().method() === method &&
      (cursor === undefined || url.searchParams.get('cursor') === String(cursor))
    );
  });
  void response.catch(() => {});
  return response;
}

async function post(page, path, action) {
  const [response] = await Promise.all([waitForApi(page, path, 'POST'), action()]);
  assert.equal(response.status(), 200, path);
  return response;
}

test(
  'member inquiry returns as the assigned agent reply after reconnecting',
  { timeout: 120_000 },
  async (t) => {
    const gateway = await startMemberSupportFixture();
    t.after(() => gateway.close());
    const [storefront, admin] = await Promise.all([
      startNext(t, 'storefront', gateway.origin),
      startNext(t, 'admin', gateway.origin),
    ]);
    const front = await gateway.memberOrigin(storefront.origin);

    try {
      const customer = await openPage(
        t,
        front,
        {
          url: front,
          name: 'cf_at',
          value: MEMBER_TOKEN,
          httpOnly: true,
          sameSite: 'Lax',
        },
        true,
      );
      const operator = await openPage(
        t,
        admin.origin,
        operatorCookie(admin.origin, FIRST_OPERATOR),
      );
      assert.equal((await customer.goto(front + '/en/customer-care')).status(), 200);
      const dialog = customer.getByRole('dialog', { name: 'Customer support', exact: true });
      const rows = dialog.getByRole('list', { name: 'Support conversation' }).getByRole('listitem');
      const connected = exact(dialog, 'A support agent has joined.');
      const opening = await post(customer, MEMBER_API, () =>
        button(customer, 'Open customer support').click(),
      );
      assert.deepEqual((await opening.json()).dataBody, {
        id: CONVERSATION_ID,
        locale: 'EN',
        channel: 'WEB',
        status: 'AI_ACTIVE',
        lastSeq: 0,
      });
      await exact(dialog, 'No messages yet.').waitFor();
      await exact(dialog, 'Connecting to live updates.').waitFor({ state: 'hidden' });

      await dialog.getByRole('textbox', { name: 'Message', exact: true }).fill(inquiry);
      const sent = await post(customer, MEMBER_MESSAGES, () => button(dialog, 'Send').click());
      assert.equal((await sent.json()).dataBody.seq, 1);
      const customerKey = await sent.request().headerValue('idempotency-key');
      assert.match(customerKey, REPLY_KEY);
      await exact(dialog, 'Your message was received.').waitFor();
      await exact(rows.nth(0), inquiry).waitFor();
      const handoff = await post(customer, HANDOFF_PATH, () =>
        button(dialog, 'Request an agent').click(),
      );
      assert.deepEqual((await handoff.json()).dataBody, {
        id: CONVERSATION_ID,
        locale: 'EN',
        channel: 'WEB',
        status: 'WAITING_AGENT',
        lastSeq: 1,
      });
      await exact(dialog, 'Waiting for a support agent.').waitFor();

      assert.equal((await operator.goto(admin.origin + '/support/conversations')).status(), 200);
      await operator.getByRole('heading', { name: '상담 인박스', exact: true }).waitFor();
      const listing = operator.getByRole('link', { name: '#' + CONVERSATION_ID, exact: true });
      assert.equal(await listing.getAttribute('href'), '/support/conversations/' + CONVERSATION_ID);
      await listing.click();
      await operator
        .getByRole('heading', { name: '상담 상세 #' + CONVERSATION_ID, exact: true })
        .waitFor();
      const overview = operator.getByRole('region', { name: '상담 정보' });
      const adminHistory = operator.getByRole('region', { name: '대화 이력' });
      const actions = operator.getByRole('region', { name: '상담 처리' });
      await exact(overview, '고객 요청').waitFor();
      const requester = exact(overview, '이관 요청 주체').locator('xpath=following-sibling::dd[1]');
      assert.equal(await requester.textContent(), '회원 고객');
      await exact(adminHistory, inquiry).waitFor();
      const accepted = await post(operator, ASSIGN_PATH, () =>
        button(operator, '내가 수락하기').click(),
      );
      assert.equal(await accepted.request().headerValue(OPERATOR_HEADER), FIRST_OPERATOR);
      const detail = (await accepted.json()).dataBody;
      assert.equal(detail.conversation.id, CONVERSATION_ID);
      assert.equal(detail.conversation.assigneeMemberId, FIRST_OPERATOR);
      assert.equal(detail.conversation.status.code, 'HUMAN_ACTIVE');
      assert.equal(detail.conversation.messageCount, 1);
      const assignment = detail.events.at(-1);
      assert.deepEqual(
        [
          assignment.kind.code,
          assignment.fromStatus.code,
          assignment.toStatus.code,
          assignment.actorType.code,
          assignment.actorMemberId,
          assignment.assigneeMemberId,
        ],
        ['ASSIGNED', 'WAITING_AGENT', 'HUMAN_ACTIVE', 'ADMIN', FIRST_OPERATOR, FIRST_OPERATOR],
      );
      await exact(overview, '내 담당').waitFor();
      await connected.waitFor();

      const interrupted = await within(gateway.interrupt(), 'The original socket did not close');
      await within(interrupted.ticketRequested, 'No fresh reconnect ticket was requested');
      await actions.getByRole('textbox', { name: '답장 내용' }).fill(reply);
      const answered = await post(operator, MESSAGES_PATH, () =>
        button(actions, '답장 보내기').click(),
      );
      assert.equal(await answered.request().headerValue(OPERATOR_HEADER), FIRST_OPERATOR);
      const answer = (await answered.json()).dataBody;
      assert.equal(answer.seq, 2);
      assert.equal(answer.authorType.code, 'AGENT');
      assert.equal(answer.content, reply);
      const agentKey = await answered.request().headerValue('idempotency-key');
      assert.match(agentKey, REPLY_KEY);
      assert.notEqual(agentKey, customerKey);
      await exact(actions, '답장을 보냈습니다.').waitFor();
      await exact(adminHistory, reply).waitFor();
      assert.equal(await exact(dialog, reply).count(), 0);

      const recovered = waitForApi(customer, MEMBER_MESSAGES, 'GET', 1);
      interrupted.releaseTicket();
      await within(
        interrupted.historyRequested,
        'The new socket did not trigger a cursor-1 REST read',
      );
      assert.equal(
        await exact(dialog, reply).count(),
        0,
        'The socket snapshot alone cannot render the reply',
      );
      interrupted.releaseHistory();
      const read = await recovered;
      assert.equal(read.status(), 200);
      const received = (await read.json()).dataBody;
      assert.deepEqual(received, {
        messages: [gateway.history[1]],
        hasNext: false,
        nextCursor: 2,
        lastSeq: 2,
      });

      await exact(dialog, 'A new reply from support is available.').waitFor();
      await exact(rows.nth(0), 'You').waitFor();
      await exact(rows.nth(0), inquiry).waitFor();
      await exact(rows.nth(1), 'Support agent').waitFor();
      await exact(rows.nth(1), reply).waitFor();
      assert.equal(await rows.count(), 2);
      assert.deepEqual(gateway.subscriptions, [
        { ticketNumber: 1, afterSeq: 0 },
        { ticketNumber: 2, afterSeq: 1 },
      ]);
      assert.deepEqual(gateway.writes, [
        { actor: MEMBER_ID, pathname: MEMBER_API, body: { locale: 'EN' }, key: null },
        {
          actor: MEMBER_ID,
          pathname: MEMBER_MESSAGES,
          body: { content: inquiry, includeFaqAnswer: true },
          key: customerKey,
        },
        { actor: MEMBER_ID, pathname: HANDOFF_PATH, body: null, key: null },
        { actor: FIRST_OPERATOR, pathname: ASSIGN_PATH, body: null, key: null },
        { actor: FIRST_OPERATOR, pathname: MESSAGES_PATH, body: { content: reply }, key: agentKey },
      ]);
      assert.equal(gateway.errors.length, 0);
    } catch (error) {
      t.diagnostic(storefront.logs() + '\n' + admin.logs());
      if (gateway.errors.length)
        throw new AggregateError([error, ...gateway.errors], 'Roundtrip fixture failed');
      throw error;
    }
  },
);

test(
  '회원 문의 접수 응답 유실·재연결·언어 전환에서 단일 이력을 유지한다',
  { timeout: 120_000 },
  async (t) => {
    const gateway = await startMemberSupportFixture();
    t.after(() => gateway.close());
    const storefront = await startNext(t, 'storefront', gateway.origin);
    const front = await gateway.memberOrigin(storefront.origin);

    try {
      const page = await openPage(
        t,
        front,
        {
          url: front,
          name: 'cf_at',
          value: MEMBER_TOKEN,
          httpOnly: true,
          sameSite: 'Lax',
        },
        true,
      );
      const supportPosts = [];
      page.on('request', (request) => {
        const url = new URL(request.url());
        if (
          url.origin === front &&
          url.pathname.startsWith(MEMBER_API) &&
          request.method() === 'POST'
        ) {
          supportPosts.push(url.pathname);
        }
      });

      assert.equal((await page.goto(front + '/en/customer-care')).status(), 200);
      const dialog = page.getByRole('dialog', { name: 'Customer support', exact: true });
      const input = dialog.getByRole('textbox', { name: 'Message', exact: true });
      const send = button(dialog, 'Send');
      const empty = exact(dialog, 'No messages yet.');
      const receipt = exact(dialog, 'Your message was received.');
      const reconnecting = exact(dialog, 'Connecting to live updates.');
      const rows = dialog.getByRole('list', { name: 'Support conversation' }).getByRole('listitem');
      await post(page, MEMBER_API, () => button(page, 'Open customer support').click());
      await empty.waitFor();
      await reconnecting.waitFor({ state: 'hidden' });

      const lost = gateway.loseNextMemberReceipt();
      await input.fill(inquiry);
      const failed = waitForApi(page, MEMBER_MESSAGES, 'POST');
      await send.click();
      await within(lost.stored, 'The first customer message did not reach the gateway');
      assert.equal(await send.isDisabled(), true);
      assert.equal(await empty.isVisible(), true);
      assert.equal(await receipt.count(), 0);
      assert.equal(await input.inputValue(), inquiry);
      lost.disconnect();
      const failedResponse = await failed;
      assert.equal(failedResponse.status(), 503);
      assert.equal((await failedResponse.json()).dataHeader.resultCode, 'BFF_002');
      await exact(
        dialog.getByRole('alert'),
        'The request could not be completed. Try again shortly.',
      ).waitFor();
      assert.equal(await input.inputValue(), inquiry);
      assert.equal(await rows.count(), 0);
      assert.equal(await receipt.count(), 0);
      const key = await failedResponse.request().headerValue('idempotency-key');
      assert.match(key, REPLY_KEY);
      assert.deepEqual(
        gateway.history.map(({ seq, authorType, content }) => [seq, authorType, content]),
        [[1, 'CUSTOMER', inquiry]],
      );

      const interrupted = await within(gateway.interrupt(0), 'The original socket did not close');
      await within(interrupted.ticketRequested, 'No fresh reconnect ticket was requested');
      const restored = waitForApi(page, MEMBER_MESSAGES, 'GET', 0);
      interrupted.releaseTicket();
      await within(interrupted.historyRequested, 'No authenticated cursor-0 history request');
      await reconnecting.waitFor();
      assert.deepEqual(gateway.subscriptions, [
        { ticketNumber: 1, afterSeq: 0 },
        { ticketNumber: 2, afterSeq: 0 },
      ]);
      assert.equal(await rows.count(), 0);
      assert.equal(await receipt.count(), 0);
      assert.equal(await input.inputValue(), inquiry);
      assert.equal(supportPosts.filter((path) => path === MEMBER_MESSAGES).length, 1);

      // 재접속 REST는 아직 보류되어 있다. 사용자가 보낸 재시도의 저장 응답으로 먼저 표시한다.
      const replayed = await post(page, MEMBER_MESSAGES, () => send.press('Enter'));
      assert.equal(await replayed.request().headerValue('idempotency-key'), key);
      assert.equal(replayed.request().postData(), failedResponse.request().postData());
      assert.deepEqual((await replayed.json()).dataBody, gateway.history[0]);
      await receipt.waitFor();
      await exact(rows.nth(0), inquiry).waitFor();
      assert.equal(await input.inputValue(), '');
      assert.equal(await rows.count(), 1);

      const subsequentRead = waitForApi(page, MEMBER_MESSAGES, 'GET', 1);
      interrupted.releaseHistory();
      const restoredResponse = await restored;
      assert.equal(restoredResponse.status(), 200);
      assert.deepEqual((await restoredResponse.json()).dataBody, {
        messages: gateway.history,
        hasNext: false,
        nextCursor: 1,
        lastSeq: 1,
      });
      const cursorOneResponse = await subsequentRead;
      assert.equal(cursorOneResponse.status(), 200);
      assert.deepEqual((await cursorOneResponse.json()).dataBody, {
        messages: [],
        hasNext: false,
        nextCursor: 1,
        lastSeq: 1,
      });
      await reconnecting.waitFor({ state: 'hidden' });
      assert.equal(await rows.count(), 1);
      assert.equal(await receipt.isVisible(), true);

      await button(dialog, 'Close').click();
      await button(page, 'Open menu').click();
      const callsBeforeSwitch = [...supportPosts];
      await Promise.all([
        page.waitForURL(front + '/customer-care'),
        page
          .getByRole('navigation', { name: 'Language', exact: true })
          .getByRole('link', { name: '한국어', exact: true })
          .click(),
      ]);
      const openKorean = button(page, '상담으로 문의하기');
      await openKorean.waitFor();
      assert.equal(await page.locator('html').getAttribute('lang'), 'ko');
      const korean = page.getByRole('dialog', { name: '고객 상담', exact: true });
      assert.equal(await korean.count(), 0);
      assert.deepEqual(supportPosts, callsBeforeSwitch);
      const reread = waitForApi(page, MEMBER_MESSAGES, 'GET', 0);
      const reopened = await post(page, MEMBER_API, () => openKorean.click());
      assert.deepEqual(reopened.request().postDataJSON(), { locale: 'KO' });
      assert.deepEqual((await reopened.json()).dataBody, {
        id: CONVERSATION_ID,
        locale: 'EN',
        channel: 'WEB',
        status: 'AI_ACTIVE',
        lastSeq: 1,
      });
      assert.equal((await reread).status(), 200);
      const koreanRows = korean.getByRole('list', { name: '상담 대화' }).getByRole('listitem');
      await exact(koreanRows.nth(0), '나').waitFor();
      await exact(koreanRows.nth(0), inquiry).waitFor();
      assert.equal(await koreanRows.count(), 1);
      assert.equal(await exact(korean, '메시지가 접수되었습니다.').count(), 0);
      assert.equal(
        await korean.getByRole('textbox', { name: '메시지', exact: true }).inputValue(),
        '',
      );
      assert.deepEqual(gateway.writes, [
        { actor: MEMBER_ID, pathname: MEMBER_API, body: { locale: 'EN' }, key: null },
        {
          actor: MEMBER_ID,
          pathname: MEMBER_MESSAGES,
          body: { content: inquiry, includeFaqAnswer: true },
          key,
        },
        {
          actor: MEMBER_ID,
          pathname: MEMBER_MESSAGES,
          body: { content: inquiry, includeFaqAnswer: true },
          key,
        },
        { actor: MEMBER_ID, pathname: MEMBER_API, body: { locale: 'KO' }, key: null },
      ]);
      assert.equal(gateway.history.length, 1);
      assert.equal(gateway.errors.length, 0);
    } catch (error) {
      t.diagnostic(storefront.logs());
      if (gateway.errors.length)
        throw new AggregateError([error, ...gateway.errors], 'Recovery fixture failed');
      throw error;
    }
  },
);

test(
  '회원 위젯 언어 전환과 탭 복귀에서 교차한 이력 페이지를 순번대로 복원한다',
  { timeout: 75_000 },
  async (t) => {
    const gateway = await startMemberSupportFixture({ storedLocale: 'EN' });
    t.after(() => gateway.close());
    const storefront = await startNext(t, 'storefront', gateway.origin);
    const front = await gateway.memberOrigin(storefront.origin);

    function appendThrough(lastSeq) {
      while (gateway.history.length < lastSeq) {
        const seq = gateway.history.length + 1;
        gateway.storeMessage(seq % 2 ? 'CUSTOMER' : 'AGENT', 'Synthetic history ' + seq);
      }
    }

    async function expectHistory(dialog, historyName, seq, authors) {
      const rows = dialog
        .getByRole('list', { name: historyName, exact: true })
        .getByRole('listitem');
      await exact(rows.nth(seq - 1), 'Synthetic history ' + seq).waitFor();
      assert.deepEqual(
        await rows.locator('p:last-child').allTextContents(),
        gateway.history.slice(0, seq).map(({ content }) => content),
      );
      assert.deepEqual(
        await rows.locator('p:first-child').allTextContents(),
        gateway.history.slice(0, seq).map(({ authorType }) => authors[authorType]),
      );
    }

    appendThrough(22);
    const page = await openPage(
      t,
      front,
      { url: front, name: 'cf_at', value: MEMBER_TOKEN, httpOnly: true, sameSite: 'Lax' },
      true,
    );
    assert.equal((await page.goto(front + '/en/customer-care')).status(), 200);
    const en = page.getByRole('dialog', { name: 'Customer support', exact: true });
    await button(page, 'Open customer support').click();
    await expectHistory(en, 'Support conversation', 22, {
      CUSTOMER: 'You',
      AGENT: 'Support agent',
    });
    await button(en, 'Close').click();
    await button(page, 'Open menu').click();
    await Promise.all([
      page.waitForURL(front + '/customer-care'),
      page
        .getByRole('navigation', { name: 'Language', exact: true })
        .getByRole('link', { name: '한국어', exact: true })
        .click(),
    ]);
    assert.equal(await page.locator('html').getAttribute('lang'), 'ko');

    const ko = page.getByRole('dialog', { name: '고객 상담', exact: true });
    const koreanAuthors = { CUSTOMER: '나', AGENT: '상담원' };
    const reopened = await post(page, MEMBER_API, () => button(page, '상담으로 문의하기').click());
    assert.deepEqual(reopened.request().postDataJSON(), { locale: 'KO' });
    const reopenedThread = (await reopened.json()).dataBody;
    assert.equal(reopenedThread.id, CONVERSATION_ID);
    assert.equal(reopenedThread.locale, 'EN');
    await expectHistory(ko, '상담 대화', 22, koreanAuthors);
    const connecting = exact(ko, '실시간 연결을 시도하고 있습니다.');
    await connecting.waitFor({ state: 'hidden' });
    assert.equal(gateway.subscriptions.at(-1)?.afterSeq, 22);

    // 헤드리스에서는 기존 위젯 재연결 시험과 같이 탭의 초점 이벤트를 합성한다.
    await page.evaluate(() => window.dispatchEvent(new Event('blur')));
    await exact(ko, '이 탭으로 돌아올 때까지 상담이 일시 중지됩니다.').waitFor();
    assert.equal(await ko.getByRole('list').count(), 0);
    const originalTicket = gateway.subscriptions.at(-1).ticketNumber;
    const firstPage = gateway.holdMemberRead(22);
    const nextTicket = gateway.holdMemberTicket();
    try {
      appendThrough(43);
      const first = waitForApi(page, MEMBER_MESSAGES, 'GET', 22);
      const crossing = waitForApi(page, MEMBER_MESSAGES, 'GET', 42);
      await page.evaluate(() => window.dispatchEvent(new Event('focus')));
      await within(firstPage.requested, 'Tab return did not read the saved cursor');
      await exact(ko, '상담 정보를 확인하고 있습니다.').waitFor();
      assert.equal(await ko.getByRole('list').count(), 0);
      assert.equal(gateway.subscriptions.at(-1).ticketNumber, originalTicket);

      // 첫 페이지가 lastSeq=43을 관측한 뒤 다음 페이지에 포함될 행을 더 저장한다.
      appendThrough(63);
      firstPage.release();
      const firstBody = (await (await first).json()).dataBody;
      assert.equal(firstBody.lastSeq, 43);
      assert.equal(firstBody.nextCursor, 42);
      const crossingBody = (await (await crossing).json()).dataBody;
      assert.deepEqual(crossingBody, {
        messages: gateway.history.slice(42, 62),
        hasNext: true,
        nextCursor: 62,
        lastSeq: 63,
      });
      await within(nextTicket.requested, 'Tab return did not reach the next ticket');
      await exact(ko, '상담을 복원했습니다.').waitFor();
      // 새 소켓이 보정하기 전, 이미 읽은 후속 페이지를 빠짐없이 표시해야 한다.
      assert.equal(
        await ko.getByRole('listitem').count(),
        62,
        'Returned rows lost at page boundary',
      );
      await expectHistory(ko, '상담 대화', 62, koreanAuthors);
      const tail = waitForApi(page, MEMBER_MESSAGES, 'GET', 62);
      nextTicket.release();
      assert.equal((await tail).status(), 200);
      await expectHistory(ko, '상담 대화', 63, koreanAuthors);
      assert.deepEqual(gateway.subscriptions.at(-1), {
        ticketNumber: originalTicket + 1,
        afterSeq: 62,
      });
    } finally {
      firstPage.release();
      nextTicket.release();
    }
    assert.deepEqual(gateway.writes, [
      { actor: MEMBER_ID, pathname: MEMBER_API, body: { locale: 'EN' }, key: null },
      { actor: MEMBER_ID, pathname: MEMBER_API, body: { locale: 'KO' }, key: null },
    ]);
    assert.deepEqual(gateway.errors, []);
  },
);
