import assert from 'node:assert/strict';
import { once } from 'node:events';
import { createServer } from 'node:http';

export const ADMIN_PAGES = '/api/v1/admin/pages';
export const FIRST_OPERATOR_ID = '9007199254740992';
export const SECOND_OPERATOR_ID = '9007199254740994';
export const PAGE_ID = '9007199254740993';
export const ADMIN_PAGE = ADMIN_PAGES + '/' + PAGE_ID;
export const SLUG = 'synthetic-operator-campaign';
export const TITLE = '합성 기획전';
export const PUBLIC_PAGE = '/api/v1/pages/' + SLUG;
export const PRODUCT_ID = '9007199254740995';
export const LOOK_ID = '9007199254740997';
export const PRODUCT_NAME = '합성 승인 상품';
export const REPLACEMENT_PRODUCT_ID = '9007199254740996';
export const REPLACEMENT_PRODUCT_NAME = '합성 교체 상품';
export const LOOK_MEDIA_PATH = '/__fixture/page-look.png';
export const LOOK_TITLE = '합성 승인 룩';
export const EMPTY_DOCUMENT = '{"schemaVersion":1,"blocks":[]}';

const STAMP = '2026-01-01T00:00:00Z';

export function operatorToken(role, memberId = FIRST_OPERATOR_ID) {
  const claims = Buffer.from(JSON.stringify({ sub: memberId, role })).toString('base64url');
  return 'synthetic.' + claims + '.local';
}

const OPERATORS = new Map(
  [
    ['ADMIN', FIRST_OPERATOR_ID],
    ['ADMIN', SECOND_OPERATOR_ID],
    ['STAFF', FIRST_OPERATOR_ID],
  ].map(([role, memberId]) => ['Bearer ' + operatorToken(role, memberId), { role, memberId }]),
);

function json(response, status, body, code = null, extraHeaders = {}) {
  response.writeHead(status, {
    'content-type': 'application/json',
    'cache-control': 'no-store',
    ...extraHeaders,
  });
  response.end(
    JSON.stringify({
      dataHeader: {
        success: status < 400,
        resultCode: code,
        resultMessage: null,
        fieldErrors: null,
      },
      dataBody: body,
    }),
  );
}

async function readJson(request) {
  const chunks = [];
  for await (const chunk of request) chunks.push(chunk);
  return JSON.parse(Buffer.concat(chunks).toString('utf8'));
}

export async function startOperatorCampaignGateway({
  restorationFailures = [],
  initialPublishedDocument = null,
  pageImageFor = null,
  adminProductPageFor = () => ({
    contents: [{ productId: PRODUCT_ID, name: PRODUCT_NAME, visible: true }],
    page: 0,
    size: 20,
    totalElements: 1,
    totalPages: 1,
  }),
  publicProductUnavailable = () => false,
  lookImageFor = () => ({ url: LOOK_MEDIA_PATH, altText: LOOK_TITLE }),
} = {}) {
  const mutations = [];
  const adminReads = [];
  const publicReads = [];
  const catalogReads = [];
  const publicProductReads = [];
  const errors = [];
  const versions = new Map();
  const publications = new Map();
  const pendingRestorationFailures = [...restorationFailures];
  let draft = null;
  let publication = null;

  function recordDraft(snapshot) {
    versions.set(snapshot.version, snapshot);
    draft = snapshot;
  }

  if (initialPublishedDocument) {
    recordDraft({
      pageId: PAGE_ID,
      slug: SLUG,
      title: TITLE,
      documentJson: JSON.stringify(initialPublishedDocument),
      version: 1,
      schemaVersion: initialPublishedDocument.schemaVersion,
      authoredBy: FIRST_OPERATOR_ID,
      createdAt: STAMP,
    });
    publication = draft;
    publications.set(draft.version, {
      pageId: draft.pageId,
      version: draft.version,
      publishedBy: FIRST_OPERATOR_ID,
      publishedAt: STAMP,
    });
  }

  const server = createServer((request, response) => {
    void route(request, response).catch((error) => {
      errors.push(error);
      if (response.headersSent) response.end();
      else json(response, 500, null, 'FIXTURE_ERROR');
    });
  });

  async function route(request, response) {
    const { pathname: path, searchParams } = new URL(request.url, 'http://localhost');
    const { method } = request;
    const authorization = request.headers.authorization;
    const { role, memberId } = OPERATORS.get(authorization) ?? {};

    if (method === 'GET' && path === '/api/v1/admin/onboarding/me' && role) {
      return json(response, 200, {
        tours: [
          { guideKey: 'console', guideVersion: 1, status: { code: 'COMPLETED', label: '완료' } },
        ],
        tasks: [],
      });
    }
    if (method === 'GET' && path === '/api/v1/admin/notifications/unread-count' && role) {
      return json(response, 200, { count: 0 });
    }
    if (method === 'GET' && path === '/api/v1/admin/notifications/stream' && role) {
      response.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-store' });
      response.write(': synthetic\n\n');
      return;
    }

    if (method === 'GET' && path === PUBLIC_PAGE) {
      assert.equal(authorization, undefined);
      assert.equal(request.headers.cookie, undefined);
      const locale = request.headers['accept-language'];
      assert.ok(locale === 'ko' || locale === 'en');
      const documentJson = publication?.documentJson ?? null;
      publicReads.push({ locale, version: publication?.version ?? null, documentJson });
      return documentJson === null
        ? json(response, 404, null, 'PAGE_DOCUMENT_001')
        : json(response, 200, { documentJson });
    }

    if (
      method === 'GET' &&
      [PRODUCT_ID, REPLACEMENT_PRODUCT_ID].some((id) => path === '/api/v1/products/' + id)
    ) {
      assert.equal(authorization, undefined);
      const productId = path.split('/').at(-1);
      const locale = request.headers['accept-language'];
      const unavailable = publicProductUnavailable(productId);
      publicProductReads.push({ productId, locale, status: unavailable ? 503 : 200 });
      if (unavailable) return json(response, 503, null, 'GATEWAY_005');
      const replacement = productId === REPLACEMENT_PRODUCT_ID;
      const english = locale === 'en';
      const currency = english ? 'USD' : 'KRW';
      return json(response, 200, {
        productId: replacement ? REPLACEMENT_PRODUCT_ID : PRODUCT_ID,
        name: replacement ? REPLACEMENT_PRODUCT_NAME : PRODUCT_NAME,
        salePrice: { amount: english ? 1200 : 15000, currency },
        saleStatus: { code: 'ON_SALE', name: '판매중', description: '' },
        listPrice: null,
        discountRate: null,
        thumbnail: replacement
          ? { imageId: '1', url: '/favicon.ico', altText: REPLACEMENT_PRODUCT_NAME }
          : null,
      });
    }
    if (method === 'GET' && path === '/api/v1/looks/' + LOOK_ID) {
      assert.equal(authorization, undefined);
      return json(response, 200, {
        lookId: LOOK_ID,
        title: LOOK_TITLE,
        image: lookImageFor(),
      });
    }

    if (method === 'GET' && path === '/api/v1/admin/products' && role === 'ADMIN') {
      const query = {
        page: Number(searchParams.get('page') ?? 0),
        keyword: searchParams.get('keyword') ?? '',
      };
      const result = adminProductPageFor(query);
      catalogReads.push({ ...query, status: result ? 200 : 503 });
      return result ? json(response, 200, result) : json(response, 503, null, 'GATEWAY_005');
    }
    if (method === 'GET' && path === '/api/v1/admin/looks' && role === 'ADMIN') {
      return json(response, 200, {
        looks: [{ lookId: LOOK_ID, title: LOOK_TITLE, visible: true }],
      });
    }

    const asset = pageImageFor && /^(.*)\/assets\/([0-9a-f-]{36})$/.exec(path);
    if (method === 'GET' && asset && [ADMIN_PAGE, PUBLIC_PAGE].includes(asset[1])) {
      const admin = asset[1] === ADMIN_PAGE;
      assert.equal(request.headers.cookie, undefined);
      if (admin && role !== 'ADMIN') return json(response, 403, null, 'SECURITY_005');
      if (!admin) assert.equal(authorization, undefined);
      const bytes = pageImageFor(asset[2], { admin });
      if (!bytes) return json(response, 404, null, 'PAGE_DOCUMENT_003');
      response.writeHead(200, {
        'content-type': 'image/png',
        'content-length': bytes.length,
        'cache-control': 'no-store',
      });
      response.end(bytes);
      return;
    }

    const action = path.startsWith(ADMIN_PAGE + '/') ? path.slice(ADMIN_PAGE.length + 1) : '';
    const versionDetail = /^versions\/([1-9]\d*)$/.exec(action);
    const restoration = /^publications\/([1-9]\d*)\/restoration$/.exec(action);
    if (
      path === ADMIN_PAGES ||
      path === ADMIN_PAGE ||
      action === 'publication' ||
      action === 'publications' ||
      versionDetail ||
      restoration
    ) {
      assert.equal(request.headers.cookie, undefined);
      if (!role) return json(response, 401, null, 'SECURITY_001');
      if (method === 'GET' && path === ADMIN_PAGE) {
        adminReads.push({ role, memberId, version: draft?.version ?? null });
        if (role !== 'ADMIN') return json(response, 403, null, 'SECURITY_005');
        return draft ? json(response, 200, draft) : json(response, 404, null, 'PAGE_DOCUMENT_001');
      }
      if (method === 'GET' && (action === 'publications' || versionDetail)) {
        if (role !== 'ADMIN') return json(response, 403, null, 'SECURITY_005');
        if (versionDetail) {
          const snapshot = versions.get(Number(versionDetail[1]));
          return snapshot
            ? json(response, 200, snapshot)
            : json(response, 404, null, 'PAGE_DOCUMENT_001');
        }
        assert.equal(searchParams.get('page'), '0');
        assert.equal(searchParams.get('size'), '20');
        const contents = [...publications.values()].reverse();
        return json(response, 200, {
          contents,
          page: 0,
          size: 20,
          totalElements: contents.length,
          totalPages: contents.length === 0 ? 0 : 1,
        });
      }
      if (!['POST', 'PUT'].includes(method)) return json(response, 405, null, 'COMMON_002');
      const body = await readJson(request);
      mutations.push({ method, path, role, memberId, body });
      if (role !== 'ADMIN') return json(response, 403, null, 'SECURITY_005');

      if (method === 'POST' && path === ADMIN_PAGES && !draft) {
        assert.deepEqual(body, { slug: SLUG, title: TITLE, documentJson: EMPTY_DOCUMENT });
        recordDraft({
          ...body,
          pageId: PAGE_ID,
          version: 1,
          schemaVersion: 1,
          authoredBy: memberId,
          createdAt: STAMP,
        });
        return json(response, 201, draft, null, { location: ADMIN_PAGE });
      }
      if (method === 'PUT' && path === ADMIN_PAGE && body.expectedVersion === draft?.version) {
        recordDraft({
          ...draft,
          title: body.title,
          documentJson: body.documentJson,
          schemaVersion: JSON.parse(body.documentJson).schemaVersion,
          version: draft.version + 1,
          authoredBy: memberId,
        });
        return json(response, 200, draft);
      }
      if (
        method === 'POST' &&
        action === 'publication' &&
        body.expectedVersion === draft?.version
      ) {
        publication = draft;
        const record = {
          pageId: PAGE_ID,
          version: publication.version,
          publishedBy: memberId,
          publishedAt: STAMP,
        };
        publications.set(record.version, record);
        return json(response, 200, record);
      }
      if (method === 'POST' && restoration && body.expectedVersion === draft?.version) {
        const version = Number(restoration[1]);
        if (!publications.has(version)) return json(response, 404, null, 'PAGE_DOCUMENT_001');
        if (version === draft.version) return json(response, 200, draft);
        const failure = pendingRestorationFailures.shift();
        if (failure === 'missing') return json(response, 404, null, 'PAGE_DOCUMENT_001');
        const source = versions.get(version);
        recordDraft({ ...source, version: draft.version + 1, authoredBy: memberId });
        // The gateway lost the response after the restored draft was stored.
        if (failure === 'lostResponse') return json(response, 502, null, 'GATEWAY_005');
        return json(response, 200, draft);
      }
      return json(response, 409, null, 'PAGE_DOCUMENT_021');
    }

    // Shared layout reads fall back outside the page document boundary.
    return json(response, 404, null, 'COMMON_001');
  }

  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  return {
    origin: 'http://127.0.0.1:' + server.address().port,
    adminReads,
    mutations,
    publicReads,
    catalogReads,
    publicProductReads,
    readPublished: () => publication,
    async close() {
      const closed = once(server, 'close');
      server.close();
      server.closeAllConnections();
      await closed;
      assert.deepEqual(errors, []);
    },
  };
}
