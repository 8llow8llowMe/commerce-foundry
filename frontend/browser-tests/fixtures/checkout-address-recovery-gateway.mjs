import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const SESSION = 'synthetic-checkout-customer';
export const CART = '/api/v1/carts/me';
export const ADDRESSES = '/api/v1/members/me/shipping-addresses';
export const QUOTES = '/api/v1/orders/quotes';
export const ORDERS = '/api/v1/orders';
export const PAYMENTS = '/api/v1/payments';
// Existing synthetic checkout order for the independent preparation guard case.
export const STORED_USD_ORDER_ID = '9007199254740995';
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

export async function startCheckoutGateway() {
  const quotes = [];
  const orderAttempts = [];
  const paymentPreparations = [];
  const unexpected = [];
  const server = createServer(async (req, res) => {
    // Also reject proxy requests. Optional storefront layout reads use their normal fallback.
    if (!req.url?.startsWith('/api/v1/')) return respond(res, 404, null);
    const { pathname } = new URL(req.url, 'http://127.0.0.1');
    if (req.method === 'GET' && pathname === INTERNATIONAL_POLICY) {
      return respond(res, 200, { zones: [{ countryCodes: ['US'] }] });
    }
    if (req.method === 'GET' && ![CART, ADDRESSES, QUOTES].includes(pathname)) {
      return respond(res, 404, null, 'FIXTURE_NOT_FOUND');
    }
    if (req.headers.authorization !== 'Bearer ' + SESSION || req.headers.cookie !== undefined) {
      unexpected.push('Invalid synthetic session for ' + pathname);
      return respond(res, 401, null, 'FIXTURE_EXPECTED_BEARER');
    }
    if (req.method === 'GET' && pathname === CART) return respond(res, 200, cart);
    if (req.method === 'GET' && pathname === ADDRESSES) {
      return respond(res, 200, { addresses: [], maxCount: 20 });
    }
    if (req.method !== 'POST' || ![QUOTES, ORDERS, PAYMENTS].includes(pathname)) {
      unexpected.push(req.method + ' ' + pathname);
      return respond(res, 404, null, 'FIXTURE_NOT_FOUND');
    }

    try {
      const chunks = [];
      for await (const chunk of req) chunks.push(chunk);
      const request = JSON.parse(Buffer.concat(chunks).toString());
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
        server.emit('correctedQuote', () => respond(res, 200, quote));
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
    unexpected,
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
