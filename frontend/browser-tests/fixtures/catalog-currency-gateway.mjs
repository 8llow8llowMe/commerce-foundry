import { once } from 'node:events';
import { createServer } from 'node:http';

export const CATEGORY = {
  categoryId: '31010',
  name: { ko: '테스트 소품', en: 'Fixture accessories' },
};

// Accept-Language selects copy only. Both locales receive the same server money values.
export const PRODUCTS = {
  krwDiscount: {
    productId: '31003',
    skuId: '31103',
    name: { ko: '테스트 린넨 가방', en: 'Fixture linen bag' },
    salePrice: { amount: 129000, currency: 'KRW' },
    listPrice: { amount: 159000, currency: 'KRW' },
    discountRate: 18,
  },
  usdDiscount: {
    productId: '31002',
    skuId: '31102',
    name: { ko: '테스트 면 모자', en: 'Fixture cotton hat' },
    salePrice: { amount: 8950, currency: 'USD' },
    listPrice: { amount: 11750, currency: 'USD' },
    discountRate: 23,
  },
  usdWithoutDiscount: {
    productId: '31001',
    skuId: '31101',
    name: { ko: '테스트 천 견본', en: 'Fixture fabric swatch' },
    salePrice: { amount: 5, currency: 'USD' },
    listPrice: null,
    discountRate: null,
  },
};

function categoryFor(locale) {
  return { categoryId: CATEGORY.categoryId, name: CATEGORY.name[locale] };
}

function baseProductFor({ productId, name, salePrice, listPrice, discountRate }, locale) {
  return {
    productId,
    name: name[locale],
    thumbnail: null,
    salePrice,
    listPrice,
    discountRate,
    saleStatus: {
      code: 'ON_SALE',
      name: locale === 'ko' ? '판매중' : 'On sale',
      description: '',
    },
  };
}

function productCardFor(product, locale) {
  return {
    ...baseProductFor(product, locale),
    hoverImage: null,
    hasOptionSurcharge: false,
    customOrder: false,
    preorder: false,
  };
}

function productDetailFor(product, locale) {
  const base = baseProductFor(product, locale);
  return {
    ...base,
    categoryPath: [categoryFor(locale)],
    summary: null,
    images: [],
    descriptionHtml: null,
    maxQuantityPerOrder: null,
    optionGroups: [],
    skus: [
      {
        skuId: product.skuId,
        optionValueIds: [],
        additionalPrice: { amount: 0, currency: base.salePrice.currency },
        salePrice: base.salePrice,
        saleStatus: base.saleStatus,
      },
    ],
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

export async function startCatalogCurrencyGateway() {
  const reads = [];
  const products = Object.values(PRODUCTS);
  const server = createServer((req, res) => {
    const locale = req.headers['accept-language'];
    // Reject absolute-form proxy requests and let optional storefront reads fall back.
    if (req.method !== 'GET' || !req.url.startsWith('/api/v1/')) {
      return send(res, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
    }
    const { pathname, searchParams } = new URL(req.url, 'http://127.0.0.1');
    const detailId = /^\/api\/v1\/products\/(\d+)$/.exec(pathname)?.[1];
    if (pathname === '/api/v1/categories/availability' && searchParams.get('market') === 'KR') {
      return send(res, 200, [{ categoryId: CATEGORY.categoryId, hasSellableProducts: true }]);
    }
    if (pathname !== '/api/v1/categories' && pathname !== '/api/v1/products' && !detailId) {
      return send(res, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
    }
    const anonymous = req.headers.authorization === undefined && req.headers.cookie === undefined;
    reads.push({ pathname, locale, anonymous });
    if (!anonymous || (locale !== 'ko' && locale !== 'en')) {
      return send(res, 400, null, 'FIXTURE_EXPECTED_ANONYMOUS_LOCALE');
    }
    if (pathname === '/api/v1/categories') {
      return send(res, 200, {
        categories: [{ ...categoryFor(locale), displayOrder: 0, children: [] }],
      });
    }
    if (pathname === '/api/v1/products') {
      return send(res, 200, {
        contents: products.map((product) => productCardFor(product, locale)),
        hasNext: false,
      });
    }
    const product = products.find(({ productId }) => productId === detailId);
    return product
      ? send(res, 200, productDetailFor(product, locale))
      : send(res, 404, null, 'PRODUCT_001');
  });
  // The browser uses the same loopback server as a non-forwarding proxy.
  server.on('connect', (_request, socket) => socket.destroy());

  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  return {
    origin: 'http://127.0.0.1:' + server.address().port,
    reads,
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}
