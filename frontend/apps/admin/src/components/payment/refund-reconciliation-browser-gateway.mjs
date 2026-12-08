import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const LOOPBACK = '127.0.0.1';
export const PAGE_PATH = '/payments/refund-reconciliations';
export const READ_PATH = '/api/v1/admin/claims/manual-refund-reconciliations';

const observed = {
  firstObservedAt: '2026-01-02T01:00:00Z',
  lastObservedAt: '2026-01-02T01:05:00Z',
};
const pendingReason = {
  code: 'PENDING',
  name: '클레임 환불 반영 대기',
  description: '합성 관측의 클레임 환불 반영을 기다리고 있습니다.',
};

export const PERMANENT = {
  ...observed,
  claimId: '9007199254740999',
  paymentId: '9007199254741999',
  orderId: '9007199254742999',
  reason: {
    code: 'PERMANENT_DIVERGENCE',
    name: '거절한 취소에 환불 기록',
    description: '합성 결제 원장과 거절된 클레임의 기록이 갈라졌습니다.',
  },
};
export const UNLINKED = {
  ...observed,
  claimId: '9007199254740998',
  paymentId: '9007199254741998',
  orderId: null,
  reason: {
    code: 'CORRELATION_ERROR',
    name: '환불 기록 연결 확인 필요',
    description: '이 합성 관측의 주문 연결을 확인하지 못했습니다.',
  },
};
const pending = Array.from({ length: 19 }, (_, index) => ({
  ...observed,
  claimId: String(9_100_020 - index),
  paymentId: String(9_110_020 - index),
  orderId: String(9_120_020 - index),
  reason: pendingReason,
}));
export const FIRST_PENDING = pending[0];
const observations = [PERMANENT, UNLINKED, ...pending];
const notifications = '/api/v1/admin/notifications';

function respond(res, status, dataBody = null, resultCode = null) {
  res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  res.end(
    JSON.stringify({
      dataHeader: { success: status < 400, resultCode, resultMessage: null, fieldErrors: null },
      dataBody,
    }),
  );
}

export async function startReconciliationGateway() {
  const sessions = new Map();
  const unexpected = [];
  const server = createServer((req, res) => {
    // Chromium 프로세스의 백그라운드 연결도 들어올 수 있으므로 프록시 요청은 중계 없이 거절한다.
    // 페이지가 시작한 요청의 origin과 메서드는 브라우저 컨텍스트에서 별도로 검증한다.
    if (!req.url?.startsWith('/')) {
      return respond(res, 403);
    }
    const url = new URL(req.url, 'http://127.0.0.1');
    const target = `${req.method} ${url.pathname}`;
    if (req.method !== 'GET') {
      unexpected.push(target);
      return respond(res, 405);
    }
    if (url.pathname === '/actuator/health') {
      res.writeHead(200, { 'content-type': 'application/json' });
      return res.end(JSON.stringify({ status: 'UP' }));
    }

    try {
      const session = sessions.get(req.headers.authorization);
      assert.ok(session, `${target}: 합성 Bearer 인증이 필요합니다.`);
      assert.ok(req.headers.cookie === undefined, `${target}: 쿠키가 게이트웨이로 전달됐습니다.`);
      switch (url.pathname) {
        case READ_PATH: {
          const page = url.searchParams.get('page');
          assert.ok(page === '0' || page === '1', `${target}: 예상한 페이지 범위를 벗어났습니다.`);
          assert.deepEqual([...url.searchParams].sort(), [
            ['page', page],
            ['size', '20'],
          ]);
          const pageNumber = Number(page);
          const snapshot = session.snapshots?.[session.reads.length];
          if (session.snapshots) {
            assert.equal(pageNumber, 0);
            assert.ok(snapshot, `${target}: 준비한 관측 응답을 모두 사용했습니다.`);
          }
          const status = session.mayRead ? (snapshot?.status ?? 200) : 403;
          session.reads.push({ method: req.method, page: pageNumber, status });
          if (status === 403) return respond(res, status, null, 'SECURITY_005');
          if (status === 503) return respond(res, status, null, 'ORDER_064');

          const visible = snapshot?.items ?? observations;
          return respond(res, 200, {
            contents: visible.slice(pageNumber * 20, (pageNumber + 1) * 20),
            page: pageNumber,
            size: 20,
            totalElements: visible.length,
            totalPages: Math.ceil(visible.length / 20),
          });
        }
        case '/api/v1/admin/onboarding/me':
          return respond(res, 200, {
            tours: [
              {
                guideKey: 'console',
                guideVersion: 1,
                status: { code: 'COMPLETED', name: '완료' },
                currentStep: null,
                finishedAt: observed.lastObservedAt,
              },
            ],
            tasks: [],
          });
        case `${notifications}/unread-count`:
          return respond(res, 200, { count: 0 });
        case notifications:
          return respond(res, 200, {
            contents: [],
            page: 0,
            size: 20,
            totalElements: 0,
            totalPages: 0,
          });
        case `${notifications}/stream`:
          res.writeHead(200, {
            'content-type': 'text/event-stream',
            'cache-control': 'no-store',
          });
          res.write(': synthetic heartbeat\n\n');
          return;
        default:
          assert.fail(`예상하지 않은 합성 요청 ${target}`);
      }
    } catch (cause) {
      unexpected.push(cause.message);
      respond(res, 500);
    }
  });
  server.on('connect', (_request, socket) => socket.destroy());
  server.listen(0, LOOPBACK);
  await once(server, 'listening');
  return {
    origin: `http://${LOOPBACK}:${server.address().port}`,
    unexpected,
    createSession(role, mayRead = role === 'OWNER', snapshots) {
      const claims = Buffer.from(JSON.stringify({ sub: String(91001 + sessions.size), role }));
      const token = `synthetic.${claims.toString('base64url')}.unsigned-fixture`;
      const session = { token, mayRead, snapshots, reads: [] };
      sessions.set(`Bearer ${token}`, session);
      return session;
    },
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}
