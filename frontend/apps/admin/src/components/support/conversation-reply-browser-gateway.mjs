import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const LOOPBACK = '127.0.0.1';
export const CONVERSATION_ID = '473';
export const DETAIL_PATH = `/api/v1/admin/support/conversations/${CONVERSATION_ID}`;
export const MESSAGES_PATH = DETAIL_PATH + '/messages';
export const ASSIGN_PATH = DETAIL_PATH + '/assign';
export const OPERATOR_HEADER = 'x-cf-support-operator';

export const FIRST_OPERATOR = '101';
export const SECOND_OPERATOR = '102';
export const INITIAL_MESSAGE = '합성 고객 문의입니다.';
export const NEW_MESSAGE = '합성 고객이 추가로 남긴 내용입니다.';
export const REPLY_KEY = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

function syntheticToken(id) {
  const role = id === SECOND_OPERATOR ? 'ADMIN' : 'MANAGER';
  const claims = Buffer.from(JSON.stringify({ sub: id, role })).toString('base64url');
  return `synthetic.${claims}.unsigned-fixture`;
}

export function operatorCookie(origin, id) {
  return {
    url: origin,
    name: 'cf_admin_at',
    value: syntheticToken(id),
    httpOnly: true,
    sameSite: 'Lax',
  };
}

const metadata = (code, name) => ({ code, name, description: name });
const humanActive = metadata('HUMAN_ACTIVE', '상담 중');
const customer = metadata('CUSTOMER', '고객');
const agent = metadata('AGENT', '상담원');

function respond(res, dataBody, status = 200, resultCode = null) {
  const dataHeader = {
    success: status < 400,
    resultCode,
    resultMessage: resultCode,
    fieldErrors: null,
  };
  res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  res.end(JSON.stringify({ dataHeader, dataBody }));
}

async function readBody(req) {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  return JSON.parse(Buffer.concat(chunks).toString('utf8'));
}

function createScenario({ holdReply = false, firstCanManage = true } = {}) {
  const replyArrived = Promise.withResolvers();
  const release = Promise.withResolvers();
  const requests = [];
  const history = [{ id: '501', seq: 1, authorType: customer, content: INITIAL_MESSAGE }];
  // 쓰기가 거부돼도 MANAGER 쿠키의 화면용 역할 힌트는 그대로다.
  const operators = new Map([
    [FIRST_OPERATOR, { canManage: firstCanManage }],
    [SECOND_OPERATOR, { canManage: true }],
  ]);
  const events = [];
  let assignee = FIRST_OPERATOR;

  function detail() {
    return {
      conversation: {
        id: CONVERSATION_ID,
        status: humanActive,
        locale: metadata('KO', '한국어'),
        customerType: metadata('MEMBER', '회원'),
        memberId: '201',
        assigneeMemberId: assignee,
        handoffReason: null,
        handoffRequestedAt: null,
        messageCount: history.length,
      },
      events,
    };
  }

  return {
    requests,
    replyArrived: replyArrived.promise,
    releaseReply: release.resolve,
    addCustomerMessage() {
      history.push({ id: '502', seq: 2, authorType: customer, content: NEW_MESSAGE });
    },
    async serve(req, res) {
      const { pathname, searchParams } = new URL(req.url, `http://${LOOPBACK}`);
      const actor = [FIRST_OPERATOR, SECOND_OPERATOR].find(
        (id) => req.headers.authorization === `Bearer ${syntheticToken(id)}`,
      );
      if (!actor) return respond(res, null, 401, 'SECURITY_001');

      const operator = operators.get(actor);
      const method = req.method;
      switch (`${method} ${pathname}`) {
        case `GET ${DETAIL_PATH}`:
          requests.push({ method, pathname, actor, assignee });
          return respond(res, detail());
        case `GET ${MESSAGES_PATH}`: {
          const cursor = Number(searchParams.get('cursor'));
          const lastSeq = history.at(-1).seq;
          requests.push({ method, pathname, actor, cursor, lastSeq });
          return respond(res, {
            messages: history.filter((message) => message.seq > cursor),
            hasNext: false,
            nextCursor: Math.max(cursor, lastSeq),
            lastSeq,
          });
        }
        case `POST ${ASSIGN_PATH}`: {
          const body = await readBody(req);
          requests.push({ method, pathname, actor, body });
          if (!operator.canManage) return respond(res, null, 403, 'SECURITY_005');
          const { assigneeMemberId } = body;
          if (!operators.get(assigneeMemberId)?.canManage)
            return respond(res, null, 400, 'SUPPORT_024');
          assignee = assigneeMemberId;
          events.push({
            kind: metadata('ASSIGNED', '담당 배정'),
            fromStatus: humanActive,
            toStatus: humanActive,
            actorType: metadata('ADMIN', '운영자'),
            actorMemberId: actor,
            assigneeMemberId,
            reason: null,
            occurredAt: '2026-01-01T00:00:00Z',
          });
          return respond(res, detail());
        }
        case `POST ${MESSAGES_PATH}`: {
          const body = await readBody(req);
          const key = req.headers['idempotency-key'];
          requests.push({ method, pathname, actor, body, key });
          replyArrived.resolve();
          if (holdReply) await release.promise;
          if (!operator.canManage) return respond(res, null, 403, 'SECURITY_005');
          if (!key || !REPLY_KEY.test(key)) return respond(res, null, 400, 'SUPPORT_112');
          if (assignee !== actor) return respond(res, null, 409, 'SUPPORT_023');

          const seq = history.length + 1;
          const reply = { id: String(500 + seq), seq, authorType: agent, content: body.content };
          history.push(reply);
          return respond(res, reply);
        }
        default:
          return respond(res, null, 404, 'SUPPORT_FIXTURE_NOT_FOUND');
      }
    },
  };
}

export async function startReplyGateway() {
  let scenario;
  const server = createServer((req, res) => {
    if (req.method === 'GET' && req.url === '/api/v1/admin/onboarding/me') {
      return respond(res, {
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
      });
    }
    if (!req.url?.startsWith(DETAIL_PATH)) {
      return respond(res, null, 404, 'SUPPORT_FIXTURE_NOT_FOUND');
    }
    assert.ok(scenario, '합성 상담을 먼저 설정해야 합니다.');
    void scenario.serve(req, res).catch((error) => {
      console.error(error);
      respond(res, null, 500, 'SUPPORT_FIXTURE_ERROR');
    });
  });
  server.listen(0, LOOPBACK);
  await once(server, 'listening');

  return {
    origin: `http://${LOOPBACK}:${server.address().port}`,
    use(options) {
      scenario = createScenario(options);
      return scenario;
    },
    async close() {
      scenario?.releaseReply();
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}
