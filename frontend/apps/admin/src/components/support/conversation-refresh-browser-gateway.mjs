import { once } from 'node:events';
import { createServer } from 'node:http';

export const LOOPBACK = '127.0.0.1';
export const CONVERSATION_ID = '473';
export const CONVERSATIONS_PATH = '/api/v1/admin/support/conversations';
export const DETAIL_PATH = `${CONVERSATIONS_PATH}/${CONVERSATION_ID}`;
export const INBOX_TARGET = `${CONVERSATIONS_PATH}?status=WAITING_AGENT&page=0&size=20`;
export const OPERATOR_ID = '101';
export const OPERATOR_HEADER = 'x-cf-support-operator';

function operatorToken(role) {
  const claims = Buffer.from(JSON.stringify({ sub: OPERATOR_ID, role })).toString('base64url');
  return `synthetic.${claims}.unsigned-fixture`;
}

export function operatorCookie(origin, role = 'STAFF') {
  return {
    url: origin,
    name: 'cf_admin_at',
    value: operatorToken(role),
    httpOnly: true,
    sameSite: 'Lax',
  };
}

export function messagesTarget(cursor, conversationId = CONVERSATION_ID) {
  return `${CONVERSATIONS_PATH}/${conversationId}/messages?cursor=${cursor}&size=20`;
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

export function handoffDetail(id, { reason, actorType, requestedAt, assigneeMemberId = null }) {
  const waiting = metadata('WAITING_AGENT', '상담원 대기');
  const status = assigneeMemberId ? detail.conversation.status : waiting;
  const handoff = {
    kind: metadata('HANDOFF_REQUESTED', '상담원 연결 요청'),
    fromStatus: metadata('AI_ACTIVE', 'AI 상담 중'),
    toStatus: waiting,
    actorType: metadata(...actorType),
    assigneeMemberId: null,
    reason: metadata(...reason),
    occurredAt: requestedAt,
  };
  return {
    conversation: {
      ...detail.conversation,
      id,
      assigneeMemberId,
      status,
      handoffReason: handoff.reason,
      handoffRequestedAt: requestedAt,
      messageCount: 2,
    },
    events: assigneeMemberId
      ? [
          handoff,
          {
            kind: metadata('ASSIGNED', '상담원 배정'),
            fromStatus: waiting,
            toStatus: status,
            actorType: metadata('ADMIN', '운영자'),
            assigneeMemberId,
            reason: null,
            occurredAt: '2026-01-01T00:00:10Z',
          },
        ]
      : [handoff],
  };
}

export function messagePage(cursor, entries, nextCursor, lastSeq = nextCursor) {
  return {
    cursor,
    dataBody: {
      messages: entries.map(([seq, content, author = ['CUSTOMER', '고객']]) => ({
        id: String(500 + seq),
        seq,
        authorType: metadata(...author),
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

const NOTIFICATIONS_PATH = '/api/v1/admin/notifications';
export const MINE_TARGET = `${CONVERSATIONS_PATH}?status=HUMAN_ACTIVE&assignee=ME&page=0&size=20`;

function listPage(contents) {
  return {
    contents,
    page: 0,
    size: 20,
    totalElements: contents.length,
    totalPages: contents.length ? 1 : 0,
  };
}

const EMPTY_LIST = { contents: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };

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
    const validRole = ['STAFF', 'MANAGER', 'OWNER'].find(
      (role) => headers.authorization === `Bearer ${operatorToken(role)}`,
    );
    // AI 답변(#472)은 화면이 메시지와 따로 읽는다. 메시지 응답 순서를 쓰지 않게 상담 조회 기록 밖에서 빈 페이지로 답한다.
    if (
      method === 'GET' &&
      validRole &&
      target?.startsWith(`${CONVERSATIONS_PATH}/`) &&
      target.split('?')[0].endsWith('/ai-answers')
    ) {
      const cursor = Number(new URL(target, 'http://fixture').searchParams.get('cursor'));
      return respond(res, { dataBody: { answers: [], hasNext: false, nextCursor: cursor } });
    }
    if (scenario?.handoff && validRole && target?.startsWith(NOTIFICATIONS_PATH)) {
      const { handoff } = scenario;
      if (method === 'GET' && target === `${NOTIFICATIONS_PATH}/stream`) {
        res.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-store' });
        res.write(': connected\n\n');
        handoff.stream = res;
        handoff.connected.resolve();
        return;
      }
      if (method === 'GET' && target === `${NOTIFICATIONS_PATH}/unread-count`) {
        return respond(res, {
          dataBody: { count: Number(Boolean(handoff.notice && !handoff.notice.read)) },
        });
      }
      if (method === 'GET' && target === `${NOTIFICATIONS_PATH}?page=0&size=20`) {
        return respond(res, { dataBody: listPage(handoff.notice ? [handoff.notice] : []) });
      }
      if (
        method === 'POST' &&
        handoff.notice &&
        target === `${NOTIFICATIONS_PATH}/${handoff.notice.notificationId}/read`
      ) {
        handoff.notice.read = true;
        return respond(res, { dataBody: handoff.notice });
      }
    }
    if (
      scenario?.guideLists &&
      method === 'GET' &&
      validRole &&
      ['/api/v1/admin/members', '/api/v1/admin/support/knowledge'].includes(target?.split('?')[0])
    ) {
      return respond(res, { dataBody: EMPTY_LIST });
    }
    if (!scenario || !target?.startsWith(CONVERSATIONS_PATH)) {
      return respond(res, { status: 404, code: 'SUPPORT_FIXTURE_NOT_FOUND' });
    }

    // 본문 삭제 보류는 상세가 따로 읽는다. 메시지 응답 순서를 쓰지 않게 상담 조회 기록 밖에서 답한다.
    const hold = /^\/([^/?]+)\/retention-holds$/.exec(target.slice(CONVERSATIONS_PATH.length));
    if (method === 'GET' && validRole && hold) {
      return respond(res, {
        dataBody: { conversationId: hold[1], contentErased: false, activeHold: null, holds: [] },
      });
    }

    const operator = validRole ? OPERATOR_ID : null;
    scenario.requests.push({
      method,
      target,
      operator,
      cookie: headers.cookie ?? null,
      guard: headers[OPERATOR_HEADER] ?? null,
    });
    if (!operator) return respond(res, { status: 401, code: 'SECURITY_001' });
    if (scenario.handoff) {
      const { handoff, details } = scenario;
      if (handoff.denied) return respond(res, { status: 403, code: 'SECURITY_005' });
      if (method === 'POST' && target.endsWith('/assign')) {
        if (validRole === 'STAFF') return respond(res, { status: 403, code: 'SECURITY_005' });
        const path = target.slice(0, -'/assign'.length);
        const current = details.get(path);
        if (!current) return respond(res, { status: 404, code: 'SUPPORT_010' });
        if (current.conversation.status.code !== 'WAITING_AGENT') {
          return respond(res, { status: 409, code: 'SUPPORT_021' });
        }
        const assigned = handoff.accepted.get(path);
        if (!assigned)
          return respond(res, { status: 500, code: 'SUPPORT_FIXTURE_UNEXPECTED_ASSIGN' });
        details.set(path, assigned);
        return respond(res, { dataBody: assigned });
      }
      if (
        method === 'GET' &&
        !scenario.lists.has(target) &&
        target.startsWith(`${CONVERSATIONS_PATH}?`)
      ) {
        const contents = Array.from(details.values(), (entry) => entry.conversation);
        if (target === INBOX_TARGET) {
          return respond(res, {
            dataBody: listPage(contents.filter((row) => row.status.code === 'WAITING_AGENT')),
          });
        }
        if (target === MINE_TARGET) {
          return respond(res, {
            dataBody: listPage(contents.filter((row) => row.assigneeMemberId === OPERATOR_ID)),
          });
        }
        if (target === `${CONVERSATIONS_PATH}?status=HUMAN_ACTIVE&page=0&size=20`) {
          return respond(res, {
            dataBody: listPage(contents.filter((row) => row.status.code === 'HUMAN_ACTIVE')),
          });
        }
        if (target.startsWith(`${INBOX_TARGET}&waitMaxMinutes=5&waitAsOf=`)) {
          return respond(res, { dataBody: EMPTY_LIST });
        }
      }
    }
    if (method !== 'GET') return respond(res, { status: 405, code: 'SUPPORT_FIXTURE_GET_ONLY' });
    if (target === INBOX_TARGET && scenario.inbox) {
      return respond(res, {
        dataBody: {
          contents: scenario.inbox,
          page: 0,
          size: 20,
          totalElements: scenario.inbox.length,
          totalPages: 1,
        },
      });
    }

    const requestedDetail = scenario.details.get(target);
    if (requestedDetail) return respond(res, { dataBody: requestedDetail });

    const listQueue = scenario.lists.get(target);
    const plan = (listQueue ?? scenario.pages).shift();
    if (!plan || (!listQueue && target !== messagesTarget(plan.cursor, plan.conversationId))) {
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
    use(pages, { conversations = [detail], inbox, guideLists = false, lists = new Map() } = {}) {
      const details = new Map(
        conversations.map((entry) => [`${CONVERSATIONS_PATH}/${entry.conversation.id}`, entry]),
      );
      scenario = { pages: [...pages], details, inbox, guideLists, lists, requests: [] };
      return scenario;
    },
    handoff(pages, conversations, accepted, lists) {
      const current = this.use(pages, { conversations, lists });
      const handoff = {
        accepted: new Map(
          accepted.map((entry) => [`${CONVERSATIONS_PATH}/${entry.conversation.id}`, entry]),
        ),
        denied: false,
        connected: Promise.withResolvers(),
        notice: null,
        stream: null,
        publish(notice) {
          this.notice = notice;
          this.stream.write(`event: notification\ndata: ${JSON.stringify(notice)}\n\n`);
        },
      };
      current.handoff = handoff;
      return current;
    },
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}
