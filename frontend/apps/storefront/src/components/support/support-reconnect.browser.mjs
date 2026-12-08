// frontend/ 에서 pnpm build 뒤 실행한다. 포트 3423을 이미 사용 중이면 CF_SUPPORT_BROWSER_PORT 를 지정한다.
// tools_dir=$(mktemp -d)
// npm install --prefix "$tools_dir" --no-save playwright-core@1.65.2 ws@8.23.1
// NODE_PATH="$tools_dir/node_modules" CHROMIUM_PATH=/usr/bin/chromium node --test apps/storefront/src/components/support/support-reconnect.browser.mjs
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { EventEmitter, once } from 'node:events';
import { cp } from 'node:fs/promises';
import { createServer, request } from 'node:http';
import { createRequire } from 'node:module';
import { resolve } from 'node:path';
import { createInterface } from 'node:readline';
import { test } from 'node:test';

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const { WebSocketServer } = require('ws');
const host = 'localhost';
const nextPort = Number(process.env.CF_SUPPORT_BROWSER_PORT ?? 3423);
assert.ok(Number.isInteger(nextPort) && nextPort > 0 && nextPort <= 65535);
const api = '/api/v1/support/conversations';
const stream = '/ws/v1/support';
const timeout = 12_000;
const a = { id: '401', token: 'synthetic-member-a', history: [] };
const b = { id: '402', token: 'synthetic-member-b', history: [] };
const followup = { id: '403', history: [] };
const profile = {
  storeName: 'Synthetic store',
  companyName: 'Synthetic company',
  representativeName: 'Synthetic',
  countryCode: 'KR',
  businessRegistrationNumber: '000-00-00000',
  address: 'Synthetic address',
  customerServiceEmail: 'support@example.test',
};

function addMessage(member, content, authorType = 'AGENT') {
  const message = { seq: member.history.length + 1, content, authorType };
  member.history.push(message);
  return message;
}

function relative(req) {
  return new URL(req.url, 'http://localhost');
}

function reply(res, dataBody, status = 200) {
  if (res.destroyed) return;
  res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  res.end(JSON.stringify({ dataHeader: { success: status < 400 }, dataBody }));
}

async function listen(server) {
  server.listen(0, host);
  await once(server, 'listening');
  return 'http://' + host + ':' + server.address().port;
}

function readResponse(page, member, cursor) {
  return page.waitForResponse((response) => {
    const { pathname, search } = new URL(response.url());
    return pathname === api + '/' + member.id + '/messages' && search === '?cursor=' + cursor;
  });
}

test('회원 상담 재개와 계정 전환', { timeout: 75_000 }, async () => {
  const events = new EventEmitter();
  const tickets = new Map();
  const subscriptions = [];
  const statuses = new Map([[followup.id, 'AI_ACTIVE']]);
  const reads = [];
  const pending = new Set();
  const websocket = new WebSocketServer({ noServer: true });
  let heldRead;
  let origin;
  let next;
  let browser;

  function waitFor(name) {
    return once(events, name, { signal: AbortSignal.timeout(timeout) });
  }

  function holdRead(member, cursor, status = 200) {
    const latch = Promise.withResolvers();
    const started = waitFor('held-read');
    heldRead = { member, cursor, latch, status };
    pending.add(latch);
    return { started, release: () => latch.resolve() };
  }

  const summary = (member) => ({
    id: member.id,
    status: statuses.get(member.id) ?? 'HUMAN_ACTIVE',
  });

  const gateway = createServer(async (req, res) => {
    const url = relative(req);
    if (url.pathname === '/api/v1/store/profile') return reply(res, profile);
    if (!url.pathname.startsWith(api)) return reply(res, null, 404);
    const owner = [a, b].find((item) => req.headers.authorization === 'Bearer ' + item.token);
    if (!owner) return reply(res, null, 401);
    if (req.method === 'POST' && url.pathname === api) {
      const active = owner === b && statuses.get(b.id) === 'CLOSED' ? followup : owner;
      return reply(res, summary(active));
    }
    const id = url.pathname.slice(api.length + 1).split('/')[0];
    const member = (owner === b ? [b, followup] : [a]).find((item) => item.id === id);
    if (!member) return reply(res, null, 404);
    const detail = api + '/' + member.id;
    if (req.method === 'POST' && url.pathname === detail + '/stream-tickets') {
      const ticket = randomBytes(32).toString('base64url');
      tickets.set(ticket, member);
      return reply(res, { ticket, path: stream, expiresInSeconds: 60 });
    }
    if (req.method === 'GET' && url.pathname === detail) return reply(res, summary(member));
    if (req.method === 'GET' && url.pathname === detail + '/messages') {
      const cursor = Number(url.searchParams.get('cursor') ?? -1);
      const lastSeq = member.history.at(-1)?.seq ?? 0;
      if (!Number.isInteger(cursor) || cursor < 0 || cursor > lastSeq) {
        return reply(res, null, 400);
      }
      reads.push([member.id, cursor]);
      const messages = member.history.filter(({ seq }) => seq > cursor).slice(0, 1);
      const nextCursor = messages.at(-1)?.seq ?? cursor;
      const body = { messages, hasNext: nextCursor < lastSeq, nextCursor, lastSeq };
      if (heldRead?.member === member && heldRead.cursor === cursor) {
        const { latch, status } = heldRead;
        heldRead = undefined;
        events.emit('held-read');
        await latch.promise;
        pending.delete(latch);
        if (status !== 200) return reply(res, null, status);
      }
      return reply(res, body);
    }
    return reply(res, null, 404);
  });

  const edge = createServer((req, res) => {
    const upstream = request(
      { hostname: host, port: nextPort, path: req.url, method: req.method, headers: req.headers },
      (result) => {
        res.writeHead(result.statusCode, result.headers);
        result.pipe(res);
      },
    );
    upstream.on('error', () => {
      if (!res.headersSent && !res.destroyed) res.writeHead(502).end();
    });
    res.once('close', () => upstream.destroy());
    req.pipe(upstream);
  });
  edge.on('upgrade', (req, socket, head) => {
    const url = relative(req);
    const ticket = url.searchParams.get('ticket');
    const member = tickets.get(ticket);
    if (url.pathname !== stream || req.headers.origin !== origin || !member) {
      return socket.destroy();
    }
    tickets.delete(ticket);
    websocket.handleUpgrade(req, socket, head, (ws) => {
      ws.on('message', (data) => {
        const frame = JSON.parse(data.toString());
        if (frame.type === 'ping') {
          ws.send(JSON.stringify({ type: 'pong' }));
          return;
        }
        if (frame.type !== 'subscribe') return ws.close(1003);
        subscriptions.push([member.id, frame.afterSeq, ticket]);
        const available = member.history.filter(({ seq }) => seq > frame.afterSeq);
        ws.send(
          JSON.stringify({
            type: 'snapshot',
            afterSeq: frame.afterSeq,
            messages: available.slice(0, 1),
            truncated: available.length > 1,
            conversation: {
              ...summary(member),
              lastSeq: member.history.length,
            },
          }),
        );
        events.emit('subscribe', ws);
      });
    });
  });

  function notify(ws, message) {
    ws.send(JSON.stringify({ type: 'message.created', message }));
  }

  try {
    const gatewayUrl = await listen(gateway);
    origin = await listen(edge);
    const app = resolve(import.meta.dirname, '../../..');
    const standalone = resolve(app, '.next/standalone/apps/storefront');
    await cp(resolve(app, '.next/static'), resolve(standalone, '.next/static'), {
      recursive: true,
    });
    next = spawn(process.execPath, ['server.js'], {
      cwd: standalone,
      env: {
        ...process.env,
        HOSTNAME: host,
        PORT: String(nextPort),
        GATEWAY_URL: gatewayUrl,
        STOREFRONT_SUPPORT_WIDGET_ENABLED: 'true',
        STOREFRONT_SUPPORT_REALTIME_ENABLED: 'true',
        VISIT_ANALYTICS_ENABLED: 'false',
        LOCALE_HOSTS: '',
        NEXT_TELEMETRY_DISABLED: '1',
      },
      stdio: ['ignore', 'pipe', 'inherit'],
    });
    const output = createInterface({ input: next.stdout });
    const ready = new Promise((accept, reject) => {
      next.once('error', reject);
      next.once('exit', (code) => reject(new Error('Next 서버 종료: ' + code)));
      output.on('line', (line) => {
        if (/Ready in/.test(line)) accept();
      });
    });
    await Promise.race([
      ready,
      once(events, 'next-timeout', { signal: AbortSignal.timeout(timeout) }),
    ]);

    browser = await chromium.launch({
      executablePath: process.env.CHROMIUM_PATH ?? '/usr/bin/chromium',
    });
    const context = await browser.newContext({ serviceWorkers: 'block' });
    await context.route('**/*', (route) =>
      new URL(route.request().url()).origin === origin ? route.continue() : route.abort(),
    );
    const signIn = (member) =>
      context.addCookies([
        { name: 'cf_at', value: member.token, url: origin, httpOnly: true, sameSite: 'Lax' },
      ]);
    addMessage(a, 'First synthetic inquiry', 'CUSTOMER');
    addMessage(b, 'Second member inquiry', 'CUSTOMER');
    await signIn(a);
    const page = await context.newPage();
    page.setDefaultTimeout(timeout);
    await page.clock.install();
    await page.bringToFront();
    assert.equal((await page.goto(origin + '/en/customer-care')).status(), 200);
    const entry = page.getByRole('button', { name: 'Open customer support', exact: true });
    const open = page.getByRole('button', { name: 'Customer support', exact: true });
    const dialog = page.getByRole('dialog', { name: 'Customer support', exact: true });
    const close = dialog.getByRole('button', { name: 'Close', exact: true });
    const rows = dialog.getByRole('list', { name: 'Support conversation' }).getByRole('listitem');
    const liveNotice = dialog
      .getByRole('status')
      .getByText('A new reply from support is available.', { exact: true });
    const assertHistory = async (history) => {
      for (const [index, message] of history.entries()) {
        await rows.nth(index).getByText(message.content, { exact: true }).waitFor();
      }
      assert.equal(await rows.count(), history.length);
    };

    const first = waitFor('subscribe');
    const beforeClose = holdRead(a, 1);
    await entry.press('Enter');
    const [old] = await first;
    await beforeClose.started;
    await assertHistory(a.history);

    // 순번 2는 기존 조회가 스냅숏을 캡처한 뒤 커밋된다. 이 알림은 연결 종료와 함께 유실된다.
    const reconnect = waitFor('subscribe');
    const closed = once(old, 'close', { signal: AbortSignal.timeout(timeout) });
    addMessage(a, 'Reply immediately before disconnect');
    old.close(1012);
    await closed;
    addMessage(a, 'Reply during disconnect');
    const [reconnected] = await reconnect;
    assert.deepEqual(
      subscriptions.map(([id, cursor]) => [id, cursor]),
      [
        [a.id, 1],
        [a.id, 1],
      ],
    );
    assert.notEqual(subscriptions[0][2], subscriptions[1][2]);
    const recoveredPage = readResponse(page, a, 2);
    beforeClose.release();
    assert.equal((await recoveredPage).status(), 200);
    await assertHistory(a.history);
    await liveNotice.waitFor();
    assert.deepEqual(reads.slice(0, 4), [
      [a.id, 0],
      [a.id, 1],
      [a.id, 1],
      [a.id, 2],
    ]);

    // 이미 표시한 알림이 중복 도착해도 현재 커서에서 읽고, 이력을 되풀이하지 않는다.
    const duplicate = readResponse(page, a, 3);
    notify(reconnected, a.history[2]);
    notify(reconnected, a.history[2]);
    assert.equal((await duplicate).status(), 200);
    await assertHistory(a.history);

    const resumeStatus = (text) => dialog.getByRole('status').getByText(text, { exact: true });
    const checking = resumeStatus('Checking your conversation.');
    const retry = dialog.getByRole('button', { name: 'Try again', exact: true });
    const input = dialog.getByRole('textbox', { name: 'Message', exact: true });
    const focused = (element) => element.evaluate((node) => node === document.activeElement);
    await dialog.getByRole('button', { name: 'Sizing', exact: true }).press('Enter');
    assert.ok(await focused(input));
    // 헤드리스에서 탭의 수명 이벤트는 합성하고 모달 조작은 실제 키 입력으로 검증한다.
    await page.evaluate(() => window.dispatchEvent(new Event('blur')));
    await resumeStatus('Your conversation is paused until you return to this tab.').waitFor();
    assert.equal(await input.count(), 0);
    assert.equal(await rows.count(), 0);
    assert.ok(await focused(close));

    const failingRecheck = holdRead(a, 3, 503);
    await page.evaluate(() => window.dispatchEvent(new Event('focus')));
    await failingRecheck.started;
    await checking.waitFor();
    assert.equal(await input.count(), 0);
    // Retry에 키로 접근하는 동안 자동 재시도 시간이 흐르지 않게 한다.
    await page.clock.pauseAt(new Date((await page.evaluate(() => Date.now())) + 3000));
    failingRecheck.release();
    await resumeStatus('We could not restore your conversation. Try again shortly.').waitFor();
    const retryRead = holdRead(a, 3);
    await page.keyboard.press('Tab');
    assert.ok(await focused(retry));
    await page.keyboard.press('Enter');
    await page.clock.runFor(2000);
    await retryRead.started;
    await checking.waitFor();
    assert.equal(await retry.count(), 0);
    assert.ok(await focused(close));
    await page.clock.resume();

    const resumed = waitFor('subscribe');
    retryRead.release();
    const [resumedSocket] = await resumed;
    await resumeStatus('Your conversation has been restored.').waitFor();
    await dialog
      .getByText('Connecting to live updates.', { exact: true })
      .waitFor({ state: 'hidden' });
    await assertHistory(a.history);
    assert.ok(await focused(close));
    assert.equal(await input.inputValue(), 'I have a question about product sizing.');

    const recoveredHistory = a.history.slice();
    const late = holdRead(a, 3);
    const lateMessage = addMessage(a, 'Old member late reply');
    notify(resumedSocket, lateMessage);
    await late.started;
    await assertHistory(recoveredHistory);
    const oldReadCancelled = page.waitForEvent(
      'requestfailed',
      (req) => req.url() === origin + api + '/' + a.id + '/messages?cursor=3',
    );
    const oldSocketClosed = once(resumedSocket, 'close', {
      signal: AbortSignal.timeout(timeout),
    });
    const signalSession = (state) =>
      page.evaluate((payload) => {
        const channel = new BroadcastChannel('cf-storefront-session');
        channel.postMessage(payload);
        channel.close();
      }, state);

    await signalSession('changing');
    await page
      .getByRole('dialog', { name: 'Customer support', exact: true, includeHidden: true })
      .waitFor({ state: 'detached' });
    await oldSocketClosed;
    assert.match((await oldReadCancelled).failure().errorText, /ABORTED/);
    const oldReads = reads.filter(([id]) => id === a.id).length;
    await signIn(b);
    await signalSession('changed');
    const nextMember = waitFor('subscribe');
    const nextMemberRead = readResponse(page, b, 1);
    await open.click();
    const [current] = await nextMember;
    assert.equal((await nextMemberRead).status(), 200);
    assert.deepEqual(
      subscriptions.map(([id, cursor]) => [id, cursor]),
      [
        [a.id, 1],
        [a.id, 1],
        [a.id, 3],
        [b.id, 1],
      ],
    );
    await assertHistory(b.history);
    late.release();
    assert.equal(await liveNotice.count(), 0);

    const activeRead = readResponse(page, b, 1);
    notify(current, addMessage(b, 'Second member live reply'));
    assert.equal((await activeRead).status(), 200);
    await assertHistory(b.history);
    await liveNotice.waitFor();
    assert.equal(await page.getByText(lateMessage.content, { exact: true }).count(), 0);
    assert.equal(reads.filter(([id]) => id === a.id).length, oldReads);

    await input.fill('Unsaved synthetic draft');
    assert.ok(await focused(input));
    const endedRead = readResponse(page, b, 2);
    statuses.set(b.id, 'CLOSED');
    current.send(JSON.stringify({ type: 'conversation.status.changed' }));
    assert.equal((await endedRead).status(), 200);
    await resumeStatus('This conversation has ended.').waitFor();
    await assertHistory(b.history);
    assert.equal(await input.count(), 0);
    assert.ok(await focused(close));

    addMessage(followup, 'New synthetic conversation', 'CUSTOMER');
    const startNew = dialog.getByRole('button', { name: 'Start a new conversation', exact: true });
    const initialRead = readResponse(page, followup, 0);
    await startNew.press('Enter');
    assert.equal((await initialRead).status(), 200);
    await assertHistory(followup.history);
    assert.equal(await startNew.count(), 0);
    assert.equal(await input.inputValue(), '');
    assert.ok(await focused(close));
  } finally {
    for (const latch of pending) latch.resolve();
    await browser?.close();
    for (const ws of websocket.clients) ws.terminate();
    websocket.close();
    if (next && next.exitCode === null && next.signalCode === null) {
      const stopped = once(next, 'exit');
      next.kill();
      await stopped;
    }
    for (const server of [edge, gateway]) {
      if (server.listening) await new Promise((done) => server.close(done));
    }
  }
});
