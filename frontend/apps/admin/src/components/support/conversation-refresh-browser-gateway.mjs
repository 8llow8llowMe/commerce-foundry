import { once } from 'node:events';
import { createServer } from 'node:http';

export const LOOPBACK = '127.0.0.1';
export const CONVERSATION_ID = '473';
export const CONVERSATIONS_PATH = '/api/v1/admin/support/conversations';
export const DETAIL_PATH = `${CONVERSATIONS_PATH}/${CONVERSATION_ID}`;
export const OPERATOR_ID = '101';
export const OPERATOR_HEADER = 'x-cf-support-operator';

const claims = Buffer.from(JSON.stringify({ sub: OPERATOR_ID, role: 'STAFF' })).toString(
  'base64url',
);
const token = `synthetic.${claims}.unsigned-fixture`;

export function operatorCookie(origin) {
  return { url: origin, name: 'cf_admin_at', value: token, httpOnly: true, sameSite: 'Lax' };
}

export function messagesTarget(cursor) {
  return `${DETAIL_PATH}/messages?cursor=${cursor}&size=20`;
}

const metadata = (code, name) => ({ code, name, description: name });
const detail = {
  conversation: {
    id: CONVERSATION_ID,
    status: metadata('HUMAN_ACTIVE', '상담 중'),
    locale: metadata('KO', '한국어'),
    customerType: metadata('MEMBER', '회원'),
    memberId: '201',
    assigneeMemberId: OPERATOR_ID,
    handoffReason: null,
    handoffRequestedAt: null,
    messageCount: 1,
  },
  events: [],
};

export function messagePage(cursor, entries, nextCursor, lastSeq = nextCursor) {
  return {
    cursor,
    dataBody: {
      messages: entries.map(([seq, content]) => ({
        id: String(500 + seq),
        seq,
        authorType: metadata('CUSTOMER', '고객'),
        content,
      })),
      hasNext: nextCursor < lastSeq,
      nextCursor,
      lastSeq,
    },
  };
}

function respond(res, { dataBody = null, status = 200, code = null, headers } = {}) {
  const dataHeader = {
    success: status < 400,
    resultCode: code,
    resultMessage: code,
    fieldErrors: null,
  };
  res.writeHead(status, {
    'content-type': 'application/json',
    'cache-control': 'no-store',
    ...headers,
  });
  res.end(JSON.stringify({ dataHeader, dataBody }));
}

export function holdResponse(plan) {
  const arrived = Promise.withResolvers();
  const release = Promise.withResolvers();
  const finished = Promise.withResolvers();
  return {
    ...plan,
    arrived: arrived.promise,
    release: release.resolve,
    finished: finished.promise,
    async send(res) {
      arrived.resolve();
      await release.promise;
      res.once('finish', () => finished.resolve(res.statusCode));
      respond(res, plan);
    },
  };
}

export async function startRefreshGateway() {
  let scenario;
  const server = createServer((req, res) => {
    const { method, url: target, headers } = req;
    if (method === 'GET' && target === '/api/v1/admin/onboarding/me') {
      return respond(res, {
        dataBody: {
          tours: [
            {
              guideKey: 'console',
              guideVersion: 1,
              status: metadata('COMPLETED', '완료'),
              currentStep: null,
              finishedAt: '2026-01-01T00:00:00Z',
            },
          ],
          tasks: [],
        },
      });
    }
    if (!scenario || !target?.startsWith(CONVERSATIONS_PATH)) {
      return respond(res, { status: 404, code: 'SUPPORT_FIXTURE_NOT_FOUND' });
    }

    const operator = headers.authorization === `Bearer ${token}` ? OPERATOR_ID : null;
    scenario.requests.push({
      method,
      target,
      operator,
      cookie: headers.cookie ?? null,
      guard: headers[OPERATOR_HEADER] ?? null,
    });
    if (!operator) return respond(res, { status: 401, code: 'SECURITY_001' });
    if (method !== 'GET') return respond(res, { status: 405, code: 'SUPPORT_FIXTURE_GET_ONLY' });
    if (target === DETAIL_PATH) return respond(res, { dataBody: detail });

    const plan = scenario.pages.shift();
    if (!plan || target !== messagesTarget(plan.cursor)) {
      return respond(res, { status: 500, code: 'SUPPORT_FIXTURE_UNEXPECTED_READ' });
    }
    if (plan.send) {
      void plan.send(res);
      return;
    }
    respond(res, plan);
  });

  const listening = once(server, 'listening');
  server.listen(0, LOOPBACK);
  await listening;
  return {
    origin: `http://${LOOPBACK}:${server.address().port}`,
    use(pages) {
      scenario = { pages: [...pages], requests: [] };
      return scenario;
    },
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}
