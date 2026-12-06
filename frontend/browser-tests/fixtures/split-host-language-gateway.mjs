import { once } from 'node:events';
import { createServer } from 'node:http';

export const CATEGORY = {
  id: '31010',
  name: { ko: '테스트 소품', en: 'Fixture accessories' },
};

export const PRODUCT = {
  id: '31003',
  name: { ko: '테스트 린넨 가방', en: 'Fixture linen bag' },
  salePrice: { amount: 129000, currency: 'KRW' },
};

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

export async function startSplitHostLanguageGateway() {
  const productReads = [];
  const server = createServer((req, res) => {
    if (req.method !== 'GET' || !req.url.startsWith('/api/v1/')) {
      return send(res, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
    }

    const { pathname, search, searchParams } = new URL(req.url, 'http://127.0.0.1');
    if (pathname === '/api/v1/categories/availability' && searchParams.get('market') === 'KR') {
      return send(res, 200, [{ categoryId: CATEGORY.id, hasSellableProducts: true }]);
    }
    if (pathname !== '/api/v1/categories' && pathname !== '/api/v1/products') {
      return send(res, 404, null, 'FIXTURE_ROUTE_NOT_FOUND');
    }

    const locale = req.headers['accept-language'];
    const anonymous = req.headers.authorization === undefined && req.headers.cookie === undefined;
    if (pathname === '/api/v1/products') productReads.push({ search, locale, anonymous });
    if (!anonymous || (locale !== 'ko' && locale !== 'en')) {
      return send(res, 400, null, 'FIXTURE_EXPECTED_ANONYMOUS_LOCALE');
    }
    if (pathname === '/api/v1/categories') {
      const category = { categoryId: CATEGORY.id, name: CATEGORY.name[locale] };
      return send(res, 200, { categories: [{ ...category, displayOrder: 0, children: [] }] });
    }

    return send(res, 200, {
      contents: [
        {
          productId: PRODUCT.id,
          name: PRODUCT.name[locale],
          thumbnail: null,
          salePrice: PRODUCT.salePrice,
          listPrice: null,
          discountRate: null,
          saleStatus: {
            code: 'ON_SALE',
            name: locale === 'ko' ? '판매중' : 'On sale',
            description: '',
          },
          hoverImage: null,
          hasOptionSurcharge: false,
          customOrder: false,
          preorder: false,
        },
      ],
      hasNext: false,
    });
  });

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
