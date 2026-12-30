import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const LOOPBACK = '127.0.0.1';
export const CONVERSATION_ID = '1234567890123456789';
export const DETAIL_PATH = `/api/v1/admin/support/conversations/${CONVERSATION_ID}`;
export const MESSAGES_PATH = `${DETAIL_PATH}/messages`;
export const HOLDS_PATH = `${DETAIL_PATH}/retention-holds`;
export const OPERATOR_ID = '1234567890123456791';
export const OTHER_OPERATOR_ID = '1234567890123456792';
export const INITIAL_MESSAGE = '합성 고객 문의입니다.';

function operatorToken(role) {
  const claims = Buffer.from(JSON.stringify({ sub: OPERATOR_ID, role })).toString('base64url');
  return `synthetic.${claims}.unsigned-fixture`;
}

export function operatorCookie(origin, role) {
  return {
    url: origin,
    name: 'cf_admin_at',
    value: operatorToken(role),
    httpOnly: true,
    sameSite: 'Lax',
  };
}

const metadata = (code, name, description = name) => ({ code, name, description });
const HOLD_REASONS = {
  CUSTOMER_DISPUTE: metadata(
    'CUSTOMER_DISPUTE',
    '고객 분쟁',
    '고객과 다투는 중이라 상담 내용을 근거로 남깁니다.',
  ),
  PAYMENT_DISPUTE: metadata('PAYMENT_DISPUTE', '결제 분쟁'),
};
const RELEASE_REASONS = {
  REASON_ENDED: metadata('REASON_ENDED', '보류 사유 종료'),
  PLACED_BY_MISTAKE: metadata('PLACED_BY_MISTAKE', '잘못 등록'),
};

/** 다른 운영자가 걸었다가 푼 이전 보류 */
export const PREVIOUS_HOLD = {
  holdId: '1234567890123456700',
  reason: HOLD_REASONS.PAYMENT_DISPUTE,
  placedByMemberId: OTHER_OPERATOR_ID,
  placedAt: '2026-01-01T00:00:00Z',
  release: {
    reason: RELEASE_REASONS.PLACED_BY_MISTAKE,
    releasedByMemberId: OTHER_OPERATOR_ID,
    releasedAt: '2026-01-02T00:00:00Z',
  },
};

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

function createScenario({ holds = [], holdsUnavailable = false } = {}) {
  let history = [...holds];
  const messages = [
    { id: '501', seq: 1, authorType: metadata('CUSTOMER', '고객'), content: INITIAL_MESSAGE },
  ];
  const writes = [];
  const holdBody = () => ({
    conversationId: CONVERSATION_ID,
    contentErased: false,
    activeHold: history.find((hold) => !hold.release) ?? null,
    holds: history,
  });

  return {
    /** 게이트웨이에 닿은 쓰기 */
    writes,
    async serve(req, res) {
      const { method } = req;
      const { pathname, searchParams } = new URL(req.url, `http://${LOOPBACK}`);
      const role = ['STAFF', 'MANAGER'].find(
        (candidate) => req.headers.authorization === `Bearer ${operatorToken(candidate)}`,
      );
      if (!role) return respond(res, null, 401, 'SECURITY_001');
      const body = method === 'POST' ? await readBody(req) : null;
      if (body) {
        writes.push({ pathname, body });
        if (role === 'STAFF') return respond(res, null, 403, 'SECURITY_005');
      }
      if (pathname.startsWith(HOLDS_PATH) && holdsUnavailable) {
        return respond(res, null, 500, 'COMMON_000');
      }

      const active = history.find((hold) => !hold.release);
      switch (`${method} ${pathname}`) {
        case `GET ${DETAIL_PATH}`:
          return respond(res, {
            conversation: {
              id: CONVERSATION_ID,
              status: metadata('HUMAN_ACTIVE', '상담 중'),
              locale: metadata('KO', '한국어'),
              customerType: metadata('MEMBER', '회원'),
              memberId: '201',
              assigneeMemberId: OPERATOR_ID,
              handoffReason: null,
              handoffRequestedAt: null,
              messageCount: messages.length,
            },
            events: [],
          });
        case `GET ${MESSAGES_PATH}`: {
          const cursor = Number(searchParams.get('cursor'));
          const lastSeq = messages.at(-1).seq;
          return respond(res, {
            messages: messages.filter(({ seq }) => seq > cursor),
            hasNext: false,
            nextCursor: Math.max(cursor, lastSeq),
            lastSeq,
          });
        }
        case `POST ${MESSAGES_PATH}`: {
          const seq = messages.length + 1;
          const reply = {
            id: String(500 + seq),
            seq,
            authorType: metadata('AGENT', '상담원'),
            content: body.content,
          };
          messages.push(reply);
          return respond(res, reply);
        }
        case `GET ${HOLDS_PATH}`:
          return respond(res, holdBody());
        case `POST ${HOLDS_PATH}`:
          if (active) return respond(res, null, 409, 'SUPPORT_032');
          history = [
            {
              holdId: `12345678901234568${10 + history.length}`,
              reason: HOLD_REASONS[body.reason],
              placedByMemberId: OPERATOR_ID,
              placedAt: '2026-02-01T00:00:00Z',
              release: null,
            },
            ...history,
          ];
          return respond(res, holdBody(), 201);
        case `POST ${HOLDS_PATH}/${active?.holdId}/release`: {
          const release = {
            reason: RELEASE_REASONS[body.reason],
            releasedByMemberId: OPERATOR_ID,
            releasedAt: '2026-02-02T00:00:00Z',
          };
          history = history.map((hold) => (hold === active ? { ...hold, release } : hold));
          return respond(res, holdBody());
        }
        default:
          // AI 답변(#472)은 꺼진 기능으로 답한다
          return respond(res, null, 404, 'SUPPORT_FIXTURE_NOT_FOUND');
      }
    },
  };
}

export async function startHoldGateway() {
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
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}
