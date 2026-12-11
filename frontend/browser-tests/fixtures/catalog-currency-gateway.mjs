import { once } from 'node:events';
import { createServer } from 'node:http';
import { json } from 'node:stream/consumers';
import { adminProduct } from '../../apps/admin/src/lib/product/test-fixtures.ts';

export const ADMIN_TOKEN =
  'e30.' + Buffer.from('{"sub":"42","role":"OWNER"}').toString('base64url') + '.synthetic';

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

export const SOLD_OUT_PRODUCT = {
  ...PRODUCTS.usdWithoutDiscount,
  productId: '31004',
  skuId: '31104',
  name: { ko: '테스트 품절 천 견본', en: 'Fixture sold-out fabric swatch' },
  availability: 'SOLD_OUT',
};

const OPTION_PRICES = {
  krwDiscount: { sale: 141345, surcharge: 12345 },
  usdDiscount: { sale: 9207, surcharge: 257 },
};

function categoryFor(locale) {
  return { categoryId: CATEGORY.categoryId, name: CATEGORY.name[locale] };
}

const AVAILABILITY = {
  ON_SALE: { ko: '판매중', en: 'Available' },
  SOLD_OUT: { ko: '품절', en: 'Sold out' },
  STOP_SELLING: { ko: '판매 종료', en: 'No longer sold' },
};

function saleStatusFor(code, locale) {
  return { code, name: AVAILABILITY[code][locale], description: '' };
}

function baseProductFor(
  { productId, name, salePrice, listPrice, discountRate, availability },
  locale,
) {
  return {
    productId,
    name: name[locale],
    thumbnail: null,
    salePrice,
    listPrice,
    discountRate,
    saleStatus: availability
      ? saleStatusFor(availability, locale)
      : { code: 'ON_SALE', name: locale === 'ko' ? '판매중' : 'On sale', description: '' },
  };
}

function productCardFor(product, locale) {
  return {
    ...baseProductFor(product, locale),
    hoverImage: null,
    hasOptionSurcharge: Boolean(
      product.optionPrices && product.optionAvailability !== 'STOP_SELLING',
    ),
    customOrder: false,
    preorder: false,
  };
}

function productDetailFor(product, locale) {
  const base = baseProductFor(product, locale);
  const localized = locale === 'ko';
  const optionGroups = product.optionPrices
    ? [
        {
          optionGroupId: '31200',
          name: localized ? '마감' : 'Finish',
          displayOrder: 0,
          values: [
            {
              optionValueId: '31201',
              name: localized ? '기본 마감' : 'Standard finish',
              displayOrder: 0,
            },
            {
              optionValueId: '31202',
              name: localized ? '오트 마감' : 'Oat finish',
              displayOrder: 1,
            },
          ],
        },
      ]
    : [];
  const skus = [
    {
      skuId: product.skuId,
      optionValueIds: product.optionPrices ? ['31201'] : [],
      additionalPrice: product.stoppedSkuPrice?.surcharge ?? {
        amount: 0,
        currency: base.salePrice.currency,
      },
      salePrice: product.stoppedSkuPrice?.sale ?? base.salePrice,
      saleStatus: base.saleStatus,
    },
  ];
  if (product.optionPrices) {
    const currency = base.salePrice.currency;
    skus.push({
      skuId: product.skuId + '1',
      optionValueIds: ['31202'],
      additionalPrice: { amount: product.optionPrices.surcharge, currency },
      salePrice: { amount: product.optionPrices.sale, currency },
      saleStatus: product.optionAvailability
        ? saleStatusFor(product.optionAvailability, locale)
        : base.saleStatus,
    });
  }

  return {
    ...base,
    categoryPath: [categoryFor(locale)],
    summary: null,
    images: [],
    descriptionHtml: null,
    maxQuantityPerOrder: null,
    optionGroups,
    skus,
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

export async function startCatalogCurrencyGateway({
  adminPricing = false,
  optionPricing = false,
  availabilityPricing = false,
  lookPricing = false,
} = {}) {
  const reads = [];
  const adminReads = [];
  const writes = [];
  const products = Object.entries(PRODUCTS).map(([key, product]) => ({
    ...product,
    optionPrices: optionPricing || availabilityPricing ? OPTION_PRICES[key] : undefined,
    ...(availabilityPricing && {
      availability: key === 'usdWithoutDiscount' ? 'STOP_SELLING' : 'ON_SALE',
      optionAvailability: key === 'krwDiscount' ? 'STOP_SELLING' : 'SOLD_OUT',
      stoppedSkuPrice:
        key === 'usdWithoutDiscount'
          ? { sale: { amount: 262, currency: 'USD' }, surcharge: { amount: 257, currency: 'USD' } }
          : undefined,
    }),
  }));
  if (availabilityPricing) products.push(SOLD_OUT_PRODUCT);
  const usd = products.find((product) => product.productId === PRODUCTS.usdDiscount.productId);
  const adminPath = '/api/v1/admin/products/' + usd.productId;
  let detail = adminProduct({
    productId: usd.productId,
    name: usd.name.ko,
    categoryId: CATEGORY.categoryId,
    categoryIds: [CATEGORY.categoryId],
    visible: true,
    salePrice: usd.salePrice,
    listPrice: usd.listPrice,
    optionGroups: [],
    images: [],
  });
  detail.skus = [
    {
      ...detail.skus[0],
      skuId: usd.skuId,
      optionValueIds: [],
      additionalPrice: { amount: 0, currency: 'USD' },
    },
  ];

  async function serveAdmin(req, res, pathname) {
    if (req.headers.authorization !== 'Bearer ' + ADMIN_TOKEN) {
      return send(res, 403, null, 'SECURITY_005');
    }
    if (req.method === 'GET') {
      if (pathname === adminPath) {
        adminReads.push({
          version: detail.version,
          salePrice: detail.salePrice,
          listPrice: detail.listPrice,
        });
        return send(res, 200, detail);
      }
      if (pathname === '/api/v1/admin/categories') {
        return send(res, 200, {
          categories: [{ ...categoryFor('ko'), visible: true, displayOrder: 0, children: [] }],
        });
      }
      if (pathname === '/api/v1/admin/notifications') return send(res, 200, { contents: [] });
      if (pathname === '/api/v1/admin/notifications/unread-count')
        return send(res, 200, { count: 0 });
      if (pathname === '/api/v1/admin/onboarding/me')
        return send(res, 200, { tours: [], tasks: [] });
      return send(res, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
    }
    const body = await json(req).catch(() => null);
    writes.push({ method: req.method, pathname, body });
    if (req.method !== 'PUT' || pathname !== adminPath + '/pricing' || !body) {
      return send(res, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
    }
    if (body.version !== detail.version) return send(res, 409, null, 'PRODUCT_010');
    const { salePrice } = body;
    const listPrice = body.listPrice ?? null;
    const inBaseCurrency = (money) =>
      money?.currency === detail.salePrice.currency &&
      Number.isSafeInteger(money.amount) &&
      money.amount >= 0 &&
      money.amount <= 100_000_000;
    if (
      !inBaseCurrency(salePrice) ||
      (listPrice !== null && (!inBaseCurrency(listPrice) || listPrice.amount <= salePrice.amount))
    ) {
      return send(res, 400, null, 'PRODUCT_016');
    }
    if (
      salePrice.amount === detail.salePrice.amount &&
      listPrice?.amount === detail.listPrice?.amount
    )
      return send(res, 200, detail);
    detail = { ...detail, salePrice, listPrice, version: detail.version + 1 };
    Object.assign(usd, { salePrice, listPrice, discountRate: null });
    return send(res, 200, detail);
  }

  const server = createServer((req, res) => {
    const locale = req.headers['accept-language'];
    // Reject absolute-form proxy requests and let optional storefront reads fall back.
    if (!req.url.startsWith('/api/v1/')) return send(res, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
    const { pathname, searchParams } = new URL(req.url, 'http://127.0.0.1');
    if (adminPricing && pathname.startsWith('/api/v1/admin/')) {
      void serveAdmin(req, res, pathname);
      return;
    }
    if (req.method !== 'GET') return send(res, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
    const detailId = /^\/api\/v1\/products\/(\d+)$/.exec(pathname)?.[1];
    if (pathname === '/api/v1/categories/availability' && searchParams.get('market') === 'KR') {
      return send(res, 200, [{ categoryId: CATEGORY.categoryId, hasSellableProducts: true }]);
    }
    const isFixtureLook =
      lookPricing &&
      pathname === '/api/v1/products/' + PRODUCTS.usdWithoutDiscount.productId + '/looks';
    if (
      pathname !== '/api/v1/categories' &&
      pathname !== '/api/v1/products' &&
      !detailId &&
      !isFixtureLook
    ) {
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
    if (isFixtureLook) {
      return send(res, 200, {
        looks: [
          {
            lookId: '31300',
            title: locale === 'ko' ? '합성 가격 비교 룩' : 'Fixture price comparison look',
            image: null,
            products: products.map((product) => productCardFor(product, locale)),
          },
          {
            lookId: '31301',
            title: locale === 'ko' ? '합성 기본 상품 룩' : 'Fixture swatch look',
            image: null,
            products: [productCardFor(PRODUCTS.usdWithoutDiscount, locale)],
          },
        ],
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
    adminReads,
    writes,
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
    },
  };
}
