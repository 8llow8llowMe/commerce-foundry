import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createServer } from 'node:http';
import { setTimeout as delay } from 'node:timers/promises';

export const PRODUCT_ID = '9007199254740993';
export const TARGET_SKU = '9007199254740994';
export const OTHER_SKU = '9007199254740995';
export const PRODUCT_PATH = '/products/' + PRODUCT_ID;
export const RESTOCK_API = '/api/v1' + PRODUCT_PATH + '/restock-alerts';
export const TARGET_API = RESTOCK_API + '/' + TARGET_SKU;
export const OTHER_API = RESTOCK_API + '/' + OTHER_SKU;
export const LOGIN_API = '/api/v1/auth/login';
export const LOGIN_INPUT = { email: 'restock@example.test', password: 'synthetic-login-input' };
export const CUSTOMER = 'synthetic-restock-customer';
export const OPERATOR = 'synthetic-wrong-role';
export const EXPIRED = 'synthetic-expired';
const AMOUNT = { amount: 1200, currency: 'KRW' };

function product(locale, available, retired, twoRestockOptions) {
  const en = locale === 'en';
  const onSale = { code: 'ON_SALE', name: en ? 'On sale' : '판매중', description: '' };
  const soldOut = { code: 'SOLD_OUT', name: en ? 'Sold out' : '품절', description: '' };
  const sizeGroup = {
    optionGroupId: '20',
    name: en ? 'Size' : '크기',
    displayOrder: 1,
    values: [
      { optionValueId: '21', name: en ? 'Small' : '소형', displayOrder: 0 },
      { optionValueId: '22', name: en ? 'Large' : '대형', displayOrder: 1 },
    ],
  };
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
      ...(twoRestockOptions ? [sizeGroup] : []),
    ],
    skus: [
      {
        skuId: TARGET_SKU,
        optionValueIds: twoRestockOptions ? ['12', '21'] : ['12'],
        salePrice: AMOUNT,
        additionalPrice: { ...AMOUNT, amount: 0 },
        saleStatus: available ? onSale : soldOut,
      },
      {
        skuId: OTHER_SKU,
        optionValueIds: twoRestockOptions ? ['13', '21'] : ['13'],
        salePrice: AMOUNT,
        additionalPrice: { ...AMOUNT, amount: 0 },
        saleStatus: twoRestockOptions ? soldOut : onSale,
      },
      ...(twoRestockOptions
        ? [
            ['9007199254740996', '12'],
            ['9007199254740997', '13'],
          ].map(([skuId, color]) => ({
            skuId,
            optionValueIds: [color, '22'],
            salePrice: AMOUNT,
            additionalPrice: { ...AMOUNT, amount: 0 },
            saleStatus: onSale,
          }))
        : []),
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

const subscriptionFor = (skuId) => ({
  productId: PRODUCT_ID,
  skuId,
  subscribedAt: '2026-12-08T00:00:00Z',
});

export async function startRestockGateway() {
  const calls = [];
  const problems = [];
  let available = false;
  let retired = false;
  let twoRestockOptions = false;
  let heldResponse;
  const subscriptions = new Map();
  let failRead = false;
  let failDelete = false;

  function releaseHeldResponse(held = heldResponse) {
    if (heldResponse === held) heldResponse = undefined;
    held?.release.resolve();
  }

  const server = createServer(async (request, response) => {
    const { method, url, headers } = request;
    try {
      if (url === '/api/v1' + PRODUCT_PATH && method === 'GET') {
        assert.ok(['ko', 'en'].includes(headers['accept-language']));
        return send(
          response,
          200,
          product(headers['accept-language'], available, retired, twoRestockOptions),
        );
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
      const isSkuRoute = url === TARGET_API || (twoRestockOptions && url === OTHER_API);
      if (url !== RESTOCK_API && !isSkuRoute) {
        assert.equal(method, 'GET', 'Unexpected gateway mutation ' + url);
        return send(response, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
      }
      assert.equal(headers.cookie, undefined);
      assert.ok(
        (method === 'GET' && url === RESTOCK_API) ||
          ((method === 'PUT' || method === 'DELETE') && isSkuRoute),
      );
      for await (const chunk of request) assert.equal(chunk.length, 0, 'Must have no request body');
      const skuId = url === TARGET_API ? TARGET_SKU : OTHER_SKU;
      let status = 200;
      if (headers.authorization === 'Bearer ' + OPERATOR) status = 403;
      else if (headers.authorization !== 'Bearer ' + CUSTOMER) status = 401;
      else if ((method === 'GET' && failRead) || (method === 'DELETE' && failDelete)) status = 503;
      else if (method === 'PUT' && skuId === TARGET_SKU && available && !subscriptions.has(skuId))
        status = 409;
      calls.push({ method, url, status, customer: headers.authorization === 'Bearer ' + CUSTOMER });
      let body = null;
      if (status === 200) {
        if (method === 'GET') body = { subscriptions: [...subscriptions.values()] };
        else if (method === 'DELETE') subscriptions.delete(skuId);
        else {
          body = subscriptions.get(skuId) ?? subscriptionFor(skuId);
          subscriptions.set(skuId, body);
        }
      }
      if (heldResponse?.method === method && heldResponse.url === url) {
        const held = heldResponse;
        held.arrived.resolve(status);
        await held.release.promise;
      }
      const errorCode = {
        401: 'SECURITY_001',
        403: 'SECURITY_005',
        409: 'RESTOCK_ALERT_004',
        503: 'FIXTURE_UNAVAILABLE',
      }[status];
      return send(response, status, body, errorCode);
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
      releaseHeldResponse();
      calls.length = 0;
      available = false;
      retired = false;
      twoRestockOptions = false;
      subscriptions.clear();
      failRead = false;
      failDelete = false;
    },
    useTwoRestockOptions() {
      twoRestockOptions = true;
      subscriptions.set(OTHER_SKU, subscriptionFor(OTHER_SKU));
    },
    holdResponse(method, url) {
      assert.equal(heldResponse, undefined, 'A response is already held');
      const arrived = Promise.withResolvers();
      const release = Promise.withResolvers();
      const held = { method, url, arrived, release };
      heldResponse = held;
      return {
        waitForArrival: () =>
          Promise.race([
            arrived.promise,
            delay(12_000, null, { ref: false }).then(() =>
              assert.fail(method + ' did not arrive: ' + url),
            ),
          ]),
        release: () => releaseHeldResponse(held),
      };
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
      releaseHeldResponse();
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
      assert.deepEqual(problems, []);
    },
  };
}
