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
import { createRequire, registerHooks } from 'node:module';
import { resolve } from 'node:path';
import { createInterface } from 'node:readline';
import { test } from 'node:test';

// Next가 사전에 사용하는 앱 경로 별칭을 Node 테스트에서도 해석한다.
const dictionaryImports = registerHooks({
  resolve(specifier, context, nextResolve) {
    const resolved =
      specifier === '@/lib/i18n/global-error-copy'
        ? new URL('../../lib/i18n/global-error-copy.ts', import.meta.url).href
        : specifier;
    return nextResolve(resolved, context);
  },
});
const [{ en }, { ko }] = await Promise.all([
  import('../../lib/i18n/dictionaries/en.ts'),
  import('../../lib/i18n/dictionaries/ko.ts'),
]);
dictionaryImports.deregister();

const require = createRequire(import.meta.url);
const { chromium } = require('playwright-core');
const { WebSocket, WebSocketServer } = require('ws');
const host = 'localhost';
const nextPort = Number(process.env.CF_SUPPORT_BROWSER_PORT ?? 3423);
assert.ok(Number.isInteger(nextPort) && nextPort > 0 && nextPort <= 65535);
const api = '/api/v1/support/conversations';
const stream = '/ws/v1/support';
const loginPath = '/api/v1/auth/login';
const logoutPath = '/api/v1/auth/logout';
const password = 'fixture-only-password';
const timeout = 12_000;
const profile = {
  storeName: 'Synthetic store',
  companyName: 'Synthetic company',
  representativeName: 'Synthetic',
  countryCode: 'KR',
  businessRegistrationNumber: '000-00-00000',
  address: 'Synthetic address',
  customerServiceEmail: 'support@example.test',
};

function messageFor(member, content, authorType) {
  const seq = member.history.length + 1;
  return {
    id: String(Number(member.id) * 100 + seq),
    conversationId: member.id,
    seq,
    authorType,
    status: 'COMPLETED',
    content,
  };
}

function addMessage(member, content, authorType = 'AGENT') {
  const message = messageFor(member, content, authorType);
  member.history.push(message);
  return message;
}

function relative(req) {
  return new URL(req.url, 'http://localhost');
}

function reply(res, dataBody, status = 200, headers = {}) {
  if (res.destroyed) return;
  res.writeHead(status, {
    'content-type': 'application/json',
    'cache-control': 'no-store',
    ...headers,
  });
  res.end(JSON.stringify({ dataHeader: { success: status < 400 }, dataBody }));
}

async function readJson(req) {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  return JSON.parse(Buffer.concat(chunks).toString('utf8'));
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

function detailResponse(page, member) {
  return page.waitForResponse((response) => {
    const { pathname, search } = new URL(response.url());
    return response.request().method() === 'GET' && pathname === api + '/' + member.id && !search;
  });
}

async function verifyReconnect(
  locale,
  { support: labels, customerCare, header, auth },
  {
    readRetry = false,
    onlineRecovery,
    ticketRetry = false,
    answerStream = false,
    interruptedSend = false,
  } = {},
) {
  const a = {
    id: '401',
    token: 'synthetic-member-a',
    refreshToken: 'synthetic-refresh-a',
    history: [],
  };
  const b = {
    id: '402',
    email: 'second-member@example.test',
    token: 'synthetic-member-b',
    refreshToken: 'synthetic-refresh-b',
    history: [],
  };
  const followup = { id: '403', history: [] };
  const events = new EventEmitter();
  const tickets = new Map();
  const subscriptions = [];
  const writes = [];
  const firstWrite = Promise.withResolvers();
  const statuses = new Map([
    [a.id, answerStream || interruptedSend ? 'AI_ACTIVE' : 'WAITING_AGENT'],
    [followup.id, 'AI_ACTIVE'],
  ]);
  const detailReads = [];
  const reads = [];
  const logout = Promise.withResolvers();
  const pending = new Set([logout, firstWrite]);
  const authCalls = [];
  let signedInMember = a;
  const websocket = new WebSocketServer({ noServer: true });
  const heldReads = new Map();
  let closeBeforeSnapshot = false;
  let ticketRequests = 0;
  let origin;
  let next;
  let browser;

  function waitFor(name) {
    return once(events, name, { signal: AbortSignal.timeout(timeout) });
  }

  function holdRead(member, cursor, status = 200, headers) {
    return holdRestRead(api + '/' + member.id + '/messages?cursor=' + cursor, status, headers);
  }

  function holdRestRead(path, status, headers) {
    const latch = Promise.withResolvers();
    const started = waitFor('held-read:' + path);
    const settled = Promise.withResolvers();
    assert.ok(!heldReads.has(path));
    heldReads.set(path, { latch, status, headers, settled });
    pending.add(latch);
    return { started, release: () => latch.resolve(), settled: settled.promise };
  }

  async function replyToRest(url, res, body) {
    const path = url.pathname + url.search;
    const held = heldReads.get(path);
    if (!held) return reply(res, body);

    heldReads.delete(path);
    events.emit('held-read:' + path);
    await held.latch.promise;
    pending.delete(held.latch);
    reply(res, held.status === 200 ? body : null, held.status, held.headers);
    held.settled.resolve();
  }

  const summary = (member) => ({
    id: member.id,
    locale: locale.toUpperCase(),
    channel: 'WEB',
    status: statuses.get(member.id) ?? 'HUMAN_ACTIVE',
    lastSeq: member.history.length,
  });

  const gateway = createServer(async (req, res) => {
    const url = relative(req);
    if (url.pathname === '/api/v1/store/profile') return reply(res, profile);
    if (req.method === 'POST' && url.pathname === logoutPath) {
      const body = await readJson(req);
      if (
        req.headers.authorization !== 'Bearer ' + a.token ||
        body.refreshToken !== a.refreshToken
      ) {
        return reply(res, null, 401);
      }
      authCalls.push(['logout', a.id]);
      events.emit('logout-started');
      await logout.promise;
      signedInMember = null;
      return reply(res, null);
    }
    if (req.method === 'POST' && url.pathname === loginPath) {
      const body = await readJson(req);
      if (signedInMember || body.email !== b.email || body.password !== password) {
        return reply(res, null, 401);
      }
      authCalls.push(['login', b.id]);
      signedInMember = b;
      return reply(res, { accessToken: b.token, refreshToken: b.refreshToken });
    }
    if (!url.pathname.startsWith(api)) return reply(res, null, 404);
    const owner = signedInMember;
    if (!owner || req.headers.authorization !== 'Bearer ' + owner.token) {
      return reply(res, null, 401);
    }
    if (req.method === 'POST' && url.pathname === api) {
      const active = owner === b && statuses.get(b.id) === 'CLOSED' ? followup : owner;
      return reply(res, summary(active));
    }
    const id = url.pathname.slice(api.length + 1).split('/')[0];
    const member = (owner === b ? [b, followup] : [a]).find((item) => item.id === id);
    if (!member) return reply(res, null, 404);
    const detail = api + '/' + member.id;
    if (req.method === 'POST' && url.pathname === detail + '/stream-tickets') {
      ticketRequests += 1;
      if (ticketRetry && ticketRequests === 1) return reply(res, null, 503);
      const ticket = randomBytes(32).toString('base64url');
      tickets.set(ticket, member);
      return replyToRest(url, res, { ticket, path: stream, expiresInSeconds: 60 });
    }
    if (interruptedSend && req.method === 'POST' && url.pathname === detail + '/messages') {
      writes.push({ body: await readJson(req), key: req.headers['idempotency-key'] });
      const [{ body }] = writes;
      if (writes.length === 1) {
        // 메시지는 저장했지만 고객이 탭을 벗어날 때까지 응답이 오지 않는다.
        member.accepted = addMessage(member, body.content, 'CUSTOMER');
        events.emit('message-stored');
        await firstWrite.promise;
      } else {
        member.answer ??= addMessage(member, 'Automated reply after the retry', 'AI');
      }
      const faqAnswer = member.answer && {
        id: member.answer.id,
        seq: member.answer.seq,
        content: member.answer.content,
      };
      return reply(res, { ...member.accepted, faqAnswer });
    }
    if (req.method === 'GET' && url.pathname === detail) {
      detailReads.push(member.id);
      return replyToRest(url, res, summary(member));
    }
    if (req.method === 'GET' && url.pathname === detail + '/messages') {
      const cursor = Number(url.searchParams.get('cursor') ?? -1);
      const lastSeq = member.history.at(-1)?.seq ?? 0;
      if (!Number.isInteger(cursor) || cursor < 0 || cursor > lastSeq) {
        return reply(res, null, 400);
      }
      reads.push([member.id, cursor]);
      const messages = member.history.filter(({ seq }) => seq > cursor).slice(0, 1);
      const nextCursor = messages.at(-1)?.seq ?? cursor;
      return replyToRest(url, res, {
        messages,
        hasNext: nextCursor < lastSeq,
        nextCursor,
        lastSeq,
      });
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
        if (closeBeforeSnapshot) {
          ws.close(1012);
          events.emit('subscribe', ws);
          return;
        }
        const available = member.history.filter(({ seq }) => seq > frame.afterSeq);
        ws.send(
          JSON.stringify({
            type: 'snapshot',
            afterSeq: frame.afterSeq,
            messages: available.slice(0, 1),
            truncated: available.length > 1,
            conversation: summary(member),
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
    await context.addCookies(
      [
        ['cf_at', a.token],
        ['cf_rt', a.refreshToken],
      ].map(([name, value]) => ({ name, value, url: origin, httpOnly: true, sameSite: 'Lax' })),
    );
    const prefix = locale === 'ko' ? '' : '/en';
    const careUrl = origin + prefix + '/customer-care';
    const authPage = await context.newPage();
    authPage.setDefaultTimeout(timeout);
    assert.equal((await authPage.goto(careUrl)).status(), 200);
    await authPage.getByRole('button', { name: header.openMenu, exact: true }).click();

    addMessage(a, 'First synthetic inquiry', 'CUSTOMER');
    if (ticketRetry) addMessage(a, 'Second synthetic inquiry', 'CUSTOMER');
    addMessage(b, 'Second member inquiry', 'CUSTOMER');
    const page = await context.newPage();
    page.setDefaultTimeout(timeout);
    await page.clock.install();
    if (readRetry || onlineRecovery || ticketRetry) {
      await page.exposeFunction('recordSupportSocketEvent', (type) => {
        events.emit('browser-socket-' + type);
      });
      await page.addInitScript(
        (detail) => {
          const attempts = [];
          window.supportReadAttempts = attempts;
          const nativeFetch = window.fetch;
          const messages = detail + '/messages';
          window.fetch = (input, init) => {
            const url = new URL(input instanceof Request ? input.url : input, window.location.href);
            const method = init?.method ?? (input instanceof Request ? input.method : 'GET');
            if (method === 'GET' && (url.pathname === detail || url.pathname === messages)) {
              attempts.push(url.pathname + url.search);
            }
            return nativeFetch(input, init);
          };

          const NativeWebSocket = window.WebSocket;
          window.WebSocket = class extends NativeWebSocket {
            constructor(...args) {
              super(...args);
              // 앱이 등록한 핸들러 뒤에서 실제 브라우저 이벤트 도착을 확인한다.
              this.addEventListener('open', () => {
                this.addEventListener('close', () => window.recordSupportSocketEvent('close'));
                this.addEventListener('message', ({ data }) => {
                  window.recordSupportSocketEvent(JSON.parse(data).type);
                });
              });
            }
          };
        },
        api + '/' + a.id,
      );
    }
    await page.bringToFront();
    assert.equal((await page.goto(careUrl)).status(), 200);
    assert.equal(await page.locator('html').getAttribute('lang'), locale);
    const entry = page.getByRole('button', { name: customerCare.openSupport, exact: true });
    const open = page.getByRole('button', { name: labels.title, exact: true });
    const dialog = page.getByRole('dialog', { name: labels.title, exact: true });
    const close = dialog.getByRole('button', { name: labels.close, exact: true });
    const rows = dialog
      .getByRole('list', { name: labels.history, exact: true })
      .getByRole('listitem');
    const status = (text) => dialog.getByRole('status').getByText(text, { exact: true });
    const assertAccessibleStatus = async (text) => {
      await status(text).waitFor();
      const region = dialog.getByRole('status').filter({ hasText: text });
      assert.ok((await region.ariaSnapshot()).includes(text));
    };
    const agentNotice = status(labels.newAgentReply);
    const aiNotice = status(labels.newAiReply);
    const authors = { CUSTOMER: labels.customer, AI: labels.ai, AGENT: labels.agent };
    const assertHistory = async (history) => {
      for (const [index, message] of history.entries()) {
        const row = rows.nth(index);
        await row.getByText(message.content, { exact: true }).waitFor();
        const author = authors[message.authorType];
        await row.getByText(author, { exact: true }).waitFor();
        const accessibleRow = await row.ariaSnapshot();
        assert.ok(
          accessibleRow.includes(author) && accessibleRow.includes(message.content),
          accessibleRow,
        );
      }
      assert.equal(await rows.count(), history.length);
    };

    if (ticketRetry) {
      const ticketPath = api + '/' + a.id + '/stream-tickets';
      const ticketResponse = () =>
        page.waitForResponse(
          (response) =>
            response.url() === origin + ticketPath && response.request().method() === 'POST',
        );
      let socketAttempts = 0;
      page.on('websocket', () => {
        socketAttempts += 1;
      });
      await page.clock.pauseAt(new Date((await page.evaluate(() => Date.now())) + 3000));

      const initialHistory = a.history.slice();
      const cursor = initialHistory.at(-1).seq;
      const failedTicket = ticketResponse();
      await entry.press('Enter');
      assert.equal((await failedTicket).status(), 503);
      await assertAccessibleStatus(labels.realtimePolling);
      await assertAccessibleStatus(labels.waiting);
      await assertHistory(initialHistory);
      assert.equal(ticketRequests, 1);
      assert.equal(socketAttempts, 0);
      assert.equal(subscriptions.length, 0);

      // 티켓 재시도 응답을 보류해 발급에 성공하기 전에는 소켓이 열리지 않는지 확인한다.
      const heldTicket = holdRestRead(ticketPath, 200);
      const recoveredTicket = ticketResponse();
      await page.clock.runFor(1500);
      await heldTicket.started;
      const reply = addMessage(a, 'Agent reply while the stream ticket was unavailable');
      statuses.set(a.id, 'HUMAN_ACTIVE');
      assert.equal(ticketRequests, 2);
      assert.equal(socketAttempts, 0);
      assert.equal(subscriptions.length, 0);
      assert.equal(await agentNotice.count(), 0);
      await assertHistory(initialHistory);

      const subscription = waitFor('subscribe');
      const snapshot = waitFor('browser-socket-snapshot');
      const snapshotRead = readResponse(page, a, cursor);
      heldTicket.release();
      assert.equal((await recoveredTicket).status(), 200);
      const [socket] = await subscription;
      await snapshot;
      assert.equal(socketAttempts, 1);
      assert.deepEqual(
        subscriptions.map(([id, afterSeq]) => [id, afterSeq]),
        [[a.id, cursor]],
      );
      await page.clock.runFor(100);
      assert.equal((await snapshotRead).status(), 200);
      await assertHistory(a.history);
      await assertAccessibleStatus(labels.connected);
      await assertAccessibleStatus(labels.newAgentReply);
      await status(labels.realtimePolling).waitFor({ state: 'hidden' });

      const announcedReply = await agentNotice.elementHandle();
      const replayed = waitFor('browser-socket-message.created');
      const replayRead = readResponse(page, a, reply.seq);
      notify(socket, reply);
      await replayed;
      await page.clock.runFor(100);
      const confirmedReplay = await replayRead;
      assert.equal(confirmedReplay.status(), 200);
      await confirmedReplay.finished();
      await assertHistory(a.history);
      assert.equal(await agentNotice.count(), 1);
      assert.ok(await agentNotice.evaluate((node, original) => node === original, announcedReply));
      await announcedReply.dispose();
      assert.equal(ticketRequests, 2);
      assert.equal(socketAttempts, 1);
      assert.equal(subscriptions.length, 1);
      return;
    }

    if (answerStream) {
      const subscribed = waitFor('subscribe');
      await entry.press('Enter');
      const [socket] = await subscribed;
      await assertHistory(a.history);
      const send = (frame) => socket.send(JSON.stringify({ conversationId: a.id, ...frame }));
      const sendDelta = (source, index, text) =>
        send({ type: 'answer.delta', sourceCustomerMessageId: source.id, index, text });
      const writing = rows.filter({ hasText: labels.aiWriting });

      // 조각을 받은 그대로 이어 보이고, 완성 답변이 오면 그것 하나만 남긴다.
      const question = a.history.at(-1);
      sendDelta(question, 0, 'First synthetic sentence.');
      sendDelta(question, 1, ' <b>Second</b> synthetic sentence.');
      await writing
        .getByText('First synthetic sentence. <b>Second</b> synthetic sentence.', { exact: true })
        .waitFor();
      assert.equal(await rows.count(), a.history.length + 1);
      notify(
        socket,
        addMessage(a, 'First synthetic sentence. <b>Second</b> synthetic sentence.', 'AI'),
      );
      await writing.waitFor({ state: 'detached' });
      await assertHistory(a.history);

      // 상담원이 받으면 작성 중이던 답변을 지우고, 늦게 온 조각도 보이지 않는다.
      const next = addMessage(a, 'Follow-up synthetic inquiry', 'CUSTOMER');
      notify(socket, next);
      await assertHistory(a.history);
      sendDelta(next, 0, 'Unfinished synthetic sentence.');
      await writing.waitFor();
      statuses.set(a.id, 'HUMAN_ACTIVE');
      send({
        type: 'conversation.status.changed',
        status: 'HUMAN_ACTIVE',
        lastSeq: a.history.length,
      });
      await writing.waitFor({ state: 'detached' });
      sendDelta(next, 1, ' Late synthetic sentence.');
      notify(socket, addMessage(a, 'Agent reply after the handoff'));
      await assertHistory(a.history);
      assert.equal(await writing.count(), 0);
      return;
    }

    if (interruptedSend) {
      const subscribed = waitFor('subscribe');
      await entry.press('Enter');
      await subscribed;
      await assertHistory(a.history);
      const input = dialog.getByRole('textbox', { name: labels.message, exact: true });
      const send = dialog.getByRole('button', { name: labels.send, exact: true });
      const interrupted = status(labels.sendInterrupted);
      const stored = waitFor('message-stored');
      await input.fill(labels.size.draft);
      await send.press('Enter');
      await stored;
      assert.equal(await interrupted.count(), 0);

      // 헤드리스에서 탭의 수명 이벤트는 합성한다.
      const resubscribed = waitFor('subscribe');
      await page.evaluate(() => window.dispatchEvent(new Event('blur')));
      await status(labels.resume.paused).waitFor();
      await page.evaluate(() => window.dispatchEvent(new Event('focus')));
      await resubscribed;
      await assertAccessibleStatus(labels.sendInterrupted);
      await assertHistory(a.history);
      assert.equal(await input.inputValue(), labels.size.draft);
      assert.equal(writes.length, 1);

      // 다른 내용은 새 메시지이므로 안내하지 않고, 같은 내용으로 돌아오면 다시 안내한다.
      await input.fill('Another synthetic inquiry');
      await interrupted.waitFor({ state: 'detached' });
      await input.fill(labels.size.draft);
      await interrupted.waitFor();
      await send.press('Enter');
      await interrupted.waitFor({ state: 'detached' });
      await rows.nth(2).waitFor();
      await assertHistory(a.history);
      assert.equal(await input.inputValue(), '');
      assert.equal(writes.length, 2);
      assert.ok(writes[0].key);
      assert.deepEqual(writes[1], writes[0]);
      // 버린 첫 전송의 늦은 응답은 화면에 닿지 않는다.
      firstWrite.resolve();
      await page.waitForTimeout(300);
      await assertHistory(a.history);
      assert.equal(await input.inputValue(), '');
      assert.equal(await interrupted.count(), 0);
      assert.equal(writes.length, 2);
      return;
    }

    const first = waitFor('subscribe');
    const beforeClose = holdRead(a, 1);
    await entry.press('Enter');
    const [old] = await first;
    await beforeClose.started;
    await assertAccessibleStatus(labels.waiting);
    await assertHistory(a.history);
    assert.equal(await agentNotice.count(), 0);
    assert.equal(await aiNotice.count(), 0);

    if (readRetry) {
      beforeClose.release();
      await status(labels.reconnecting).waitFor({ state: 'hidden' });
      await page.clock.pauseAt(new Date((await page.evaluate(() => Date.now())) + 3000));
      const refresh = dialog.getByRole('button', { name: labels.refresh, exact: true });
      const initialHistory = a.history.slice();
      const retryAfter = 5;
      const socketBackoff = 1500;
      const limitedReads = [0, 1, 1].map((cursor) => [a.id, cursor]);
      const detailPath = api + '/' + a.id;
      const historyPath = detailPath + '/messages?cursor=';
      const attemptsDuringLimit = [
        historyPath + '0',
        detailPath,
        historyPath + '1',
        detailPath,
        historyPath + '1',
      ];
      const limited = holdRead(a, 1, 429, { 'retry-after': String(retryAfter) });
      const limitedResponse = readResponse(page, a, 1);
      const successfulDetail = page.waitForResponse(
        (response) =>
          response.url() === origin + api + '/' + a.id && response.request().method() === 'GET',
      );
      const reconnect = waitFor('subscribe');
      const snapshot = waitFor('browser-socket-snapshot');
      addMessage(a, 'Automation completed during the interruption', 'AI');
      const reply = addMessage(a, 'Agent reply confirmed after the read limit');
      statuses.set(a.id, 'HUMAN_ACTIVE');
      old.close(1012);
      await assertAccessibleStatus(labels.reconnecting);
      await page.clock.runFor(socketBackoff);
      const [limitedSocket] = await reconnect;
      await snapshot;
      await page.clock.runFor(100);
      await limited.started;
      const detailResponse = await successfulDetail;
      assert.equal(detailResponse.status(), 200);
      assert.equal((await detailResponse.json()).dataBody.status, 'HUMAN_ACTIVE');
      await refresh.focus();
      limited.release();
      const errorResponse = await limitedResponse;
      assert.equal(errorResponse.status(), 429);
      assert.equal(await errorResponse.headerValue('retry-after'), String(retryAfter));
      await assertAccessibleStatus(labels.realtimeUnavailable);
      assert.ok(await refresh.isDisabled());
      assert.ok(await close.evaluate((button) => button === document.activeElement));
      assert.deepEqual(detailReads, [a.id, a.id]);
      assert.deepEqual(reads, limitedReads);
      await refresh.evaluate((button) => button.click());

      const closed = waitFor('browser-socket-close');
      const reconnectDuringLimit = waitFor('subscribe');
      const snapshotDuringLimit = waitFor('browser-socket-snapshot');
      limitedSocket.close(1012);
      await closed;
      // 재접속 지터의 상한까지 진행해도 조회 제한 시각보다 이르다.
      await page.clock.runFor(socketBackoff);
      const [reconnected] = await reconnectDuringLimit;
      await snapshotDuringLimit;
      const statusNotification = waitFor('browser-socket-conversation.status.changed');
      notify(reconnected, reply);
      notify(reconnected, reply);
      reconnected.send(
        JSON.stringify({
          type: 'conversation.status.changed',
          conversationId: a.id,
          status: 'HUMAN_ACTIVE',
          lastSeq: reply.seq,
        }),
      );
      await statusNotification;
      assert.deepEqual(
        subscriptions.map(([id, cursor]) => [id, cursor]),
        [1, 1, 1].map((cursor) => [a.id, cursor]),
      );
      assert.equal(new Set(subscriptions.map(([, , ticket]) => ticket)).size, 3);

      await page.clock.runFor(retryAfter * 1000 - socketBackoff - 1);
      await assertAccessibleStatus(labels.realtimeUnavailable);
      await assertAccessibleStatus(labels.waiting);
      assert.equal(await status(labels.connected).count(), 0);
      assert.equal(await agentNotice.count(), 0);
      assert.equal(await aiNotice.count(), 0);
      await assertHistory(initialHistory);
      assert.ok(await refresh.isDisabled());
      await refresh.evaluate((button) => button.click());
      assert.deepEqual(detailReads, [a.id, a.id]);
      assert.deepEqual(reads, limitedReads);
      assert.deepEqual(await page.evaluate(() => window.supportReadAttempts), attemptsDuringLimit);

      await page.clock.runFor(1);
      await assertAccessibleStatus(labels.connected);
      await assertAccessibleStatus(labels.newAgentReply);
      assert.equal(await agentNotice.count(), 1);
      await status(labels.realtimeUnavailable).waitFor({ state: 'hidden' });
      await assertHistory(a.history);
      assert.ok(await refresh.isEnabled());
      assert.deepEqual(detailReads, [a.id, a.id, a.id]);
      assert.deepEqual(reads, [...limitedReads, [a.id, 1], [a.id, 2]]);
      assert.deepEqual(await page.evaluate(() => window.supportReadAttempts), [
        ...attemptsDuringLimit,
        detailPath,
        historyPath + '1',
        historyPath + '2',
      ]);
      return;
    }

    if (onlineRecovery) {
      beforeClose.release();
      await status(labels.reconnecting).waitFor({ state: 'hidden' });
      await page.clock.pauseAt(new Date((await page.evaluate(() => Date.now())) + 3000));

      closeBeforeSnapshot = true;
      const initialClose = waitFor('browser-socket-close');
      old.close(1012);
      await initialClose;
      // 스냅숏을 받기 전에 닫히면 브라우저의 재시도 횟수가 초기화되지 않는다.
      for (const delay of [1500, 3000, 6000, 12_000]) {
        const subscription = waitFor('subscribe');
        const closed = waitFor('browser-socket-close');
        await page.clock.runFor(delay);
        await subscription;
        await closed;
      }
      await assertAccessibleStatus(labels.realtimeUnavailable);
      await page.clock.runFor(30_000);
      assert.equal(ticketRequests, 5);
      assert.equal(subscriptions.length, 5);

      closeBeforeSnapshot = false;
      const initialHistory = a.history.slice();
      const reply = addMessage(a, 'Agent reply recovered on network return');
      statuses.set(a.id, 'HUMAN_ACTIVE');
      const detailOffset = detailReads.length;
      const readOffset = reads.length;
      const firstHistoryFails = onlineRecovery === 'read-failure';
      const firstDetailFails = onlineRecovery === 'detail-failure';
      const firstReadFails = firstHistoryFails || firstDetailFails;
      const heldDetail = firstDetailFails ? holdRestRead(api + '/' + a.id, 503) : undefined;
      const firstDetailResponse = firstDetailFails ? detailResponse(page, a) : undefined;
      let recoveryRead = holdRead(a, 1, firstHistoryFails ? 503 : 200);
      const firstResponse = readResponse(page, a, 1);

      const assertPendingRecovery = async () => {
        await assertAccessibleStatus(labels.realtimeUnavailable);
        await assertAccessibleStatus(labels.waiting);
        await assertHistory(initialHistory);
        assert.equal(await agentNotice.count(), 0);
        assert.equal(await aiNotice.count(), 0);
        assert.equal(ticketRequests, 5);
        assert.equal(subscriptions.length, 5);
      };

      await page.evaluate(() => window.dispatchEvent(new Event('online')));
      await page.clock.runFor(1);
      await recoveryRead.started;
      if (heldDetail) await heldDetail.started;
      await assertPendingRecovery();

      if (firstReadFails) {
        recoveryRead.release();
        const initialResponse = await firstResponse;
        assert.equal(initialResponse.status(), firstHistoryFails ? 503 : 200);
        await initialResponse.finished();

        let retryDetail;
        if (heldDetail) {
          // 상세 오류로 이력 요청이 취소되기 전에 새 답장이 담긴 200을 브라우저에서 받는다.
          const { dataBody } = await initialResponse.json();
          assert.deepEqual(dataBody.messages, [reply]);
          assert.equal(dataBody.nextCursor, reply.seq);
          await assertPendingRecovery();

          heldDetail.release();
          const failure = await firstDetailResponse;
          assert.equal(failure.status(), 503);
          await failure.finished();
          retryDetail = detailResponse(page, a);
        }

        // 자동 재조회 응답을 보류해 실패 직후와 복구 전 사이에 이력과 구독이 바뀌었는지 확인한다.
        recoveryRead = holdRead(a, 1);
        await page.clock.resume();
        await recoveryRead.started;
        await page.clock.pauseAt(new Date((await page.evaluate(() => Date.now())) + 3000));
        if (retryDetail) {
          const recoveredDetail = await retryDetail;
          assert.equal(recoveredDetail.status(), 200);
          const { dataBody } = await recoveredDetail.json();
          assert.equal(dataBody.id, a.id);
          assert.equal(dataBody.status, 'HUMAN_ACTIVE');
        }
        await assertPendingRecovery();
        assert.deepEqual(reads.slice(readOffset), [
          [a.id, 1],
          [a.id, 1],
        ]);
      }

      const snapshotRead = holdRead(a, 2);
      const subscription = waitFor('subscribe');
      const snapshot = waitFor('browser-socket-snapshot');
      const confirmedResponse = firstReadFails ? readResponse(page, a, 1) : firstResponse;
      recoveryRead.release();
      assert.equal((await confirmedResponse).status(), 200);
      const [reconnected] = await subscription;
      await snapshot;
      assert.equal(ticketRequests, 6);
      assert.deepEqual(
        subscriptions.map(([id, cursor]) => [id, cursor]),
        [...Array.from({ length: 5 }, () => [a.id, 1]), [a.id, 2]],
      );
      assert.equal(new Set(subscriptions.map(([, , ticket]) => ticket)).size, 6);
      await page.clock.runFor(100);
      await snapshotRead.started;
      await assertAccessibleStatus(labels.reconnecting);

      snapshotRead.release();
      await status(labels.reconnecting).waitFor({ state: 'hidden' });
      assert.equal(await status(labels.realtimeUnavailable).count(), 0);
      await assertAccessibleStatus(labels.connected);
      await assertAccessibleStatus(labels.newAgentReply);
      assert.equal(await agentNotice.count(), 1);
      await assertHistory(a.history);
      if (firstReadFails) {
        const announcedReply = await agentNotice.elementHandle();
        const replayed = waitFor('browser-socket-message.created');
        const replayResponse = readResponse(page, a, 2);
        notify(reconnected, reply);
        await replayed;
        await page.clock.runFor(100);
        const confirmedReplay = await replayResponse;
        assert.equal(confirmedReplay.status(), 200);
        await confirmedReplay.finished();
        await assertHistory(a.history);
        assert.equal(await agentNotice.count(), 1);
        assert.ok(
          await agentNotice.evaluate((node, original) => node === original, announcedReply),
        );
        await announcedReply.dispose();
        assert.equal(ticketRequests, 6);
      }
      const recoveryCursors = firstReadFails ? [1, 1, 2, 2] : [1, 2];
      assert.deepEqual(
        detailReads.slice(detailOffset),
        recoveryCursors.map(() => a.id),
      );
      assert.deepEqual(
        reads.slice(readOffset),
        recoveryCursors.map((cursor) => [a.id, cursor]),
      );
      return;
    }

    // 기존 조회에 포함되지 않은 자동 답변 두 건을 재접속 REST에서 읽는다.
    const reconnect = waitFor('subscribe');
    const closed = once(old, 'close', { signal: AbortSignal.timeout(timeout) });
    addMessage(a, 'Automation completed before disconnect', 'AI');
    old.close(1012);
    await closed;
    addMessage(a, 'Automation completed during disconnect', 'AI');
    statuses.set(a.id, 'HUMAN_ACTIVE');
    const [reconnected] = await reconnect;
    await status(labels.waiting).waitFor();
    assert.equal(await status(labels.connected).count(), 0);
    assert.equal(await rows.count(), 1);
    assert.deepEqual(
      subscriptions.map(([id, cursor]) => [id, cursor]),
      [
        [a.id, 1],
        [a.id, 1],
      ],
    );
    assert.notEqual(subscriptions[0][2], subscriptions[1][2]);
    const pendingPage = holdRead(a, 2);
    const recoveredPage = readResponse(page, a, 2);
    beforeClose.release();
    await pendingPage.started;
    await assertAccessibleStatus(labels.waiting);
    assert.equal(await status(labels.connected).count(), 0);
    assert.equal(await aiNotice.count(), 0);
    assert.equal(await rows.count(), 1);
    pendingPage.release();
    assert.equal((await recoveredPage).status(), 200);
    await assertHistory(a.history);
    await assertAccessibleStatus(labels.connected);
    await assertAccessibleStatus(labels.newAiReply);
    assert.equal(await status(labels.waiting).count(), 0);
    assert.equal(await agentNotice.count(), 0);
    assert.deepEqual(reads.slice(0, 4), [
      [a.id, 0],
      [a.id, 1],
      [a.id, 1],
      [a.id, 2],
    ]);

    // 이미 표시한 알림이 중복 도착해도 현재 커서에서 읽고, 이력을 되풀이하지 않는다.
    const announcedAi = await aiNotice.elementHandle();
    const duplicate = readResponse(page, a, 3);
    const duplicateSnapshot = JSON.stringify({
      type: 'snapshot',
      afterSeq: 1,
      conversation: summary(a),
      messages: a.history.slice(1),
      truncated: false,
    });
    reconnected.send(duplicateSnapshot);
    reconnected.send(duplicateSnapshot);
    const duplicateResponse = await duplicate;
    assert.equal(duplicateResponse.status(), 200);
    await duplicateResponse.finished();
    await assertHistory(a.history);
    assert.equal(await agentNotice.count(), 0);
    assert.ok(await aiNotice.evaluate((node, original) => node === original, announcedAi));
    await announcedAi.dispose();

    const checking = status(labels.resume.checking);
    const retry = dialog.getByRole('button', { name: labels.retry, exact: true });
    const input = dialog.getByRole('textbox', { name: labels.message, exact: true });
    const focused = (element) => element.evaluate((node) => node === document.activeElement);
    await dialog.getByRole('button', { name: labels.size.label, exact: true }).press('Enter');
    assert.ok(await focused(input));
    // 헤드리스에서 탭의 수명 이벤트는 합성하고 모달 조작은 실제 키 입력으로 검증한다.
    await page.evaluate(() => window.dispatchEvent(new Event('blur')));
    await status(labels.resume.paused).waitFor();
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
    const failedResponse = readResponse(page, a, 3);
    failingRecheck.release();
    assert.equal((await failedResponse).status(), 503);
    await assertAccessibleStatus(labels.resume.failed);
    assert.equal(await rows.count(), 0);
    assert.equal(await agentNotice.count(), 0);
    assert.equal(await aiNotice.count(), 0);
    // 자동 재시도를 모두 실패시켜 Enter 없이도 조회가 시작되는 경로를 먼저 소진한다.
    for (const delay of [2000, 4000, 8000, 16000]) {
      const failure = holdRead(a, 3, 503);
      await page.clock.runFor(delay);
      await failure.started;
      await checking.waitFor();
      failure.release();
      await status(labels.resume.failed).waitFor();
    }
    const readsAfterFailures = reads.length;
    await page.clock.runFor(32000);
    assert.equal(reads.length, readsAfterFailures);

    const retryRead = holdRead(a, 3);
    await page.keyboard.press('Tab');
    assert.ok(await focused(retry));
    await page.keyboard.press('Enter');
    await page.clock.runFor(10);
    await retryRead.started;
    await checking.waitFor();
    assert.equal(await retry.count(), 0);
    assert.ok(await focused(close));
    await page.clock.resume();

    const resumed = waitFor('subscribe');
    retryRead.release();
    const [resumedSocket] = await resumed;
    await status(labels.resume.restored).waitFor();
    await status(labels.reconnecting).waitFor({ state: 'hidden' });
    await assertHistory(a.history);
    assert.ok(await focused(close));
    assert.equal(await input.inputValue(), labels.size.draft);
    assert.equal(await agentNotice.count(), 0);
    assert.equal(await aiNotice.count(), 0);

    // 공개 REST에 없는 SYSTEM 작성자는 소켓 알림만으로 이력이나 공지에 나타나지 않는다.
    const pendingUnconfirmedRead = holdRead(a, 3);
    const unconfirmedRead = readResponse(page, a, 3);
    const unconfirmed = 'Unconfirmed socket message';
    notify(resumedSocket, messageFor(a, unconfirmed, 'SYSTEM'));
    await pendingUnconfirmedRead.started;
    assert.equal(await dialog.getByText(unconfirmed, { exact: true }).count(), 0);
    pendingUnconfirmedRead.release();
    const unconfirmedResponse = await unconfirmedRead;
    assert.equal(unconfirmedResponse.status(), 200);
    await unconfirmedResponse.finished();
    await assertHistory(a.history);
    assert.equal(await dialog.getByText(unconfirmed, { exact: true }).count(), 0);
    assert.equal(await agentNotice.count(), 0);
    assert.equal(await aiNotice.count(), 0);

    await input.focus();
    const agentRead = readResponse(page, a, 3);
    notify(resumedSocket, addMessage(a, 'Reply from the assigned support agent'));
    assert.equal((await agentRead).status(), 200);
    await assertHistory(a.history);
    await assertAccessibleStatus(labels.newAgentReply);
    assert.equal(await aiNotice.count(), 0);
    assert.ok(await focused(input));
    assert.equal(await input.inputValue(), labels.size.draft);

    const recoveredHistory = a.history.slice();
    const late = holdRead(a, 4);
    const lateMessage = addMessage(a, 'Old member late reply');
    notify(resumedSocket, lateMessage);
    await late.started;
    await assertHistory(recoveredHistory);
    const orderLink = (scope) =>
      scope.getByRole('link', {
        name: labels.viewOrders + ' (' + labels.viewOrdersNewTab + ')',
        exact: true,
        includeHidden: true,
      });
    const draft = 'Synthetic draft for the first member';
    await input.fill(draft);
    await orderLink(dialog).waitFor();
    const oldReadCancelled = page.waitForEvent(
      'requestfailed',
      (req) => req.url() === origin + api + '/' + a.id + '/messages?cursor=4',
    );
    const oldSocketClosed = once(resumedSocket, 'close', {
      signal: AbortSignal.timeout(timeout),
    });
    let documentRequests = 0;
    const supportRequests = [];
    page.on('request', (req) => {
      if (req.isNavigationRequest() && req.frame() === page.mainFrame()) documentRequests += 1;
      const { pathname } = new URL(req.url());
      if (pathname === api || pathname.startsWith(api + '/')) {
        supportRequests.push({ method: req.method(), pathname });
      }
    });
    // 탭 비활성화에 의한 연결 종료를 로그아웃 정리로 잘못 세지 않는다.
    await page.evaluate(() => {
      const recordSuspension = () => performance.mark('support-observer-suspended');
      window.addEventListener('blur', recordSuspension);
      window.addEventListener('pagehide', recordSuspension);
      document.addEventListener('visibilitychange', () => {
        if (document.hidden || !document.hasFocus()) recordSuspension();
      });
    });
    const logoutStarted = waitFor('logout-started');
    const logoutResponse = authPage.waitForResponse(
      (res) => res.url() === origin + logoutPath && res.request().method() === 'POST',
    );
    assert.equal(resumedSocket.readyState, WebSocket.OPEN);
    await authPage.getByRole('button', { name: header.logout, exact: true }).click();
    await logoutStarted;

    const dialogInDom = page.getByRole('dialog', {
      name: labels.title,
      exact: true,
      includeHidden: true,
    });
    await dialogInDom.waitFor({ state: 'detached' });
    await oldSocketClosed;
    assert.match((await oldReadCancelled).failure().errorText, /ABORTED/);
    assert.equal(
      await page.evaluate(() => performance.getEntriesByName('support-observer-suspended').length),
      0,
    );
    assert.equal(await orderLink(page).count(), 0);
    const oldReads = reads.filter(([id]) => id === a.id).length;

    logout.resolve();
    const loggedOut = await logoutResponse;
    assert.equal(loggedOut.status(), 200);
    assert.equal((await loggedOut.json()).dataBody, null);
    assert.deepEqual(
      (await context.cookies(origin)).filter(({ name }) => name === 'cf_at' || name === 'cf_rt'),
      [],
    );
    const guestLink = (scope) =>
      scope.getByRole('link', { name: customerCare.signInForSupport, exact: true });
    await guestLink(page).waitFor();
    assert.equal(
      await guestLink(page).getAttribute('href'),
      prefix + '/login?next=%2Fcustomer-care',
    );
    assert.equal(await open.count(), 0);
    assert.equal(await dialogInDom.count(), 0);
    await authPage.waitForURL(origin + (prefix || '/'));
    assert.equal((await authPage.goto(careUrl)).status(), 200);
    await guestLink(authPage).click();
    await authPage.getByRole('textbox', { name: auth.login.email, exact: true }).fill(b.email);
    await authPage.getByLabel(auth.login.password, { exact: true }).fill(password);
    const [loggedIn] = await Promise.all([
      authPage.waitForResponse(
        (res) => res.url() === origin + loginPath && res.request().method() === 'POST',
      ),
      authPage.getByRole('button', { name: auth.login.submit, exact: true }).click(),
    ]);
    assert.equal(loggedIn.status(), 200);
    assert.equal((await loggedIn.json()).dataBody, null);
    await authPage.waitForURL(careUrl);
    await guestLink(page).waitFor({ state: 'detached' });
    await open.waitFor();
    assert.equal(await dialog.count(), 0);
    assert.equal(await orderLink(page).count(), 0);
    assert.equal(documentRequests, 0);
    assert.deepEqual(authCalls, [
      ['logout', a.id],
      ['login', b.id],
    ]);
    assert.deepEqual(supportRequests, []);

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
    assert.deepEqual(
      reads.find(([id]) => id === b.id),
      [b.id, 0],
    );
    await assertHistory(b.history);
    assert.equal(await input.inputValue(), '');
    await orderLink(dialog).waitFor();
    assert.equal(await orderLink(dialog).getAttribute('href'), prefix + '/mypage/orders');

    late.release();
    await late.settled;
    const staleFrame = { type: 'message.created', message: lateMessage };
    await assert.rejects(
      new Promise((accept, reject) => {
        resumedSocket.send(JSON.stringify(staleFrame), (error) => {
          if (error) reject(error);
          else accept();
        });
      }),
      /WebSocket is not open/,
    );
    assert.equal(await agentNotice.count(), 0);

    const activeRead = readResponse(page, b, 1);
    notify(current, addMessage(b, 'Second member live reply'));
    assert.equal((await activeRead).status(), 200);
    await assertHistory(b.history);
    await agentNotice.waitFor();
    assert.equal(await page.getByText(lateMessage.content, { exact: true }).count(), 0);
    assert.equal(reads.filter(([id]) => id === a.id).length, oldReads);
    const currentThreadPath = api + '/' + b.id;
    assert.ok(
      supportRequests.every(({ method, pathname }) =>
        pathname === api
          ? method === 'POST'
          : pathname === currentThreadPath || pathname.startsWith(currentThreadPath + '/'),
      ),
      JSON.stringify(supportRequests),
    );

    await input.fill('Unsaved synthetic draft');
    assert.ok(await focused(input));
    const endedRead = readResponse(page, b, 2);
    statuses.set(b.id, 'CLOSED');
    current.send(
      JSON.stringify({
        type: 'conversation.status.changed',
        conversationId: b.id,
        status: 'CLOSED',
        lastSeq: b.history.length,
      }),
    );
    assert.equal((await endedRead).status(), 200);
    await status(labels.ended).waitFor();
    await assertHistory(b.history);
    assert.equal(await input.count(), 0);
    assert.ok(await focused(close));

    addMessage(followup, 'New synthetic conversation', 'CUSTOMER');
    const startNew = dialog.getByRole('button', { name: labels.startNew, exact: true });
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
}

for (const [locale, dictionary] of Object.entries({ ko, en })) {
  test(locale + ' 회원 상담 작성자·이관·재연결과 계정 전환 격리', { timeout: 75_000 }, () =>
    verifyReconnect(locale, dictionary),
  );
  test(
    locale + ' 재접속 상담 조회가 Retry-After 이후 기존 커서에서 복구된다',
    { timeout: 60_000 },
    () => verifyReconnect(locale, dictionary, { readRetry: true }),
  );
  test(
    locale + ' 재접속 한도 소진 뒤 온라인 복귀에서 상담 이력과 연결 안내를 복구한다',
    { timeout: 60_000 },
    () => verifyReconnect(locale, dictionary, { onlineRecovery: 'success' }),
  );
  test(
    locale + ' 온라인 복귀 첫 조회가 503이면 기존 커서를 보존하고 재조회 후 다시 구독한다',
    { timeout: 60_000 },
    () => verifyReconnect(locale, dictionary, { onlineRecovery: 'read-failure' }),
  );
  test(
    locale + ' 온라인 복귀 첫 상세 조회가 503이면 성공한 이력만으로 답장과 연결을 갱신하지 않는다',
    { timeout: 60_000 },
    () => verifyReconnect(locale, dictionary, { onlineRecovery: 'detail-failure' }),
  );
  test(
    locale + ' 첫 스트림 티켓 요청이 503이면 재시도 성공 후 기존 커서로 한 번만 구독한다',
    { timeout: 60_000 },
    () => verifyReconnect(locale, dictionary, { ticketRetry: true }),
  );
  test(
    locale + ' 작성 중인 자동 답변을 완성 답변 하나로 바꾸고 상담원이 받으면 지운다',
    { timeout: 60_000 },
    () => verifyReconnect(locale, dictionary, { answerStream: true }),
  );
  test(
    locale + ' 전송 중 탭을 벗어나면 안내하고 같은 내용을 다시 보내 한 건으로 이어 간다',
    { timeout: 60_000 },
    () => verifyReconnect(locale, dictionary, { interruptedSend: true }),
  );
}
