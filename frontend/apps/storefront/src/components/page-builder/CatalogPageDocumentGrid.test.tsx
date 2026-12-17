import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { en } from '@/lib/i18n/dictionaries/en';
import { CatalogPageDocumentGrid } from './CatalogPageDocumentGrid';

const cookies = vi.hoisted(() => vi.fn());
vi.mock('next/headers', () => ({ cookies }));
vi.mock('next/root-params', () => ({ locale: async () => 'en' }));

const fetch = vi.fn<typeof globalThis.fetch>();

beforeEach(() => {
  cookies.mockReset();
  cookies.mockResolvedValue({ get: () => ({ value: 'synthetic-customer-token' }) });
  fetch.mockReset();
  vi.stubGlobal('fetch', fetch);
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

const spans = { desktopSpan: 6, mobileSpan: 12 };
const product = (productId: string) => ({ ...spans, type: 'product', productId });
const look = (lookId: string) => ({ ...spans, type: 'look', lookId });
const group = (...children: unknown[]) => ({ ...spans, type: 'group', children });
const text = (value: string) => ({ ...spans, type: 'text', runs: [{ text: value, marks: [] }] });
const document = (blocks: unknown[]) => JSON.stringify({ schemaVersion: 1, blocks });
const productPath = (id: string) => `/api/v1/products/${id}`;
const lookPath = (id: string) => `/api/v1/looks/${id}`;

const money = (amount: number) => ({ amount, currency: 'USD' });
const productDetail = (productId: string) => ({
  productId,
  name: 'Synthetic cotton dress',
  thumbnail: { imageId: '99', url: '/images/cotton.jpg', altText: 'Cotton dress front' },
  salePrice: money(8400),
  listPrice: money(12000),
  discountRate: 30,
  saleStatus: { code: 'ON_SALE', name: 'Available', description: '' },
  customOrder: null,
  preorder: { expectedShipDate: null },
  descriptionHtml: '<script>description-detail-only</script>',
  skus: [
    { saleStatus: { code: 'ON_SALE' }, additionalPrice: money(1200) },
    { saleStatus: { code: 'SOLD_OUT' }, additionalPrice: money(1700) },
    { saleStatus: { code: 'STOP_SELLING' }, additionalPrice: money(0) },
  ],
});
const lookDetail = (lookId: string) => ({
  lookId,
  title: 'Synthetic autumn look',
  image: { url: 'https://media.example.test/look.jpg', width: 480, height: 640 },
  products: [{ productId: '22' }],
});

function success(dataBody: unknown) {
  return Response.json({
    dataHeader: { success: true, resultCode: null, resultMessage: null },
    dataBody,
  });
}

function failure(status: number, resultCode: string) {
  return Response.json(
    {
      dataHeader: { success: false, resultCode, resultMessage: 'Synthetic failure' },
      dataBody: null,
    },
    { status },
  );
}

function respond(routes: Record<string, (init?: RequestInit) => Response | Promise<Response>>) {
  fetch.mockImplementation(async (input, init) => {
    const route = routes[new URL(String(input)).pathname];
    if (!route) throw new Error('Unexpected catalog request');
    return route(init);
  });
}

async function renderDocument(documentJson: string) {
  const grid = await CatalogPageDocumentGrid({ documentJson });
  return renderToStaticMarkup(
    <LocaleProvider locale="en" prefix="/en" dict={en}>
      {grid}
    </LocaleProvider>,
  );
}

const render = (...blocks: unknown[]) => renderDocument(document(blocks));

describe('CatalogPageDocumentGrid', () => {
  it('깊은 그룹의 중복까지 종류별로 한 번씩 익명 조회하고 첫 HTML에 문서 순서대로 그린다', async () => {
    const id = '9223372036854775807';
    const timeout = vi.spyOn(AbortSignal, 'timeout');
    respond({
      [productPath(id)]: () => success(productDetail(id)),
      [lookPath(id)]: () => success(lookDetail(id)),
    });

    const blocks = [
      look(id),
      group(product(id), group(text('A spring edit'), product(id), look(id))),
    ];
    const html = await render(...blocks);
    expect(fetch.mock.calls.map(([input]) => new URL(String(input)).pathname).sort()).toEqual([
      lookPath(id),
      productPath(id),
    ]);
    expect(timeout.mock.calls).toEqual([[3000], [3000]]);
    for (const [, init] of fetch.mock.calls) {
      const headers = new Headers(init?.headers);
      expect(init).toMatchObject({
        method: 'GET',
        cache: 'no-store',
        signal: expect.any(AbortSignal),
      });
      expect(headers.get('accept-language')).toBe('en');
      expect(headers.has('authorization')).toBe(false);
      expect(headers.has('cookie')).toBe(false);
    }
    expect(cookies).not.toHaveBeenCalled();
    expect(Array.from(html.matchAll(/data-block-type="([^"]+)"/g), (match) => match[1])).toEqual([
      'look',
      'group',
      'product',
      'group',
      'text',
      'product',
      'look',
    ]);
    expect(html).toContain(`href="/en/products/${id}"`);
    expect(html).toContain('alt="Cotton dress front"');
    expect(html).toContain('alt="Synthetic autumn look" width="480" height="640"');
    expect(html).toContain('Synthetic cotton dress');
    expect(html).toContain('$84.00<span aria-hidden="true">~</span>');
    expect(html).toContain('$120.00');
    expect(html).toContain('30%');
    expect(html).toContain(en.product.preorder.label);
    expect(html).not.toMatch(/description-detail-only|Synthetic failure/);

    // 새 렌더는 이전 성공 응답을 공유하지 않는다.
    await render(...blocks);
    expect(fetch).toHaveBeenCalledTimes(4);
  });

  it('숨김, 조회 실패, 형식 오류 또는 다른 아이디를 받은 칸만 생략한다', async () => {
    respond({
      [productPath('1')]: () => failure(404, 'PRODUCT_001'),
      [lookPath('2')]: () => failure(404, 'LOOK_001'),
      [productPath('3')]: () => failure(403, 'GATEWAY_002'),
      [lookPath('4')]: () => failure(503, 'COMMON_000'),
      [productPath('5')]: () => Promise.reject(new TypeError('Synthetic network failure')),
      [lookPath('6')]: () => Response.json(lookDetail('6')),
      [productPath('7')]: () => success(productDetail('8')),
      [lookPath('7')]: () => success(lookDetail('8')),
      [lookPath('8')]: () => success(lookDetail('8')),
      [productPath('8')]: () =>
        success({
          ...productDetail('8'),
          thumbnail: null,
          saleStatus: { code: 'STOP_SELLING', name: 'No longer sold', description: '' },
        }),
    });

    const html = await render(
      text('Before references'),
      group(product('1'), look('2'), product('3'), look('4')),
      group(product('5'), look('6'), product('7'), look('7')),
      product('8'),
      look('8'),
      text('After references'),
    );
    expect(fetch).toHaveBeenCalledTimes(10);
    expect(html).toMatch(
      /Before references.*No longer sold.*Synthetic autumn look.*After references/,
    );
    expect(html).toContain(en.product.imagePending);
    expect(html.match(/data-reference-id="8"/g)).toHaveLength(2);
    expect(html).not.toMatch(
      /data-reference-id="[1-7]"|data-block-type="group"|Synthetic failure|>~</,
    );
  });

  it('응답이 지연된 조회를 중단하고 성공한 형제를 그린다', async () => {
    const timeout = AbortSignal.timeout;
    vi.spyOn(AbortSignal, 'timeout').mockImplementation(() => timeout(5));
    let aborted = false;
    respond({
      [productPath('1')]: (init) =>
        new Promise((_, reject) => {
          init?.signal?.addEventListener(
            'abort',
            () => {
              aborted = true;
              reject(init.signal?.reason);
            },
            { once: true },
          );
        }),
      [lookPath('1')]: () => success(lookDetail('1')),
    });

    const html = await render(product('1'), look('1'));
    expect(aborted).toBe(true);
    expect(html).toContain('data-block-type="look"');
    expect(html).not.toContain('data-block-type="product"');
  });

  it.each([
    { salePrice: money(Number.MAX_SAFE_INTEGER + 1) },
    { salePrice: { amount: 8400, currency: 'EUR' } },
    { listPrice: { amount: 12000, currency: 'KRW' } },
    { listPrice: null },
    { saleStatus: { code: 'DRAFT', name: 'Draft', description: '' } },
    { thumbnail: { imageId: '1', url: 'https://name:password@media.example.test/cotton.jpg' } },
  ])('표시용 상품 필드가 잘못되면 상품을 생략한다 (%j)', async (invalid) => {
    respond({ [productPath('1')]: () => success({ ...productDetail('1'), ...invalid }) });
    expect(await render(product('1'))).toBe('');
  });

  it.each([
    'http://localhost/look.jpg',
    'HTTP://LOCALHOST:9000/look.jpg',
    'http://127.0.0.1:9000/look.jpg',
    'http://[::1]:9000/look.jpg',
    'HTTPS://media.example.test/look.jpg',
  ])('공개 미디어 계약의 주소를 상품과 룩의 첫 HTML에 그린다 (%s)', async (url) => {
    respond({
      [productPath('1')]: () =>
        success({ ...productDetail('1'), thumbnail: { imageId: '1', url } }),
      [lookPath('1')]: () => success({ ...lookDetail('1'), image: { url } }),
    });
    const html = await render(product('1'), look('1'));
    expect(html.split(`src="${url}"`)).toHaveLength(3);
  });

  it.each([
    'javascript:alert(1)',
    'data:image/svg+xml,unsafe',
    '//media.example.test/look.jpg',
    '/\\media.example.test/look.jpg',
    'http://media.example.test/look.jpg',
    'http://localhost.example.test/look.jpg',
    'http://mylocalhost/look.jpg',
    'http://localhost./look.jpg',
    'http://name:password@localhost/look.jpg',
    'http://@localhost/look.jpg',
    'http://localhost@media.example.test/look.jpg',
    'http://localhost:65536/look.jpg',
    'http://localhost:wrong/look.jpg',
    'http://127.1/look.jpg',
    'http://2130706433/look.jpg',
    'http://0177.0.0.1/look.jpg',
    'http://0x7f000001/look.jpg',
    'http://%6cocalhost/look.jpg',
    'http://[0:0:0:0:0:0:0:1]/look.jpg',
    'http://localhost/look image.jpg',
    'http://local\thost/look.jpg',
    'http://localhost/look\u0000.jpg',
    'http://localhost\\look.jpg',
    '/look\u007f.jpg',
    'https://name:password@media.example.test/look.jpg',
    'https://[broken/look.jpg',
  ])('안전하지 않은 대표 주소를 받은 룩을 생략한다 (%s)', async (url) => {
    respond({ [lookPath('1')]: () => success({ ...lookDetail('1'), image: { url } }) });
    expect(await render(look('1'))).toBe('');
  });

  it('문서가 비었거나 렌더링할 참조가 없으면 조회하지 않는다', async () => {
    expect(await renderDocument('invalid JSON')).toBe('');
    expect(await renderDocument('{"schemaVersion":2,"blocks":[]}')).toBe('');
    expect(await render()).toBe('');
    expect(
      await render(
        text('Only text'),
        product('01'),
        { ...look('1'), mobileSpan: 0 },
        { ...group(product('2')), type: 'unknown' },
        group(group(group(group(look('3'))))),
      ),
    ).toContain('Only text');
    expect(fetch).not.toHaveBeenCalled();
  });

  it('slug 없이 단독으로 그리면 스키마 2 이미지 블록을 조회 · 표시하지 않는다', async () => {
    const image = {
      ...spans,
      type: 'image',
      assetId: '0f8fad5b-d9cb-469f-a165-70867728950e',
      decorative: false,
      alt: { ko: '국문', en: 'Synthetic alt' },
    };
    const html = await renderDocument(
      JSON.stringify({ schemaVersion: 2, blocks: [image, text('Text after image')] }),
    );
    expect(html).toContain('Text after image');
    expect(html).not.toMatch(/<img\b|data-block-type="image"|Synthetic alt/);
    expect(fetch).not.toHaveBeenCalled();
  });
});
