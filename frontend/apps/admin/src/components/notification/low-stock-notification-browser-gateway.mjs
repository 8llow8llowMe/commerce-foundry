import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const LOOPBACK = '127.0.0.1';
export const STOCKS_HREF = '/stocks';
export const JOB_HREF = '/jobs/4611686018427387902';
export const PRODUCT_ID = '4611686018427387903';
export const PRODUCT_NAME = '브라우저 검증용 상품';
export const INVALID_EVENT_TITLE = '잘못된 스트림 알림';
export const UNSAFE_LINK_TITLE = '사용할 수 없는 알림 링크';

const CREATED_AT = '2026-11-23T22:30:00Z';
export const LOW_STOCK = {
  notificationId: '4611686018427387906',
  kind: { code: 'LOW_STOCK', name: '재고', description: '재고를 확인할 일이 생겼습니다.' },
  severity: { code: 'WARNING', name: '주의', description: '곧 처리하는 편이 좋습니다.' },
  title: '품절 임박 상품 옵션 2개가 새로 생겼습니다. 재고를 확인해 주세요.',
  linkPath: '/admin/stocks',
  read: false,
  createdAt: CREATED_AT,
};

export const COMPLETED_JOB = {
  notificationId: '4611686018427387905',
  kind: { code: 'JOB_SUCCEEDED', name: '작업 완료', description: '백그라운드 작업이 끝났습니다.' },
  severity: { code: 'INFO', name: '안내', description: '확인하면 됩니다.' },
  title: '작업이 끝났습니다',
  linkPath: '/admin' + JOB_HREF,
  read: true,
  createdAt: '2026-11-23T22:29:00Z',
};

const UNSAFE_LINK = {
  ...LOW_STOCK,
  notificationId: '4611686018427387907',
  title: UNSAFE_LINK_TITLE,
  linkPath: 'https://example.invalid/inventory',
};

const NOTIFICATIONS = '/api/v1/admin/notifications';
export const API = {
  list: NOTIFICATIONS + '?page=0&size=20',
  unread: NOTIFICATIONS + '/unread-count',
  stream: NOTIFICATIONS + '/stream',
  read: NOTIFICATIONS + '/' + LOW_STOCK.notificationId + '/read',
  products: '/api/v1/admin/products?sortType=NEWEST&page=0&size=20',
  onboarding: '/api/v1/admin/onboarding/me',
};

const ACTIVE = { code: 'ON_SALE', name: '판매중', description: '판매 중인 상품입니다.' };
const PRODUCT = {
  productId: PRODUCT_ID,
  name: PRODUCT_NAME,
  thumbnailUrl: null,
  salePrice: { amount: 10_000, currency: 'KRW' },
  listPrice: null,
  saleStatus: ACTIVE,
  visible: true,
  availability: ACTIVE,
  skuCount: 2,
  updatedAt: CREATED_AT,
};

function firstPage(contents) {
  return {
    contents,
    page: 0,
    size: 20,
    totalElements: contents.length,
    totalPages: contents.length ? 1 : 0,
  };
}

function json(response, status, dataHeader, dataBody) {
  response.writeHead(status, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
  response.end(JSON.stringify({ dataHeader, dataBody }));
}

function success(response, dataBody) {
  json(
    response,
    200,
    { success: true, resultCode: null, resultMessage: null, fieldErrors: null },
    dataBody,
  );
}

function forbidden(response) {
  json(
    response,
    403,
    {
      success: false,
      resultCode: 'SECURITY_005',
      resultMessage: '접근 권한이 없습니다.',
      fieldErrors: null,
    },
    null,
  );
}

export async function startLowStockNotificationGateway(role) {
  // The fixture supplies synthetic claims to Next and checks that the BFF uses a bearer.
  const claims = Buffer.from(JSON.stringify({ sub: '501', role })).toString('base64url');
  const token = ['e30', claims, `fixture-${randomUUID()}`].join('.');
  const operator = role === 'ADMIN' || role === 'OWNER';
  const streamReady = Promise.withResolvers();
  const pendingDenials = new Set();
  const traffic = [];
  const problems = [];
  let stream;
  let denyReads = false;
  let unreadNotice = null;

  const server = createServer((request, response) => {
    const endpoint = `${request.method} ${request.url}`;
    traffic.push(endpoint);
    try {
      assert.ok(request.headers.authorization === `Bearer ${token}`, endpoint + ': missing bearer');
      assert.equal(request.headers.cookie, undefined, endpoint + ': forwarded cookie');
      switch (endpoint) {
        case `GET ${API.list}`:
          if (!operator) break;
          return success(
            response,
            firstPage(unreadNotice ? [unreadNotice, COMPLETED_JOB] : [COMPLETED_JOB]),
          );
        case `GET ${API.unread}`:
          if (!operator) break;
          return success(response, { count: unreadNotice?.read === false ? 1 : 0 });
        case `GET ${API.stream}`:
          assert.equal(stream, undefined, 'Expected a single SSE stream');
          assert.equal(request.headers.accept, 'text/event-stream');
          stream = response;
          streamReady.resolve();
          if (!operator) return;
          response.writeHead(200, {
            'Content-Type': 'text/event-stream',
            'Cache-Control': 'no-cache',
          });
          response.write(': heartbeat\n\n');
          return;
        case `POST ${API.read}`:
          assert.ok(operator && unreadNotice === LOW_STOCK, 'Expected a single low-stock read');
          unreadNotice = { ...LOW_STOCK, read: true };
          return success(response, unreadNotice);
        case `GET ${API.products}`:
          assert.ok(operator && unreadNotice?.notificationId === LOW_STOCK.notificationId);
          return success(response, firstPage([PRODUCT]));
        case `GET ${API.onboarding}`:
          if (!operator) return forbidden(response);
          return success(response, {
            tours: [
              ['console', 1],
              ['stocks', 1],
            ].map(([guideKey, guideVersion]) => ({
              guideKey,
              guideVersion,
              status: { code: 'COMPLETED', name: '완료', description: '' },
              currentStep: null,
              finishedAt: CREATED_AT,
            })),
            tasks: [],
          });
        default:
          assert.fail(`Unexpected gateway request: ${endpoint}`);
      }

      if (denyReads) return forbidden(response);
      pendingDenials.add(response);
      response.once('close', () => pendingDenials.delete(response));
    } catch (cause) {
      problems.push(cause.message);
      response.writeHead(500).end();
    }
  });
  server.listen(0, LOOPBACK);
  await once(server, 'listening');

  function writeNotification(item) {
    assert.ok(operator && stream && !stream.destroyed);
    stream.write(`event: notification\ndata: ${JSON.stringify(item)}\n\n`);
  }

  return {
    origin: `http://${LOOPBACK}:${server.address().port}`,
    token,
    traffic,
    emitLowStock() {
      assert.equal(unreadNotice, null);
      unreadNotice = LOW_STOCK;
      writeNotification(LOW_STOCK);
    },
    emitMalformed() {
      assert.equal(unreadNotice, null);
      unreadNotice = UNSAFE_LINK;
      writeNotification({ ...LOW_STOCK, notificationId: 123, title: INVALID_EVENT_TITLE });
    },
    async rejectStream() {
      assert.equal(operator, false);
      await streamReady.promise;
      forbidden(stream);
    },
    releaseDeniedReads() {
      assert.ok(!operator && stream?.writableEnded);
      denyReads = true;
      for (const response of pendingDenials) forbidden(response);
      pendingDenials.clear();
    },
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
      assert.deepEqual(problems, [], 'Fixture rejected unexpected gateway traffic');
    },
  };
}
