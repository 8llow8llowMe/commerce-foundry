import { ApiError } from '@cf/api-client';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  CUSTOMER_FAQ_PAGE_SIZE,
  customerFaqHref,
  loadCustomerFaqs,
  parseCustomerFaqQuery,
} from './customer-faqs';

const { serverFetch } = vi.hoisted(() => ({ serverFetch: vi.fn() }));
vi.mock('@/lib/server-api', () => ({ serverFetch }));

const item = (overrides: Record<string, unknown> = {}) => ({
  documentId: '10',
  revisionNumber: 2,
  category: { code: 'SHIPPING', name: '합성 국문 카테고리명' },
  question: 'Example question',
  answer: 'Example answer\nsecond line',
  ...overrides,
});
const page = (contents: unknown[], totalPages = 1) => ({
  contents,
  page: 0,
  size: CUSTOMER_FAQ_PAGE_SIZE,
  totalElements: contents.length,
  totalPages,
});

beforeEach(() => {
  serverFetch.mockReset();
});

describe('loadCustomerFaqs', () => {
  it.each([
    ['ko', 'KO'],
    ['en', 'EN'],
  ] as const)(
    '%s 를 %s 로 바꿔 공개 API를 토큰 없이 캐시 없이 부른다',
    async (locale, apiLocale) => {
      serverFetch.mockResolvedValue(page([item()], 4));

      expect(await loadCustomerFaqs(locale, { category: null, page: 1 })).toEqual({
        kind: 'loaded',
        items: [
          {
            documentId: '10',
            category: 'SHIPPING',
            question: 'Example question',
            answer: 'Example answer\nsecond line',
          },
        ],
        totalPages: 4,
      });
      expect(serverFetch).toHaveBeenCalledWith(
        `/api/v1/support/faqs?locale=${apiLocale}&page=0&size=${CUSTOMER_FAQ_PAGE_SIZE}`,
        { cache: 'no-store', signal: expect.any(AbortSignal) },
        { anonymous: true },
      );
    },
  );

  it('카테고리와 1부터 세는 화면 페이지를 0부터 세는 API 페이지로 보낸다', async () => {
    serverFetch.mockResolvedValue(page([], 0));

    expect(await loadCustomerFaqs('ko', { category: 'SIZE', page: 3 })).toEqual({
      kind: 'loaded',
      items: [],
      totalPages: 0,
    });
    expect(serverFetch.mock.calls[0]?.[0]).toBe(
      `/api/v1/support/faqs?locale=KO&category=SIZE&page=2&size=${CUSTOMER_FAQ_PAGE_SIZE}`,
    );
  });

  it('형식이 틀리거나 중복된 항목은 빼고, 모르는 카테고리는 라벨 없이 남긴다', async () => {
    serverFetch.mockResolvedValue(
      page([
        item({ documentId: '1' }),
        item({ documentId: '2', category: { code: 'FUTURE_CODE' } }),
        item({ documentId: '3', category: null }),
        item({ documentId: 4 }),
        item({ documentId: ' ' }),
        item({ documentId: '5', revisionNumber: '1' }),
        item({ documentId: '6', revisionNumber: -1 }),
        item({ documentId: '7', question: '' }),
        item({ documentId: '8', answer: null }),
        item({ documentId: '1', question: 'Duplicate' }),
        null,
        'not-an-object',
      ]),
    );

    const result = await loadCustomerFaqs('ko', { category: null, page: 1 });
    expect(result.kind === 'loaded' && result.items).toEqual([
      expect.objectContaining({ documentId: '1', category: 'SHIPPING' }),
      expect.objectContaining({ documentId: '2', category: null }),
      expect.objectContaining({ documentId: '3', category: null }),
    ]);
  });

  it.each([
    ['null 본문', null],
    ['배열 본문', []],
    ['contents 누락', { totalPages: 1 }],
    ['contents 가 배열이 아님', { contents: {}, totalPages: 1 }],
    ['totalPages 누락', { contents: [] }],
    ['음수 totalPages', { contents: [], totalPages: -1 }],
    ['소수 totalPages', { contents: [], totalPages: 1.5 }],
    ['항목이 모두 형식 오류', { contents: [{ documentId: 1 }, null], totalPages: 1 }],
  ])('%s 응답은 unavailable', async (_case, body) => {
    serverFetch.mockResolvedValue(body);
    expect(await loadCustomerFaqs('en', { category: null, page: 1 })).toEqual({
      kind: 'unavailable',
    });
  });

  it.each([
    ['locale 누락', new ApiError('server', 400, 'SUPPORT_102', 'fixture')],
    ['형식 오류', new ApiError('server', 400, 'SUPPORT_198', 'fixture')],
    ['장애', new ApiError('unavailable', 503, null, null)],
    ['연결 실패', new ApiError('network', 0, null, null)],
    ['시간 초과', new DOMException('fixture timeout', 'TimeoutError')],
    ['알 수 없는 예외', new Error('fixture')],
  ])('%s 는 unavailable', async (_case, cause) => {
    serverFetch.mockRejectedValue(cause);
    expect(await loadCustomerFaqs('ko', { category: null, page: 1 })).toEqual({
      kind: 'unavailable',
    });
  });
});

describe('parseCustomerFaqQuery · customerFaqHref', () => {
  it('알려진 카테고리와 양의 정수 페이지만 받아들인다', () => {
    expect(parseCustomerFaqQuery({ faqCategory: 'EXCHANGE_REFUND', faqPage: '12' })).toEqual({
      category: 'EXCHANGE_REFUND',
      page: 12,
    });
    expect(parseCustomerFaqQuery({ faqCategory: ['SIZE', 'OTHER'], faqPage: ['2', '3'] })).toEqual({
      category: 'SIZE',
      page: 2,
    });
    for (const faqPage of ['0', '-1', 'abc', '1.5', '1e3', '', '99999', '123456']) {
      expect(parseCustomerFaqQuery({ faqPage }).page).toBe(1);
    }
    expect(parseCustomerFaqQuery({ faqPage: '10000' }).page).toBe(10000);
    for (const faqCategory of ['size', 'UNKNOWN', '', 'toString']) {
      expect(parseCustomerFaqQuery({ faqCategory }).category).toBeNull();
    }
    // 다른 화면 쿼리(category · page)와 섞지 않는다
    expect(parseCustomerFaqQuery({ category: 'SIZE', page: '3' })).toEqual({
      category: null,
      page: 1,
    });
  });

  it('기본값은 쿼리에서 빼고 FAQ 섹션으로 이동하는 주소를 만든다', () => {
    expect(customerFaqHref({ category: null, page: 1 })).toBe('/customer-care#customer-care-faq');
    expect(customerFaqHref({ category: 'SIZE', page: 1 })).toBe(
      '/customer-care?faqCategory=SIZE#customer-care-faq',
    );
    expect(customerFaqHref({ category: null, page: 2 })).toBe(
      '/customer-care?faqPage=2#customer-care-faq',
    );
    expect(customerFaqHref({ category: 'OTHER', page: 3 })).toBe(
      '/customer-care?faqCategory=OTHER&faqPage=3#customer-care-faq',
    );
  });
});
