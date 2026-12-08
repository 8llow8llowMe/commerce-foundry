import assert from 'node:assert/strict';
import { randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const LOOPBACK = '127.0.0.1';
export const ORDERS = '/api/v1/admin/orders';
export const CONVERSATIONS = '/api/v1/admin/support/conversations';
export const LOW_STOCK = '/api/v1/admin/stocks/low';
export const REORDER = '/api/v1/admin/stocks/reorder-suggestions';

const createdAt = '2026-12-01T00:00:00Z';
const code = (value, name) => ({ code: value, name, description: '' });

function orders(status, name, firstId, count) {
  return Array.from({ length: count }, (_, index) => ({
    orderId: String(firstId - index),
    memberId: '501',
    status: code(status, name),
    orderName: `합성 ${name} 주문 ${index + 1}`,
    totalAmount: 10_000,
    currency: 'KRW',
    recipientName: '테*트',
    createdAt,
    paymentDueAt: '2026-12-01T00:30:00Z',
  }));
}

export const paidOrders = orders('PAID', '결제 완료', 902, 2);
export const preparingOrders = orders('PREPARING', '상품 준비중', 913, 3);
export const waitingConversations = Array.from({ length: 4 }, (_, index) => ({
  id: String(924 - index),
  status: code('WAITING_AGENT', '상담원 대기'),
  locale: code('KO', '한국어'),
  customerType: code('CUSTOMER', '회원 고객'),
  memberId: '501',
  assigneeMemberId: null,
  handoffReason: code('CUSTOMER_REQUEST', '고객 요청'),
  handoffRequestedAt: createdAt,
  messageCount: 1,
}));
const onSale = code('ON_SALE', '판매 중');
export const lowStocks = Array.from({ length: 5 }, (_, index) => ({
  skuId: String(931 + index),
  productId: String(941 + index),
  productName: `합성 재고 상품 ${index + 1}`,
  optionValueKey: '',
  availableQuantity: index,
  thresholdQuantity: 5,
  productVisible: true,
  productSaleStatus: onSale,
  skuSaleStatus: onSale,
  policyUpdatedAt: createdAt,
}));

function pageOf(rows, params) {
  const page = Number(params.get('page') ?? 0);
  const size = Number(params.get('size') ?? 20);
  return {
    contents: rows.slice(page * size, (page + 1) * size),
    page,
    size,
    totalElements: rows.length,
    totalPages: Math.ceil(rows.length / size),
  };
}

const errors = {
  401: 'SECURITY_001',
  403: 'SECURITY_005',
  503: 'GATEWAY_002',
};

function json(response, status, body) {
  response.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  response.end(JSON.stringify(body));
}

function envelope(response, status, body) {
  json(response, status, {
    dataHeader: {
      success: status === 200,
      resultCode: errors[status] ?? null,
      resultMessage: status === 200 ? null : 'Synthetic gateway response',
      fieldErrors: null,
    },
    dataBody: status === 200 ? body : null,
  });
}

export async function startOperationalLinksGateway() {
  const tokens = new Map(
    ['ADMIN', 'OWNER', 'MANAGER', 'STAFF'].map((role) => {
      const claims = Buffer.from(JSON.stringify({ sub: '501', role })).toString('base64url');
      return [role, `e30.${claims}.fixture-${randomUUID()}`];
    }),
  );
  const roleByBearer = new Map([...tokens].map(([role, token]) => [`Bearer ${token}`, role]));
  const reads = [];
  const problems = [];
  let scenarios = {};

  const server = createServer((request, response) => {
    const url = new URL(request.url, `http://${LOOPBACK}`);
    const { pathname, searchParams } = url;
    const label = `${request.method} ${pathname}${url.search}`;
    const role = roleByBearer.get(request.headers.authorization);
    const ok = (body) => envelope(response, 200, body);

    function operationalRead(task, rows) {
      const scenario = scenarios[task];
      const sizeOne = searchParams.get('size') === '1';
      const status =
        task === 'lowStock' && role === 'STAFF'
          ? 403
          : sizeOne && typeof scenario === 'number'
            ? scenario
            : 200;
      const body = pageOf(scenario === 'zero' ? [] : rows, searchParams);
      if (sizeOne && scenario === 'partial') delete body.totalElements;
      reads.push({ url, status, role });
      envelope(response, status, body);
    }

    try {
      assert.equal(request.method, 'GET', label);
      if (pathname === '/actuator/health') return json(response, 200, { status: 'UP' });
      assert.ok(role, `Missing synthetic operator bearer for ${label}`);
      assert.equal(request.headers.cookie, undefined, `Unexpected cookie for ${label}`);

      switch (pathname) {
        case ORDERS: {
          const status = searchParams.get('status');
          if (status === 'PAID') return operationalRead('paid', paidOrders);
          if (status === 'PREPARING') return operationalRead('preparing', preparingOrders);
          assert.ok(!status && searchParams.has('from'), label);
          return ok(pageOf([], searchParams));
        }
        case CONVERSATIONS:
          return operationalRead('handoff', waitingConversations);
        case LOW_STOCK:
          return operationalRead('lowStock', lowStocks);
        case REORDER:
          if (role === 'STAFF') return envelope(response, 403, null);
          return ok({
            calculatedAt: createdAt,
            stale: false,
            suggestions: pageOf([], searchParams),
          });
        case '/api/v1/admin/reports/sales':
        case '/api/v1/admin/notifications':
          return ok(pageOf([], searchParams));
        case '/api/v1/admin/analytics/summary':
          return ok({ pageViews: 0, visits: 0, averageDwellSeconds: null, pages: [] });
        case '/api/v1/admin/onboarding/me':
          return ok({
            tours: [
              {
                guideKey: 'console',
                guideVersion: 1,
                status: code('COMPLETED', '완료'),
                currentStep: null,
                finishedAt: createdAt,
              },
              {
                guideKey: 'orders',
                guideVersion: 2,
                status: code('COMPLETED', '완료'),
                currentStep: null,
                finishedAt: createdAt,
              },
            ],
            tasks: [],
          });
        case '/api/v1/admin/notifications/unread-count':
          return ok({ count: 0 });
        case '/api/v1/admin/notifications/stream':
          response.writeHead(200, {
            'content-type': 'text/event-stream',
            'cache-control': 'no-store',
          });
          response.write(': fixture\n\n');
          return;
        default:
          assert.fail(`Unexpected gateway request ${label}`);
      }
    } catch (cause) {
      problems.push(cause.message);
      response.writeHead(500).end();
    }
  });

  server.listen(0, LOOPBACK);
  await once(server, 'listening');
  return {
    origin: `http://${LOOPBACK}:${server.address().port}`,
    reads,
    tokenFor(role) {
      const token = tokens.get(role);
      assert.ok(token, 'Unknown synthetic operator role');
      return token;
    },
    setScenarios(next) {
      scenarios = next;
    },
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
      assert.deepEqual(problems, [], 'Unexpected gateway traffic');
    },
  };
}
