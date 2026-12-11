import { once } from 'node:events';
import { createServer } from 'node:http';

export const CUSTOMER_SESSION = 'synthetic-order-history-customer';
export const OTHER_CUSTOMER_SESSION = 'synthetic-order-history-other-customer';
export const WRONG_ROLE_SESSION = 'synthetic-order-history-operator';
export const EXPIRED_SESSION = 'synthetic-order-history-expired';
export const FORBIDDEN_MESSAGE = '접근 권한이 없습니다.';
export const ORDERS_API = '/api/v1/orders';
export const LIST_API = ORDERS_API + '?page=0&size=20';
export const NEXT_LIST_API = ORDERS_API + '?page=1&size=20';
export const DELIVERIES_API = '/api/v1/deliveries';
export const LOGIN_API = '/api/v1/auth/login';
export const CONFIRM_API = '/api/v1/payments/confirm';
const FIXTURE_PAYMENT_ID = '310798';
export const PAYMENT_STATUS_API = '/api/v1/payments/' + FIXTURE_PAYMENT_ID;
export const detailApi = (orderId) => ORDERS_API + '/' + orderId;
export const LOGIN_INPUT = { email: 'fixture@example.test', password: 'synthetic-login-input' };

const status = { code: 'PREPARING', name: '상품 준비중', description: '상품을 준비하고 있습니다.' };
const usd = (amount) => ({ amount, currency: 'USD' });
const krw = (amount) => ({ amount, currency: 'KRW' });

const order = {
  status,
  cancelable: false,
  partialCancelable: false,
  paymentDueAt: '2026-10-10T00:30:00Z',
  createdAt: '2026-10-10T00:00:00Z',
};

const line = {
  optionName: '',
  canceledQuantity: 0,
  customOrder: false,
  customOptions: [],
};

const address = {
  addressLine2: null,
  deliveryMemo: null,
};

export const internationalOrder = {
  ...order,
  orderId: '310702',
  currency: 'USD',
  items: [
    {
      ...line,
      orderItemId: '310712',
      skuId: '310722',
      productId: '310732',
      productName: 'Fixture fabric swatch',
      quantity: 1,
      unitPrice: usd(7),
      lineAmount: usd(7),
    },
    {
      ...line,
      orderItemId: '310713',
      skuId: '310723',
      productId: '310733',
      productName: 'Fixture linen pouch',
      quantity: 3,
      unitPrice: usd(1573),
      lineAmount: usd(4719),
    },
  ],
  amounts: { itemsAmount: usd(4726), shippingFee: usd(0), totalAmount: usd(4726) },
  // A zero-rate international policy still has a base and weight rate. Its free-shipping threshold
  // may be unset. These are stored read fixtures, with no order creation or payment.
  shipping: {
    scope: 'INTERNATIONAL',
    baseFee: usd(0),
    freeShippingApplied: false,
    remoteAreaSurcharge: usd(0),
    remoteAreaName: null,
    freeShippingThreshold: null,
    weightFee: usd(0),
    shippingZoneName: 'Fixture zone',
  },
  shippingAddress: {
    ...address,
    recipientName: 'Fixture recipient US',
    recipientPhone: '+12025550101',
    countryCode: 'US',
    postalCode: '20001',
    addressLine1: 'Fixture US address',
    city: 'Washington',
    stateProvince: 'DC',
  },
};

export const domesticOrder = {
  ...order,
  orderId: '310701',
  currency: 'KRW',
  items: [
    {
      ...line,
      orderItemId: '310711',
      skuId: '310721',
      productId: '310731',
      productName: 'Fixture cotton ribbon',
      quantity: 1,
      unitPrice: krw(10500),
      lineAmount: krw(10500),
    },
  ],
  amounts: { itemsAmount: krw(10500), shippingFee: krw(2500), totalAmount: krw(13000) },
  // The domestic policy has no weight rate or zone.
  shipping: {
    scope: 'DOMESTIC',
    baseFee: krw(2500),
    freeShippingApplied: false,
    remoteAreaSurcharge: krw(0),
    remoteAreaName: null,
    freeShippingThreshold: null,
    weightFee: null,
    shippingZoneName: null,
  },
  shippingAddress: {
    ...address,
    recipientName: 'Fixture recipient KR',
    recipientPhone: '01000000000',
    countryCode: 'KR',
    postalCode: '00000',
    addressLine1: 'Fixture KR address',
    city: null,
    stateProvince: null,
  },
};

const orders = [internationalOrder, domesticOrder];
export const CONFIRM_INPUT = {
  paymentKey: 'synthetic-payment-return',
  pgOrderId: '310799',
  amount: domesticOrder.amounts.totalAmount,
};

function summary({ orderId, status, items, amounts, cancelable, paymentDueAt, createdAt }) {
  const orderName =
    items[0].productName + (items.length > 1 ? ' 외 ' + (items.length - 1) + '건' : '');
  return {
    orderId,
    status,
    orderName,
    itemCount: items.length,
    totalAmount: amounts.totalAmount,
    cancelable,
    paymentDueAt,
    createdAt,
  };
}

function paymentResponse(code) {
  return {
    paymentId: FIXTURE_PAYMENT_ID,
    orderId: domesticOrder.orderId,
    pgOrderId: CONFIRM_INPUT.pgOrderId,
    status: { code, name: code === 'DONE' ? '결제 완료' : '결제 확인 중', description: '' },
    amount: CONFIRM_INPUT.amount,
    orderName: domesticOrder.items[0].productName,
    method: null,
    easyPayProvider: null,
    approvedAt: code === 'DONE' ? '2026-10-10T00:01:00Z' : null,
    failure: null,
  };
}

function respond(res, status, dataBody, resultCode = null, resultMessage = null) {
  res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  res.end(
    JSON.stringify({
      dataHeader: { success: status < 400, resultCode, resultMessage, fieldErrors: null },
      dataBody,
    }),
  );
}

export async function startOrderHistoryGateway({
  allowReturn = false,
  paymentPolls = null,
  historyNavigation = false,
  readOrderList,
} = {}) {
  const reads = [];
  const writes = [];
  const unexpectedOrderReads = [];
  const remainingPolls = paymentPolls?.slice();
  const listPages = new Map([[LIST_API, { contents: orders.map(summary), hasNext: false }]]);
  if (historyNavigation) {
    // The KRW control is older than the USD order and a full first slice.
    const firstPage = Array.from({ length: 19 }, (_, index) => ({
      ...summary(internationalOrder),
      orderId: String(310780 - index),
      orderName: 'Fixture history entry ' + (index + 1),
    }));
    listPages.set(LIST_API, {
      contents: [...firstPage, summary(internationalOrder)],
      hasNext: true,
    });
    listPages.set(NEXT_LIST_API, { contents: [summary(domesticOrder)], hasNext: false });
  }
  const server = createServer(async (req, res) => {
    // Also rejects absolute-form requests when Chromium uses the fixture as a non-forwarding proxy.
    if (!req.url?.startsWith('/api/v1/')) {
      return respond(res, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
    }
    const path = req.url;
    const authorization = req.headers.authorization;
    const hasCookie = req.headers.cookie !== undefined;
    if (req.method !== 'GET') {
      writes.push({ method: req.method, path, authorization, hasCookie });
      if (!allowReturn || req.method !== 'POST' || ![LOGIN_API, CONFIRM_API].includes(path)) {
        return respond(res, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
      }
      if (hasCookie) return respond(res, 400, null, 'FIXTURE_EXPECTED_BEARER_ONLY');
      try {
        const chunks = [];
        for await (const chunk of req) chunks.push(chunk);
        const input = JSON.parse(Buffer.concat(chunks).toString());
        if (
          path === LOGIN_API &&
          input.email === LOGIN_INPUT.email &&
          input.password === LOGIN_INPUT.password
        ) {
          return respond(res, 200, {
            accessToken: CUSTOMER_SESSION,
            refreshToken: 'synthetic-order-history-refresh',
          });
        }
        if (
          path === CONFIRM_API &&
          authorization === 'Bearer ' + CUSTOMER_SESSION &&
          req.headers['idempotency-key'] &&
          input.paymentKey === CONFIRM_INPUT.paymentKey &&
          input.pgOrderId === CONFIRM_INPUT.pgOrderId &&
          input.amount?.currency === 'KRW' &&
          input.amount.amount === CONFIRM_INPUT.amount.amount
        ) {
          return respond(res, 200, paymentResponse(remainingPolls ? 'UNKNOWN' : 'DONE'));
        }
        return respond(res, 400, null, 'FIXTURE_UNEXPECTED_INPUT');
      } catch {
        return respond(res, 400, null, 'FIXTURE_INVALID_JSON');
      }
    }
    const detail = orders.find(({ orderId }) => path === detailApi(orderId));
    const claims = orders.some(({ orderId }) => path === detailApi(orderId) + '/claims');
    const delivery = orders.some(({ orderId }) => path === DELIVERIES_API + '?orderId=' + orderId);
    const paymentStatus = remainingPolls && path === PAYMENT_STATUS_API;
    if (!listPages.has(path) && !detail && !claims && !delivery && !paymentStatus) {
      if (
        historyNavigation &&
        (path === ORDERS_API ||
          path.startsWith(ORDERS_API + '?') ||
          path.startsWith(ORDERS_API + '/'))
      ) {
        unexpectedOrderReads.push(path);
      }
      // Optional storefront layout reads can use the storefront's normal fallbacks.
      return respond(res, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
    }

    reads.push({ path, authorization, hasCookie });
    if (hasCookie) return respond(res, 400, null, 'FIXTURE_EXPECTED_BEARER_ONLY');
    // Orders are CUSTOMER-only. This operator is authenticated but has the wrong role.
    if (authorization === 'Bearer ' + WRONG_ROLE_SESSION) {
      return respond(res, 403, null, 'SECURITY_005', FORBIDDEN_MESSAGE);
    }
    if (historyNavigation && authorization === 'Bearer ' + OTHER_CUSTOMER_SESSION) {
      if (listPages.has(path)) return respond(res, 200, { contents: [], hasNext: false });
      if (delivery) return respond(res, 200, null);
      return respond(res, 404, null, 'ORDER_001');
    }
    if (authorization !== 'Bearer ' + CUSTOMER_SESSION) {
      return respond(res, 401, null, 'SECURITY_001', '인증이 필요합니다.');
    }
    if (paymentStatus) {
      const next = remainingPolls.shift();
      const outcome = typeof next === 'function' ? await next() : next;
      if (outcome === 401) return respond(res, 401, null, 'SECURITY_001', '인증이 필요합니다.');
      if (outcome === 503) return respond(res, 503, null, 'FIXTURE_STATUS_UNAVAILABLE');
      if (outcome) return respond(res, 200, paymentResponse(outcome));
      return respond(res, 500, null, 'FIXTURE_UNEXPECTED_STATUS_LOOKUP');
    }
    if (listPages.has(path)) {
      const slice = listPages.get(path);
      const result = readOrderList ? await readOrderList(path, slice) : slice;
      return result === 503
        ? respond(res, 503, null, 'FIXTURE_ORDER_LIST_UNAVAILABLE')
        : respond(res, 200, result);
    }
    if (remainingPolls && detail === domesticOrder) {
      return respond(res, 200, {
        ...detail,
        status: { code: 'PENDING_PAYMENT', name: '결제 대기', description: '' },
        paymentDueAt: '2099-01-01T00:00:00Z',
      });
    }
    return respond(res, 200, detail ?? (claims ? [] : null));
  });
  server.on('connect', (_request, socket) => socket.destroy());

  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  return {
    origin: 'http://127.0.0.1:' + server.address().port,
    reads,
    writes,
    unexpectedOrderReads,
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}
