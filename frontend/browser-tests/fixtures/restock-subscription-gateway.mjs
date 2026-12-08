import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const PRODUCT_ID = '9007199254740993';
export const TARGET_SKU = '9007199254740994';
const OTHER_SKU = '9007199254740995';
export const PRODUCT_PATH = '/products/' + PRODUCT_ID;
export const RESTOCK_API = '/api/v1' + PRODUCT_PATH + '/restock-alerts';
export const TARGET_API = RESTOCK_API + '/' + TARGET_SKU;
export const LOGIN_API = '/api/v1/auth/login';
export const LOGIN_INPUT = { email: 'restock@example.test', password: 'synthetic-login-input' };
export const CUSTOMER = 'synthetic-restock-customer';
export const OPERATOR = 'synthetic-wrong-role';
export const EXPIRED = 'synthetic-expired';
const AMOUNT = { amount: 1200, currency: 'KRW' };

function product(locale, available, retired) {
  const en = locale === 'en';
  const onSale = { code: 'ON_SALE', name: en ? 'On sale' : '판매중', description: '' };
  const soldOut = { code: 'SOLD_OUT', name: en ? 'Sold out' : '품절', description: '' };
  return {
    productId: PRODUCT_ID,
    name: en ? 'Fixture linen pouch' : '테스트 린넨 파우치',
    thumbnail: null,
    summary: null,
    images: [],
    descriptionHtml: null,
    maxQuantityPerOrder: null,
    categoryPath: [],
    salePrice: AMOUNT,
    listPrice: null,
    discountRate: null,
    saleStatus: onSale,
    contentBlocks: [],
    customOrder: null,
    preorder: null,
    optionGroups: [
      {
        optionGroupId: '11',
        name: en ? 'Color' : '색상',
        displayOrder: 0,
        values: [
          { optionValueId: '12', name: en ? 'Cream' : '크림', displayOrder: 0 },
          { optionValueId: '13', name: en ? 'Black' : '검정', displayOrder: 1 },
        ],
      },
    ],
    skus: [
      {
        skuId: TARGET_SKU,
        optionValueIds: ['12'],
        salePrice: AMOUNT,
        additionalPrice: { ...AMOUNT, amount: 0 },
        saleStatus: available ? onSale : soldOut,
      },
      {
        skuId: OTHER_SKU,
        optionValueIds: ['13'],
        salePrice: AMOUNT,
        additionalPrice: { ...AMOUNT, amount: 0 },
        saleStatus: onSale,
      },
    ].filter(({ skuId }) => !retired || skuId !== TARGET_SKU),
  };
}

function send(response, status, dataBody = null, resultCode = null) {
  response.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
  response.end(
    JSON.stringify({
      dataHeader: { success: status < 400, resultCode, resultMessage: null, fieldErrors: null },
      dataBody,
    }),
  );
}

export async function startRestockGateway() {
  const calls = [];
  const problems = [];
  let available = false;
  let retired = false;
  let subscription = null;
  let failRead = false;
  let failDelete = false;

  const server = createServer(async (request, response) => {
    const { method, url, headers } = request;
    try {
      if (url === '/api/v1' + PRODUCT_PATH && method === 'GET') {
        assert.ok(['ko', 'en'].includes(headers['accept-language']));
        return send(response, 200, product(headers['accept-language'], available, retired));
      }
      if (url === LOGIN_API && method === 'POST') {
        const chunks = [];
        for await (const chunk of request) chunks.push(chunk);
        assert.deepEqual(JSON.parse(Buffer.concat(chunks).toString()), LOGIN_INPUT);
        assert.equal(headers.cookie, undefined);
        return send(response, 200, {
          accessToken: CUSTOMER,
          refreshToken: 'synthetic-restock-refresh',
        });
      }
      if (url !== RESTOCK_API && url !== TARGET_API) {
        assert.equal(method, 'GET', 'Unexpected gateway mutation ' + url);
        return send(response, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
      }
      assert.equal(headers.cookie, undefined);
      assert.ok(
        (method === 'GET' && url === RESTOCK_API) ||
          ((method === 'PUT' || method === 'DELETE') && url === TARGET_API),
      );
      for await (const chunk of request) assert.equal(chunk.length, 0, 'Must have no request body');
      let status = 200;
      if (headers.authorization === 'Bearer ' + OPERATOR) status = 403;
      else if (headers.authorization !== 'Bearer ' + CUSTOMER) status = 401;
      else if ((method === 'GET' && failRead) || (method === 'DELETE' && failDelete)) status = 503;
      else if (method === 'PUT' && available && subscription === null) status = 409;
      calls.push({ method, url, status, customer: headers.authorization === 'Bearer ' + CUSTOMER });
      if (status === 403) return send(response, status, null, 'SECURITY_005');
      if (status === 401) return send(response, status, null, 'SECURITY_001');
      if (status === 503) return send(response, status, null, 'FIXTURE_UNAVAILABLE');
      if (status === 409) return send(response, status, null, 'RESTOCK_ALERT_004');
      if (method === 'GET')
        return send(response, 200, { subscriptions: subscription ? [subscription] : [] });
      if (method === 'DELETE') {
        subscription = null;
        return send(response, 200);
      }
      subscription ??= {
        productId: PRODUCT_ID,
        skuId: TARGET_SKU,
        subscribedAt: '2026-12-08T00:00:00Z',
      };
      return send(response, 200, subscription);
    } catch (error) {
      problems.push(error.message);
      send(response, 500, null, 'FIXTURE_UNEXPECTED_REQUEST');
    }
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  return {
    origin: 'http://127.0.0.1:' + server.address().port,
    calls,
    reset() {
      calls.length = 0;
      available = false;
      retired = false;
      subscription = null;
      failRead = false;
      failDelete = false;
    },
    setAvailable(value) {
      available = value;
    },
    retireOption(value) {
      retired = value;
    },
    failReads(value) {
      failRead = value;
    },
    failDeletes(value) {
      failDelete = value;
    },
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
      assert.deepEqual(problems, []);
    },
  };
}
