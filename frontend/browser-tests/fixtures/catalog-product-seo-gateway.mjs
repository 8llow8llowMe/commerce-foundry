import { once } from 'node:events';
import { createServer } from 'node:http';

export const VISIBLE_PRODUCT_ID = '21401';
export const NOT_FOUND_PRODUCT_ID = '21402';
export const UNAVAILABLE_PRODUCT_ID = '21403';

export const PRODUCT_COPY = {
  ko: {
    name: '검증용 린넨 가방',
    summary: '상품 상세에 표시하는 국문 요약입니다.',
  },
  en: {
    name: 'Fixture linen bag',
    summary: 'This is the English summary for the product detail.',
  },
};

function productFor(acceptLanguage) {
  return {
    productId: VISIBLE_PRODUCT_ID,
    ...PRODUCT_COPY[acceptLanguage === 'en' ? 'en' : 'ko'],
    categoryPath: [],
    thumbnail: null,
    images: [],
    descriptionHtml: null,
    salePrice: { amount: 1000, currency: 'KRW' },
    listPrice: null,
    discountRate: null,
    saleStatus: { code: 'SOLD_OUT', name: 'Sold out', description: '' },
    maxQuantityPerOrder: null,
    optionGroups: [],
    skus: [],
    customOrder: null,
    preorder: null,
    contentBlocks: [],
  };
}

function send(res, status, dataBody = null, resultCode = null) {
  res.writeHead(status, {
    'content-type': 'application/json',
    'cache-control': 'no-store',
    vary: 'Accept-Language',
  });
  res.end(
    JSON.stringify({
      dataHeader: { success: status < 400, resultCode, resultMessage: null, fieldErrors: null },
      dataBody,
    }),
  );
}

export async function startCatalogProductGateway() {
  const productReads = [];
  const server = createServer((req, res) => {
    const parts = req.method === 'GET' && /^\/api\/v1\/products\/(\d+)$/.exec(req.url);
    if (!parts) {
      // Optional store and product data can fall back. Absolute-form proxy requests are never forwarded.
      return send(res, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
    }
    const productId = parts[1];
    const acceptLanguage = req.headers['accept-language'] ?? null;
    const anonymous = req.headers.authorization === undefined && req.headers.cookie === undefined;
    const status =
      {
        [VISIBLE_PRODUCT_ID]: 200,
        [UNAVAILABLE_PRODUCT_ID]: 503,
      }[productId] ?? 404;
    productReads.push({ productId, acceptLanguage, anonymous, status });
    if (status === 200) return send(res, status, productFor(acceptLanguage));
    if (status === 503) return send(res, status, null, 'FIXTURE_PRODUCT_READ_FAILED');
    // The public API uses the same response for hidden and missing products.
    return send(res, status, null, 'PRODUCT_001');
  });
  // Chromium also uses this server as a deny-by-default proxy. It cannot open any tunnels.
  server.on('connect', (_request, socket) => socket.destroy());

  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  return {
    origin: 'http://127.0.0.1:' + server.address().port,
    productReads,
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}
