import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const SOLD_DATE = '2026-11-29';
export const RESOLVED_AT = '2026-11-30T02:00:00Z';
export const DAYS_PATH = '/api/v1/admin/settlements';
export const MISMATCHES_PATH = `${DAYS_PATH}/mismatches`;
export const RESOLVE_PATH = `${MISMATCHES_PATH}/101/resolve`;
export const CONFLICT_MESSAGE =
  '다른 곳에서 먼저 바뀐 정산 불일치입니다. 목록을 새로고침한 뒤 다시 확인해 주세요.';

const NOTIFICATIONS_PATH = '/api/v1/admin/notifications';
const money = (amount) => ({ amount, currency: 'KRW' });
const metadata = (code, name) => ({ code, name, description: '' });

const day = {
  soldDate: SOLD_DATE,
  status: metadata('RECONCILED', '대사 완료'),
  pgAmountTotal: money(30_000),
  feeTotal: money(900),
  payOutTotal: money(29_100),
  itemCount: 3,
  mismatchCount: 1,
  collectedAt: '2026-11-30T01:00:00Z',
  reconciledAt: '2026-11-30T01:10:00Z',
};
const openRow = {
  mismatchId: '101',
  soldDate: SOLD_DATE,
  paymentKey: 'fixture2***',
  paymentId: '55',
  type: metadata('AMOUNT', '승인 금액 불일치'),
  status: metadata('OPEN', '미해결'),
  expected: money(12_000),
  actual: money(11_500),
  detectedAt: '2026-11-30T01:10:00Z',
  resolvedAt: null,
  resolution: null,
  resolutionNote: null,
};

function json(response, status, body) {
  response.writeHead(status, {
    'Content-Type': 'application/json',
    'Cache-Control': 'no-store',
  });
  response.end(JSON.stringify(body));
}

function ok(response, dataBody) {
  json(response, 200, { dataHeader: { success: true }, dataBody });
}

function failure(response, status, resultCode, resultMessage) {
  json(response, status, {
    dataHeader: { success: false, resultCode, resultMessage, fieldErrors: null },
    dataBody: null,
  });
}

function page(contents) {
  return {
    contents,
    page: 0,
    size: 20,
    totalElements: contents.length,
    totalPages: contents.length ? 1 : 0,
  };
}

function assertQuery(url, expected) {
  assert.deepEqual([...url.searchParams].sort(), Object.entries(expected).sort());
}

/** Serve only the browser scenarios and the console shell's background reads. */
export async function startSettlementGateway() {
  const sessions = new Map();
  const problems = [];
  const server = createServer((request, response) => {
    void serve(request, response).catch((cause) => {
      problems.push(cause.message);
      response.writeHead(500).end();
    });
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const origin = `http://127.0.0.1:${server.address().port}`;

  async function serve(request, response) {
    const url = new URL(request.url, origin);
    const endpoint = `${request.method} ${url.pathname}`;
    if (endpoint === 'GET /actuator/health') {
      return json(response, 200, { status: 'UP' });
    }

    const session = sessions.get(request.headers.authorization);
    assert.ok(session, `${endpoint}: expected the synthetic session's Bearer header from the BFF`);
    assert.equal(request.headers.cookie, undefined, `${endpoint}: proxy forwarded a cookie`);
    const dates = { from: SOLD_DATE, to: SOLD_DATE };
    switch (endpoint) {
      case `GET ${DAYS_PATH}`:
        assertQuery(url, dates);
        session.reads.push({ path: DAYS_PATH });
        return ok(response, [day]);
      case `GET ${MISMATCHES_PATH}`:
        assertQuery(url, { ...dates, page: '0', size: '20' });
        session.reads.push({ path: MISMATCHES_PATH, row: session.row });
        return ok(response, page([session.row]));
      case `POST ${RESOLVE_PATH}`:
        assertQuery(url, {});
        return resolve(request, response, session);
      case 'GET /api/v1/admin/onboarding/me':
        return ok(response, {
          tours: [
            {
              guideKey: 'console',
              guideVersion: 1,
              status: metadata('COMPLETED', '완료'),
              currentStep: null,
              finishedAt: '2026-11-30T01:00:00Z',
            },
          ],
          tasks: [],
        });
      case `GET ${NOTIFICATIONS_PATH}/unread-count`:
        return ok(response, { count: 0 });
      case `GET ${NOTIFICATIONS_PATH}`:
        return ok(response, page([]));
      case `GET ${NOTIFICATIONS_PATH}/stream`:
        response.writeHead(200, {
          'Content-Type': 'text/event-stream',
          'Cache-Control': 'no-store',
        });
        response.write(': fixture\n\n');
        return;
      default:
        assert.fail(`Unexpected fixture request: ${endpoint}`);
    }
  }

  async function resolve(request, response, session) {
    const attempt = {};
    session.attempts.push(attempt);
    assert.equal(session.attempts.length, 1, 'The browser replayed the resolve request');
    assert.match(request.headers['content-type'] ?? '', /^application\/json\b/);
    assert.equal(request.headers['idempotency-key'], undefined);
    const revision = session.revision;
    let body = '';
    for await (const chunk of request) body += chunk;
    attempt.body = JSON.parse(body);
    session.received.resolve();
    await session.reply.promise;

    if (!session.canWrite) {
      attempt.status = 403;
      return failure(response, attempt.status, 'SECURITY_005', '쓰기 권한이 없습니다.');
    }
    if (session.revision !== revision) {
      attempt.status = 409;
      return failure(response, attempt.status, 'SETTLEMENT_007', CONFLICT_MESSAGE);
    }
    assert.equal(session.row.status.code, 'OPEN');
    session.save(attempt.body.reason, 'requester');
    attempt.status = 200;
    return ok(response, session.row);
  }

  function createSession({ canWrite = true } = {}) {
    // Unsigned test data for Next's UI role hint. The gateway independently gates writes.
    const claims = Buffer.from(JSON.stringify({ sub: '501', role: 'OWNER' })).toString('base64url');
    const token = `e30.${claims}.fixture-${randomUUID()}`;
    const session = {
      token,
      canWrite,
      received: Promise.withResolvers(),
      reply: Promise.withResolvers(),
      row: openRow,
      revision: 0,
      reads: [],
      attempts: [],
      writes: [],
      save(note, actor) {
        session.row = {
          ...session.row,
          status: metadata('RESOLVED', '해결'),
          resolvedAt: RESOLVED_AT,
          resolution: metadata('MANUAL', '직접 확인 후 해소'),
          resolutionNote: note,
        };
        session.revision += 1;
        session.writes.push({ actor, note });
      },
    };
    sessions.set(`Bearer ${token}`, session);
    return session;
  }

  return {
    origin,
    createSession,
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
      assert.deepEqual(problems, [], 'Fixture rejected unexpected gateway traffic');
    },
  };
}
