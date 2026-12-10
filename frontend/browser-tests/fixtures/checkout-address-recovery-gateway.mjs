import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const SESSION = 'synthetic-checkout-customer';
export const RESUMED_SESSION = 'synthetic-checkout-resumed';
export const OTHER_SESSION = 'synthetic-checkout-other';
export const LOGIN = '/api/v1/auth/login';
const REISSUE = '/api/v1/auth/token/reissue';
export const OWNER_EMAIL = 'checkout-owner@example.test';
export const OTHER_EMAIL = 'checkout-other@example.test';
export const PASSWORD = 'synthetic-checkout-password';
export const CART = '/api/v1/carts/me';
export const ADDRESSES = '/api/v1/members/me/shipping-addresses';
export const QUOTES = '/api/v1/orders/quotes';
export const ORDERS = '/api/v1/orders';
export const PAYMENTS = '/api/v1/payments';
// Existing synthetic checkout order for the independent preparation guard case.
export const STORED_USD_ORDER_ID = '9007199254740995';
export const STORED_USD_ORDER_API = ORDERS + '/' + STORED_USD_ORDER_ID;
export const DELIVERIES = '/api/v1/deliveries';
const ORDER_LIST = ORDERS + '?page=0&size=20';
const STORED_ORDER_CLAIMS = STORED_USD_ORDER_API + '/claims';
const STORED_ORDER_DELIVERY = DELIVERIES + '?orderId=' + STORED_USD_ORDER_ID;
const INTERNATIONAL_POLICY = '/api/v1/shipping-fees/international-policy';

export const INVALID_POSTAL_CODE = '12?34';
export const VALID_POSTAL_CODE = '10001';
export const PRODUCT = 'Synthetic checkout item';
export const SKU = '9007199254740993';

const usd = (amount) => ({ amount, currency: 'USD' });
const item = {
  skuId: SKU,
  productId: '42',
  productName: PRODUCT,
  optionName: '',
  quantity: 1,
  unitPrice: usd(3240),
  lineAmount: usd(3240),
  customOrder: false,
  customOptions: [],
};
const cart = {
  items: [
    {
      ...item,
      itemId: '1',
      status: { code: 'ON_SALE', name: 'On sale', description: '' },
      maxQuantityPerOrder: null,
      quantityExceeded: false,
    },
  ],
  totalAmount: usd(3240),
  purchasableCount: 1,
};

const quotedItem = { ...item, unitPrice: usd(3217), lineAmount: usd(3217) };
const quote = {
  currency: 'USD',
  items: [quotedItem],
  amounts: { itemsAmount: usd(3217), shippingFee: usd(508), totalAmount: usd(3725) },
  shipping: {
    scope: 'INTERNATIONAL',
    baseFee: usd(500),
    freeShippingApplied: false,
    remoteAreaSurcharge: usd(0),
    remoteAreaName: null,
    freeShippingThreshold: null,
    weightFee: usd(8),
    shippingZoneName: 'Fixture zone',
  },
};

// This existing order has a distinct stored amount from the checkout quote above.
const storedUsdOrder = {
  orderId: STORED_USD_ORDER_ID,
  currency: 'USD',
  status: { code: 'PENDING_PAYMENT', name: '결제 대기', description: '' },
  cancelable: true,
  createdAt: '2026-10-10T00:00:00Z',
  paymentDueAt: '2099-01-01T00:00:00Z',
  items: [
    {
      ...item,
      orderItemId: '310712',
      unitPrice: usd(2307),
      lineAmount: usd(2307),
    },
  ],
  amounts: { itemsAmount: usd(2307), shippingFee: usd(505), totalAmount: usd(2812) },
  shipping: { ...quote.shipping, baseFee: usd(505), weightFee: usd(0) },
  shippingAddress: {
    recipientName: 'Fixture recipient',
    recipientPhone: '+12025550101',
    countryCode: 'US',
    postalCode: '20001',
    addressLine1: 'Fixture US address',
    addressLine2: null,
    city: 'Washington',
    stateProvince: 'DC',
    deliveryMemo: null,
  },
};
const savedAddress = {
  ...storedUsdOrder.shippingAddress,
  postalCode: VALID_POSTAL_CODE,
  addressId: '1',
  label: null,
  isDefault: true,
};
const domesticAddress = {
  ...savedAddress,
  addressId: '2',
  label: 'Synthetic domestic address',
  countryCode: 'KR',
  postalCode: '04524',
  addressLine1: 'Fixture KR address',
  city: null,
  stateProvince: null,
};
const overseasAddress = { ...savedAddress, label: 'Synthetic overseas address', isDefault: false };
const soldOutLine = {
  ...cart.items[0],
  itemId: '2',
  skuId: '9007199254740994',
  productName: 'Synthetic sold-out item',
  status: { code: 'SOLD_OUT', name: '품절', description: '' },
};
const stoppedLine = {
  ...cart.items[0],
  status: { code: 'STOP_SELLING', name: '판매 중지', description: '' },
};
const resumedItem = { ...quotedItem, unitPrice: usd(3417), lineAmount: usd(3417) };
const resumedQuote = {
  ...quote,
  items: [resumedItem],
  amounts: { ...quote.amounts, itemsAmount: usd(3417), totalAmount: usd(3925) },
};
const { orderId, status, cancelable, createdAt, paymentDueAt, amounts } = storedUsdOrder;
const storedOrderList = {
  contents: [
    {
      orderId,
      status,
      cancelable,
      createdAt,
      paymentDueAt,
      orderName: PRODUCT,
      itemCount: 1,
      totalAmount: amounts.totalAmount,
    },
  ],
  hasNext: false,
};
const orderReadBodies = new Map([
  [ORDER_LIST, storedOrderList],
  [STORED_USD_ORDER_API, storedUsdOrder],
  [STORED_ORDER_CLAIMS, []],
  [STORED_ORDER_DELIVERY, null],
]);

function respond(res, status, dataBody, resultCode = null, fieldErrors = null) {
  res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  res.end(
    JSON.stringify({
      dataHeader: {
        success: status < 400,
        resultCode,
        resultMessage: fieldErrors?.[0]?.message ?? null,
        fieldErrors,
      },
      dataBody,
    }),
  );
}

async function readBody(req) {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  return JSON.parse(Buffer.concat(chunks).toString());
}

export async function startCheckoutGateway({ sessionResume = false, cartReturn = false } = {}) {
  let canPurchase = true;
  const expiredSessions = new Set();
  const sessionRequests = [];
  const quotes = [];
  const orderAttempts = [];
  const paymentPreparations = [];
  const orderReads = [];
  const unexpected = [];
  const server = createServer(async (req, res) => {
    // Also reject proxy requests. Optional storefront layout reads use their normal fallback.
    if (!req.url?.startsWith('/api/v1/')) return respond(res, 404, null);
    const { pathname } = new URL(req.url, 'http://127.0.0.1');
    if (req.method === 'GET' && pathname === INTERNATIONAL_POLICY) {
      return respond(res, 200, { zones: [{ countryCodes: ['US'] }] });
    }
    if (
      req.method === 'GET' &&
      ![CART, ADDRESSES, QUOTES].includes(pathname) &&
      !orderReadBodies.has(req.url)
    ) {
      if (
        [ORDERS, DELIVERIES].some((path) => pathname === path || pathname.startsWith(path + '/'))
      ) {
        unexpected.push('Unexpected order read: ' + req.url);
      }
      return respond(res, 404, null, 'FIXTURE_NOT_FOUND');
    }
    const session = /^Bearer (.+)$/.exec(req.headers.authorization ?? '')?.[1];
    if (sessionResume) {
      if (req.method === 'POST' && [LOGIN, REISSUE].includes(pathname)) {
        const body = await readBody(req);
        if (pathname === REISSUE && expiredSessions.has(body.refreshToken)) {
          return respond(res, 401, null, 'AUTH_011');
        }
        if (pathname === LOGIN && body.password === PASSWORD) {
          const accessToken = new Map([
            [OWNER_EMAIL, RESUMED_SESSION],
            [OTHER_EMAIL, OTHER_SESSION],
          ]).get(body.email);
          if (accessToken) return respond(res, 200, { accessToken, refreshToken: accessToken });
        }
        unexpected.push('Unexpected synthetic auth request: ' + pathname);
        return respond(res, 401, null, 'FIXTURE_INVALID_AUTH');
      }
      sessionRequests.push({ method: req.method, path: req.url, session });
      if (
        req.headers.cookie !== undefined ||
        ([ORDERS, PAYMENTS].includes(pathname) && req.method === 'POST')
      ) {
        unexpected.push(req.method + ' ' + pathname);
        return respond(res, 403, null, 'FIXTURE_FORBIDDEN');
      }
      if (!session) return respond(res, 401, null, 'SECURITY_001');
      if (expiredSessions.has(session)) {
        const reject = () => respond(res, 401, null, 'SECURITY_002');
        if (req.url === STORED_USD_ORDER_API) return server.emit('orderRecheck', reject);
        return reject();
      }
      if (session === OTHER_SESSION && orderReadBodies.has(req.url)) {
        if (req.url === STORED_ORDER_DELIVERY) return respond(res, 200, null);
        const reject = () => respond(res, 404, null, 'ORDER_001');
        if (req.url === STORED_USD_ORDER_API) return server.emit('orderRecheck', reject);
        return reject();
      }
    }
    const admitted = sessionResume ? [SESSION, RESUMED_SESSION] : [SESSION];
    if (
      !admitted.some((value) => req.headers.authorization === 'Bearer ' + value) ||
      req.headers.cookie !== undefined
    ) {
      unexpected.push('Invalid synthetic session for ' + pathname);
      return respond(res, 401, null, 'FIXTURE_EXPECTED_BEARER');
    }
    if (req.method === 'GET' && pathname === CART) {
      if (!cartReturn) return respond(res, 200, cart);
      return respond(res, 200, {
        items: [canPurchase ? cart.items[0] : stoppedLine, soldOutLine],
        totalAmount: canPurchase ? cart.totalAmount : null,
        purchasableCount: canPurchase ? 1 : 0,
      });
    }
    if (req.method === 'GET' && pathname === ADDRESSES) {
      const addresses = cartReturn
        ? [domesticAddress, overseasAddress]
        : sessionResume
          ? [savedAddress]
          : [];
      return respond(res, 200, { addresses, maxCount: 20 });
    }
    if (req.method === 'GET' && orderReadBodies.has(req.url)) {
      orderReads.push(req.url);
      return respond(res, 200, orderReadBodies.get(req.url));
    }
    if (req.method !== 'POST' || ![QUOTES, ORDERS, PAYMENTS].includes(pathname)) {
      unexpected.push(req.method + ' ' + pathname);
      return respond(res, 404, null, 'FIXTURE_NOT_FOUND');
    }

    try {
      const request = await readBody(req);
      if (pathname === ORDERS) {
        orderAttempts.push({ body: request, idempotencyKey: req.headers['idempotency-key'] });
        return respond(res, 409, null, 'ORDER_065');
      }
      if (pathname === PAYMENTS) {
        assert.deepEqual(request, { orderId: STORED_USD_ORDER_ID });
        paymentPreparations.push(request);
        return respond(res, 409, null, 'PAYMENT_005');
      }
      const postalCode = request.destination?.postalCode;
      quotes.push(request);
      if (cartReturn) {
        assert.ok(canPurchase, 'No quote may be sent for a fully unavailable bag');
        assert.deepEqual(request.items, [{ skuId: SKU, quantity: 1 }]);
        const country = request.destination.countryCode;
        if (country === 'KR' && postalCode === domesticAddress.postalCode) {
          return respond(res, 400, null, 'ORDER_014');
        }
        assert.deepEqual(request.destination, { countryCode: 'US', postalCode: VALID_POSTAL_CODE });
        return respond(res, 200, quote);
      }
      if (postalCode === INVALID_POSTAL_CODE) {
        return respond(res, 400, null, 'ORDER_124', [
          {
            field: 'destination.postalCode',
            code: 'ORDER_124',
            message: '합성 우편번호 형식 오류',
          },
        ]);
      }
      if (postalCode === VALID_POSTAL_CODE) {
        // Release from the browser test after it checks the pending state.
        server.emit('correctedQuote', () =>
          respond(res, 200, session === RESUMED_SESSION ? resumedQuote : quote),
        );
        return;
      }
      unexpected.push('Unexpected quote destination: ' + JSON.stringify(request.destination));
      return respond(res, 400, null, 'FIXTURE_BAD_QUOTE');
    } catch (error) {
      unexpected.push(error.message);
      return respond(res, 400, null, 'FIXTURE_BAD_QUOTE');
    }
  });
  server.on('connect', (_req, socket) => socket.destroy());
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');

  return {
    origin: 'http://127.0.0.1:' + server.address().port,
    quotes,
    orderAttempts,
    paymentPreparations,
    orderReads,
    unexpected,
    sessionRequests,
    stopCartSales: () => {
      canPurchase = false;
    },
    expireSession: (session) => expiredSessions.add(session),
    waitForOrderRecheck: () =>
      once(server, 'orderRecheck', { signal: AbortSignal.timeout(10_000) }),
    waitForCorrectedQuote: () =>
      once(server, 'correctedQuote', { signal: AbortSignal.timeout(10_000) }),
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}
