import { beforeEach, describe, expect, it, vi } from 'vitest';
import { generateMetadata } from '@/app/[locale]/products/[productId]/page';
import { fetchLookProducts, fetchProductLooks } from './look-products';
import { loadShippingNotice } from './load-shipping-notice';
import { loadSizeChart } from './load-size-chart';

// 게이트웨이 규칙 그대로 — 토큰이 붙은 요청은 공개 경로여도 401 이고, 없으면 공개 응답이다(BE security-guide §7)
const token = vi.hoisted(() => ({ value: undefined as string | undefined }));
vi.mock('next/headers', () => ({
  cookies: async () => ({ get: () => (token.value ? { value: token.value } : undefined) }),
}));
const language = vi.hoisted(() => ({ value: 'ko' }));
vi.mock('next/root-params', () => ({ locale: async () => language.value }));

const krw = (amount: number) => ({ currency: 'KRW', amount });
const BODIES: Record<string, unknown> = {
  '/api/v1/products/1': {
    productId: '1',
    name: '합성 상품',
    thumbnail: null,
    images: [],
    salePrice: krw(39000),
    listPrice: null,
    discountRate: null,
    saleStatus: { code: 'ON_SALE', name: '판매중', description: '' },
    optionGroups: [],
    skus: [],
    customOrder: null,
    preorder: null,
  },
  '/api/v1/products/1/looks': {
    looks: [{ lookId: '9', title: '합성 룩', description: null, image: null, items: [] }],
  },
  '/api/v1/products/1/size-chart': {
    productId: '1',
    templateId: '5',
    templateName: '합성 사이즈표',
    baseUnit: { code: 'CM', name: 'cm' },
    displayUnit: { code: 'CM', name: 'cm' },
    note: null,
    columns: [{ columnId: '6', name: '합성 가슴', description: null, displayOrder: 0 }],
    rows: [{ sizeLabel: 'M', displayOrder: 0, cells: [{ columnId: '6', value: 100 }] }],
  },
  '/api/v1/shipping-fees/policy': {
    baseFee: krw(3000),
    freeShippingThreshold: krw(77000),
    remoteAreas: [],
    customsNotice: null,
    international: false,
  },
};

BODIES['/api/v1/shipping-fees/international-policy'] = {
  baseFee: { currency: 'USD', amount: 1500 },
  freeShippingThreshold: null,
  remoteAreas: [],
  customsNotice: '합성 관세 안내',
  international: true,
};

const gateway = vi.fn(async (input: string | URL | Request, init?: RequestInit) => {
  const { pathname } = new URL(String(input));
  const authorized = new Headers(init?.headers).has('authorization');
  return Response.json(
    {
      dataHeader: {
        success: !authorized,
        resultCode: authorized ? 'SECURITY_004' : null,
        resultMessage: null,
        fieldErrors: null,
      },
      dataBody: authorized ? null : (BODIES[pathname] ?? null),
    },
    { status: authorized ? 401 : 200 },
  );
});

beforeEach(() => {
  language.value = 'ko';
  gateway.mockClear();
  vi.stubGlobal('fetch', gateway);
});

const READS: [string, () => Promise<unknown>][] = [
  [
    '상품 상세 화면',
    () =>
      generateMetadata({
        params: Promise.resolve({ locale: 'ko', productId: '1' }),
        searchParams: Promise.resolve({}),
      }),
  ],
  ['룩 구성품', async () => [...(await fetchLookProducts(['1']))]],
  ['상품별 룩', () => fetchProductLooks('1')],
  ['사이즈표', () => loadSizeChart('1')],
  ['국내 배송비 안내', () => loadShippingNotice()],
  [
    '해외 배송비 안내',
    () => {
      language.value = 'en';
      return loadShippingNotice();
    },
  ],
];

describe('막힌 토큰이 쿠키에 남은 기기의 공개 조회 (#1941)', () => {
  it.each(READS)('%s 는 비회원과 같은 답을 받는다', async (_, read) => {
    token.value = undefined;
    const guest = await read();
    const guestCalls = gateway.mock.calls.length;
    gateway.mockClear();
    token.value = 'blocked';
    const member = await read();

    expect(JSON.stringify(guest)).toMatch(/합성|3,000/);
    expect(member).toEqual(guest);
    expect(guestCalls).toBeGreaterThan(0);
    expect(gateway).toHaveBeenCalledTimes(guestCalls * 2);
    // 다시 부른 요청도 저장하지 않는다 — 회원 요청과 캐시가 섞일 일이 없다
    for (const [, init] of gateway.mock.calls) expect(init?.cache).toBe('no-store');
  });
});
