import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { once } from 'node:events';
import { createServer, request } from 'node:http';
import { createRequire } from 'node:module';
import {
  ASSIGN_PATH,
  CONVERSATION_ID,
  DETAIL_PATH,
  FIRST_OPERATOR,
  MESSAGES_PATH,
  OPERATOR_HEADER,
  REPLY_KEY,
  operatorCookie,
} from '../../apps/admin/src/components/support/conversation-reply-browser-gateway.mjs';

const { WebSocketServer } = createRequire(import.meta.url)('ws');
export const HOST = 'localhost';
export const MEMBER_TOKEN = 'synthetic-roundtrip-member';
export const MEMBER_ID = '201';
export const MEMBER_API = '/api/v1/support/conversations';
export const MEMBER_DETAIL = MEMBER_API + '/' + CONVERSATION_ID;
export const MEMBER_MESSAGES = MEMBER_DETAIL + '/messages';
export const HANDOFF_PATH = MEMBER_DETAIL + '/handoff';
export const ADMIN_API = '/api/v1/admin/support/conversations';
export const STREAM_PATH = '/ws/v1/support';
export {
  ASSIGN_PATH,
  CONVERSATION_ID,
  FIRST_OPERATOR,
  MESSAGES_PATH,
  OPERATOR_HEADER,
  REPLY_KEY,
  operatorCookie,
};

const TICKET_PATH = MEMBER_DETAIL + '/stream-tickets';
const requestedAt = '2026-12-01T00:00:00Z';
const role = (code, name, description = name) => ({ code, name, description });
const states = {
  AI_ACTIVE: role('AI_ACTIVE', 'AI 상담 중', 'AI 가 답하고 있는 대화입니다.'),
  WAITING_AGENT: role('WAITING_AGENT', '상담원 대기', '고객이 상담원 연결을 기다리고 있습니다.'),
  HUMAN_ACTIVE: role('HUMAN_ACTIVE', '상담원 상담 중', '담당 상담원이 응대하고 있습니다.'),
};
const authors = { CUSTOMER: role('CUSTOMER', '고객'), AGENT: role('AGENT', '상담원') };
const customer = role('CUSTOMER', '회원 고객');
const reason = role('CUSTOMER_REQUEST', '고객 요청');
const profile = {
  storeName: 'Synthetic store',
  companyName: 'Synthetic company',
  representativeName: 'Synthetic',
  countryCode: 'KR',
  businessRegistrationNumber: '000-00-00000',
  address: 'Synthetic address',
  customerServiceEmail: 'support@example.test',
};

export async function listen(server) {
  server.listen(0, HOST);
  await once(server, 'listening');
  return 'http://' + HOST + ':' + server.address().port;
}

async function closeServer(server) {
  const closed = once(server, 'close');
  server.close();
  server.closeAllConnections();
  await closed;
}

function send(res, dataBody, status = 200) {
  if (res.destroyed) return;
  res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  res.end(JSON.stringify({ dataHeader: { success: status < 400 }, dataBody }));
}

async function readBody(req) {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  const text = Buffer.concat(chunks).toString('utf8');
  return text ? JSON.parse(text) : null;
}

function adminMessage({ id, seq, authorType, content }) {
  return { id, seq, authorType: authors[authorType], content };
}

export async function startMemberSupportFixture({ storedLocale } = {}) {
  const history = [];
  const events = [];
  const writes = [];
  const savedWrites = new Map();
  const tickets = new Map();
  const subscriptions = [];
  const errors = [];
  const wss = new WebSocketServer({ noServer: true });
  let latestSocket;
  let ticketCount = 0;
  let status = storedLocale ? 'HUMAN_ACTIVE' : undefined;
  let locale = storedLocale;
  let heldRead;
  let heldTicket;
  let receiptLoss;
  let edge;
  let reconnect;
  const operatorToken = operatorCookie('http://localhost', FIRST_OPERATOR).value;

  const conversation = () => ({
    id: CONVERSATION_ID,
    locale,
    channel: 'WEB',
    status,
    lastSeq: history.length,
  });
  const summary = () => ({
    id: CONVERSATION_ID,
    status: states[status],
    locale: locale === 'EN' ? role('EN', '영어') : role('KO', '한국어'),
    customerType: customer,
    memberId: MEMBER_ID,
    assigneeMemberId: status === 'HUMAN_ACTIVE' ? FIRST_OPERATOR : null,
    handoffReason: events.length ? reason : null,
    handoffRequestedAt: events.length ? requestedAt : null,
    messageCount: history.length,
  });

  function push(frame) {
    for (const socket of wss.clients) {
      if (socket.readyState === 1) socket.send(JSON.stringify(frame));
    }
  }

  function move(next, kind, actorType, actorId) {
    events.push({
      kind: kind === 'ASSIGNED' ? role(kind, '상담원 배정') : role(kind, '상담원 연결 요청'),
      fromStatus: states[status],
      toStatus: states[next],
      actorType: actorType === 'ADMIN' ? role(actorType, '운영자') : customer,
      actorMemberId: actorId,
      assigneeMemberId: next === 'HUMAN_ACTIVE' ? FIRST_OPERATOR : null,
      reason: next === 'WAITING_AGENT' ? reason : null,
      occurredAt: next === 'WAITING_AGENT' ? requestedAt : '2026-12-01T00:00:01Z',
    });
    status = next;
    push({
      type: 'conversation.status.changed',
      conversationId: CONVERSATION_ID,
      status,
      lastSeq: history.length,
    });
  }

  async function record(req, pathname, actor) {
    const body = await readBody(req);
    const key = req.headers['idempotency-key'] ?? null;
    writes.push({ pathname, actor, body, key });
    return { body, key };
  }

  function holdResponse() {
    const requested = Promise.withResolvers();
    const release = Promise.withResolvers();
    return { requested: requested.promise, markRequested: requested.resolve, release };
  }

  function storeMessage(authorType, content) {
    const seq = history.length + 1;
    const message = {
      id: String(500 + seq),
      conversationId: CONVERSATION_ID,
      seq,
      authorType,
      status: 'COMPLETED',
      content,
    };
    history.push(message);
    return message;
  }

  async function append(req, res, pathname, actor, authorType) {
    const { body, key } = await record(req, pathname, actor);
    assert.equal(typeof body?.content, 'string');
    assert.deepEqual(
      body,
      authorType === 'CUSTOMER'
        ? { content: body.content, includeFaqAnswer: true }
        : { content: body.content },
    );
    assert.match(key ?? '', REPLY_KEY);
    const saved = savedWrites.get(key);
    if (saved) {
      assert.equal(saved.actor, actor);
      assert.equal(saved.message.authorType, authorType);
      assert.equal(saved.message.content, body.content);
      return send(res, authorType === 'CUSTOMER' ? saved.message : adminMessage(saved.message));
    }
    const message = storeMessage(authorType, body.content);
    savedWrites.set(key, { actor, message });
    if (authorType === 'CUSTOMER' && receiptLoss) {
      receiptLoss.stored.resolve();
      await receiptLoss.disconnect.promise;
      receiptLoss = undefined;
      // 저장은 성공했지만 접수 응답과 실시간 알림을 모두 놓친 상황을 재현한다.
      res.destroy();
      return;
    }
    send(res, authorType === 'CUSTOMER' ? message : adminMessage(message));
    push({ type: 'message.created', message });
  }

  async function readMessages(url, res, actor) {
    const cursor = Number(url.searchParams.get('cursor') ?? '0');
    assert.ok(Number.isSafeInteger(cursor) && cursor >= 0 && cursor <= history.length);
    const lastSeq = history.length;
    const messages = history.filter(({ seq }) => seq > cursor).slice(0, 20);
    const nextCursor = messages.at(-1)?.seq ?? cursor;
    if (actor === MEMBER_ID && heldRead?.cursor === cursor) {
      const gate = heldRead;
      gate.markRequested();
      await gate.release.promise;
      heldRead = undefined;
    }
    if (
      actor === MEMBER_ID &&
      reconnect &&
      subscriptions.length === 2 &&
      cursor === reconnect.cursor
    ) {
      reconnect.historyRequested.resolve();
      await reconnect.allowHistory.promise;
    }
    send(res, {
      messages: actor === MEMBER_ID ? messages : messages.map(adminMessage),
      hasNext: nextCursor < lastSeq,
      nextCursor,
      lastSeq,
    });
  }

  async function serve(req, res) {
    const url = new URL(req.url, 'http://' + HOST);
    const { pathname } = url;
    const method = req.method + ' ' + pathname;
    if (method === 'GET /api/v1/store/profile') return send(res, profile);
    const memberPath = pathname === MEMBER_API || pathname.startsWith(MEMBER_API + '/');
    const adminPath = pathname === ADMIN_API || pathname.startsWith(ADMIN_API + '/');
    const onboarding = method === 'GET /api/v1/admin/onboarding/me';
    if (!memberPath && !adminPath && !onboarding) return send(res, null, 404);
    assert.equal(req.headers.cookie, undefined);
    assert.equal(req.headers[OPERATOR_HEADER], undefined);
    const token = memberPath ? MEMBER_TOKEN : operatorToken;
    assert.equal(req.headers.authorization, 'Bearer ' + token);
    const actor = memberPath ? MEMBER_ID : FIRST_OPERATOR;

    switch (method) {
      case 'GET /api/v1/admin/onboarding/me':
        return send(res, {
          tours: [{ guideKey: 'console', guideVersion: 1, status: role('COMPLETED', '완료') }],
          tasks: [],
        });
      case 'POST ' + MEMBER_API: {
        const opened = await record(req, pathname, actor);
        const requestedLocale = opened.body?.locale;
        assert.ok(requestedLocale === 'EN' || requestedLocale === 'KO');
        assert.deepEqual(opened.body, { locale: requestedLocale });
        locale ??= requestedLocale;
        assert.equal(opened.key, null);
        status ??= 'AI_ACTIVE';
        return send(res, conversation());
      }
      case 'GET ' + MEMBER_DETAIL:
        return send(res, conversation());
      case 'POST ' + MEMBER_MESSAGES:
        assert.equal(status, 'AI_ACTIVE');
        return append(req, res, pathname, actor, 'CUSTOMER');
      case 'GET ' + MEMBER_MESSAGES:
      case 'GET ' + MESSAGES_PATH:
        return readMessages(url, res, actor);
      case 'POST ' + HANDOFF_PATH:
        assert.deepEqual(await record(req, pathname, actor), { body: null, key: null });
        assert.equal(status, 'AI_ACTIVE');
        move('WAITING_AGENT', 'HANDOFF_REQUESTED', 'CUSTOMER', actor);
        return send(res, conversation());
      case 'GET ' + ADMIN_API: {
        assert.deepEqual(Object.fromEntries(url.searchParams), {
          status: 'WAITING_AGENT',
          page: '0',
          size: '20',
        });
        const contents = status === 'WAITING_AGENT' ? [summary()] : [];
        return send(res, {
          contents,
          page: 0,
          size: 20,
          totalPages: contents.length,
          totalElements: contents.length,
        });
      }
      case 'GET ' + DETAIL_PATH:
        return send(res, { conversation: summary(), events });
      case 'POST ' + ASSIGN_PATH:
        assert.deepEqual(await record(req, pathname, actor), { body: null, key: null });
        assert.equal(status, 'WAITING_AGENT');
        move('HUMAN_ACTIVE', 'ASSIGNED', 'ADMIN', actor);
        return send(res, { conversation: summary(), events });
      case 'POST ' + MESSAGES_PATH:
        assert.equal(status, 'HUMAN_ACTIVE');
        return append(req, res, pathname, actor, 'AGENT');
      case 'POST ' + TICKET_PATH: {
        if (heldTicket) {
          const gate = heldTicket;
          gate.markRequested();
          await gate.release.promise;
          heldTicket = undefined;
        }
        if (reconnect) {
          reconnect.ticketRequested.resolve();
          await reconnect.allowTicket.promise;
        }
        const ticket = randomBytes(32).toString('base64url');
        tickets.set(ticket, ++ticketCount);
        return send(res, { ticket, path: STREAM_PATH, expiresInSeconds: 60 });
      }
      default:
        return send(res, null, 404);
    }
  }

  const gateway = createServer((req, res) => {
    void serve(req, res).catch((error) => {
      // Retain the failed assertion for the runner without printing synthetic tokens or tickets.
      errors.push(error);
      send(res, null, 500);
    });
  });
  const origin = await listen(gateway);

  return {
    origin,
    history,
    writes,
    subscriptions,
    errors,
    storeMessage,
    holdMemberRead(cursor) {
      assert.equal(heldRead, undefined);
      heldRead = { ...holdResponse(), cursor };
      return { requested: heldRead.requested, release: heldRead.release.resolve };
    },
    holdMemberTicket() {
      assert.equal(heldTicket, undefined);
      heldTicket = holdResponse();
      return { requested: heldTicket.requested, release: heldTicket.release.resolve };
    },
    async memberOrigin(nextOrigin) {
      const next = new URL(nextOrigin);
      edge = createServer((req, res) => {
        const upstream = request(
          {
            hostname: next.hostname,
            port: next.port,
            path: req.url,
            method: req.method,
            headers: req.headers,
          },
          (result) => {
            res.writeHead(result.statusCode, result.headers);
            result.pipe(res);
          },
        );
        upstream.on('error', () => {
          if (!res.headersSent && !res.destroyed) send(res, null, 502);
        });
        res.once('close', () => upstream.destroy());
        req.pipe(upstream);
      });
      const frontOrigin = await listen(edge);
      edge.on('upgrade', (req, socket, head) => {
        const url = new URL(req.url, frontOrigin);
        const ticket = url.searchParams.get('ticket');
        const ticketNumber = tickets.get(ticket);
        if (url.pathname !== STREAM_PATH || req.headers.origin !== frontOrigin || !ticketNumber) {
          socket.destroy();
          return;
        }
        tickets.delete(ticket);
        wss.handleUpgrade(req, socket, head, (ws) => {
          latestSocket = ws;
          ws.on('message', (data) => {
            let frame;
            try {
              frame = JSON.parse(data.toString());
            } catch {
              errors.push(new Error('Invalid support WebSocket JSON'));
              ws.close(1003);
              return;
            }
            const { type, afterSeq } = frame ?? {};
            if (type === 'ping') {
              ws.send(JSON.stringify({ type: 'pong' }));
              return;
            }
            if (
              type !== 'subscribe' ||
              !Number.isSafeInteger(afterSeq) ||
              afterSeq < 0 ||
              afterSeq > history.length
            ) {
              ws.close(1003);
              return;
            }
            subscriptions.push({ ticketNumber, afterSeq });
            ws.send(
              JSON.stringify({
                type: 'snapshot',
                afterSeq,
                conversation: conversation(),
                messages: history.filter(({ seq }) => seq > afterSeq),
                truncated: false,
              }),
            );
          });
        });
      });
      return frontOrigin;
    },
    loseNextMemberReceipt() {
      assert.equal(receiptLoss, undefined);
      receiptLoss = { stored: Promise.withResolvers(), disconnect: Promise.withResolvers() };
      return { stored: receiptLoss.stored.promise, disconnect: receiptLoss.disconnect.resolve };
    },
    async interrupt(cursor = 1) {
      reconnect = {
        cursor,
        ticketRequested: Promise.withResolvers(),
        allowTicket: Promise.withResolvers(),
        historyRequested: Promise.withResolvers(),
        allowHistory: Promise.withResolvers(),
      };
      const closed = once(latestSocket, 'close');
      latestSocket.close(1012);
      await closed;
      return {
        ticketRequested: reconnect.ticketRequested.promise,
        releaseTicket: reconnect.allowTicket.resolve,
        historyRequested: reconnect.historyRequested.promise,
        releaseHistory: reconnect.allowHistory.resolve,
      };
    },
    async close() {
      heldRead?.release.resolve();
      heldTicket?.release.resolve();
      receiptLoss?.disconnect.resolve();
      reconnect?.allowTicket.resolve();
      reconnect?.allowHistory.resolve();
      for (const socket of wss.clients) socket.terminate();
      await new Promise((resolve) => wss.close(resolve));
      if (edge) await closeServer(edge);
      await closeServer(gateway);
    },
  };
}
