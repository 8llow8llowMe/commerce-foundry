import { ApiError } from '@cf/api-client';
import { renderToStaticMarkup } from 'react-dom/server';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { CUSTOMER_CARE_PATH, customerCareContact, customerCareLinks } from '@/lib/customer-care';
import { getDictionary } from '@/lib/i18n/dictionaries';
import type { StoreProfileState } from '@/lib/store-profile';
import CustomerCarePage, { generateMetadata } from './page';

const { getI18n, loadStoreProfile, localeAlternates, serverFetch } = vi.hoisted(() => ({
  getI18n: vi.fn(),
  localeAlternates: vi.fn(),
  loadStoreProfile: vi.fn<() => Promise<StoreProfileState>>(),
  serverFetch: vi.fn(),
}));
vi.mock('@/lib/i18n/server', () => ({ getI18n, localeAlternates }));
vi.mock('@/lib/store-profile', () => ({ loadStoreProfile }));
vi.mock('@/lib/env', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/lib/env')>()),
  supportWidgetEnabled: false,
}));
vi.mock('@/lib/server-api', () => ({ serverFetch }));

const registered = {
  kind: 'registered',
  profile: {
    storeName: 'Example',
    companyName: 'Example company',
    representativeName: 'Example representative',
    countryCode: 'KR',
    businessRegistrationNumber: '000-00-00000',
    mailOrderRegistrationNumber: null,
    address: 'Example address',
    customerServiceEmail: 'care+orders@example.test',
    customerServicePhone: '+1 (000) 000-0000',
    customerServiceHours: 'Untranslated hours fixture',
  },
} satisfies StoreProfileState;

const label = getDictionary('ko').customerCare.title;
const emptyFaqPage = { contents: [], page: 0, size: 10, totalElements: 0, totalPages: 0 };
const shop = { href: '/shop', label: 'Shop', description: '' };
const terms = { href: '/terms', label: 'Terms' };
const fallback = {
  store: registered,
  menu: { kind: 'unpublished' },
  navigation: [shop],
  footerLinks: [terms],
  label,
} as const satisfies Parameters<typeof customerCareLinks>[0];

const fetchShippingPolicy = vi.fn();
const fetchGuide = vi.fn();
const fetchFaqs = vi.fn();

function i18n(locale: 'ko' | 'en') {
  const href = (path: string) => (locale === 'en' ? `/en${path}` : path);
  return { locale, dict: getDictionary(locale), href };
}

function loadPage(searchParams: Record<string, string | string[]> = {}) {
  return CustomerCarePage({
    params: Promise.resolve({ locale: 'ko' }),
    searchParams: Promise.resolve(searchParams),
  });
}

beforeEach(() => {
  getI18n.mockReset().mockResolvedValue(i18n('ko'));
  loadStoreProfile.mockReset();
  localeAlternates.mockReset();
  fetchShippingPolicy.mockReset().mockResolvedValue(null);
  fetchGuide.mockReset().mockResolvedValue(null);
  fetchFaqs.mockReset().mockResolvedValue(emptyFaqPage);
  serverFetch.mockReset().mockImplementation((path: string) => {
    if (path.startsWith('/api/v1/store/customer-care-guides?')) return fetchGuide();
    if (path.startsWith('/api/v1/support/faqs?')) return fetchFaqs(path);
    return fetchShippingPolicy();
  });
});

describe('고객센터 화면', () => {
  it.each(['ko', 'en'] as const)(
    '%s 공개 공용 연락처를 이 언어의 제목과 함께 표시한다',
    async (locale) => {
      const dict = getDictionary(locale);
      getI18n.mockResolvedValue(i18n(locale));
      loadStoreProfile.mockResolvedValue(registered);

      const html = renderToStaticMarkup(await loadPage());
      expect(html).toContain(`>${dict.customerCare.title}</h1>`);
      expect(html).toContain(dict.customerCare.email);
      expect(html).toContain('href="mailto:care%2Borders@example.test"');
      expect(html).toContain(dict.customerCare.phone);
      expect(html).toContain('href="tel:+10000000000"');
      expect(html).not.toContain(registered.profile.customerServiceHours);
      expect(html).not.toContain(dict.customerCare.shippingHeading);
      const alternates = { canonical: locale === 'ko' ? CUSTOMER_CARE_PATH : '/en/customer-care' };
      localeAlternates.mockResolvedValue(alternates);
      expect(await generateMetadata()).toEqual({ title: dict.customerCare.title, alternates });
      expect(localeAlternates).toHaveBeenCalledWith(CUSTOMER_CARE_PATH);
    },
  );

  it.each<StoreProfileState>([{ kind: 'unregistered' }, { kind: 'unavailable' }])(
    '공개 정보를 읽을 수 없으면 404로 처리한다 (%j)',
    async (store) => {
      loadStoreProfile.mockResolvedValue(store);
      await expect(loadPage()).rejects.toThrow('NEXT_HTTP_ERROR_FALLBACK;404');
      expect(serverFetch).not.toHaveBeenCalled();
      expect(await generateMetadata()).toMatchObject({ robots: { index: false } });
      expect(localeAlternates).not.toHaveBeenCalled();
    },
  );

  it('메일 헤더와 다중 수신자 구분자를 거르고 유효하지 않은 전화는 빼고 표시한다', async () => {
    for (const customerServiceEmail of [
      'care@example.test?bcc=other@example.test',
      'care,other@example.test',
      'care@example.test#fragment',
      'care\n@example.test',
    ]) {
      expect(
        customerCareContact({
          ...registered,
          profile: { ...registered.profile, customerServiceEmail },
        }),
      ).toBeNull();
    }
    loadStoreProfile.mockResolvedValue({
      ...registered,
      profile: {
        ...registered.profile,
        customerServiceEmail: 'care#tag?percent%0A@example.test',
        customerServicePhone: '000-0000;ext=9',
      },
    });
    const html = renderToStaticMarkup(await loadPage());
    expect(html).toContain('mailto:care%23tag%3Fpercent%250A@example.test');
    expect(html).not.toContain('tel:');
  });
});

const domestic = {
  baseFee: { amount: 3000, currency: 'KRW' },
  freeShippingThreshold: { amount: 50000, currency: 'KRW' },
  remoteAreas: [
    { name: '합성 권역', surcharge: { amount: 2500, currency: 'KRW' } },
    { name: '잘못된 통화 권역', surcharge: { amount: 99, currency: 'USD' } },
  ],
};
const international = {
  baseFee: { amount: 0, currency: 'USD' },
  freeShippingThreshold: { amount: 10000, currency: 'USD' },
  customsNotice: 'Untranslated customs fixture',
  zones: [
    {
      countryCodes: ['US'],
      rates: [{ maxWeightGrams: 500, fee: { amount: 900, currency: 'USD' } }],
    },
    {
      countryCodes: ['JP'],
      rates: [{ maxWeightGrams: 500, fee: { amount: 900, currency: 'KRW' } }],
    },
  ],
};

describe('고객센터 배송비 안내', () => {
  it('국문에는 검증된 국내 기본료, 할인 후 기준 및 도서산간 추가료를 표시한다', async () => {
    loadStoreProfile.mockResolvedValue(registered);
    fetchShippingPolicy.mockResolvedValue(domestic);

    const html = renderToStaticMarkup(await loadPage());
    expect(fetchShippingPolicy).toHaveBeenCalledTimes(1);
    expect(serverFetch).toHaveBeenCalledWith(
      '/api/v1/shipping-fees/policy',
      { signal: expect.any(AbortSignal) },
      { anonymous: true },
    );
    expect(html).toContain('>국내 배송비</h2>');
    expect(html).toContain('기본 배송비 3,000원');
    expect(html).toContain('할인 후 상품 합계가 50,000원 이상이면 기본 배송비가 면제됩니다.');
    expect(html).toContain('합성 권역 2,500원');
    expect(html).not.toContain('잘못된 통화 권역');
  });

  it('국내 무료 기본료와 null 기준도 확인된 정책으로 표시한다', async () => {
    loadStoreProfile.mockResolvedValue(registered);
    fetchShippingPolicy.mockResolvedValue({
      ...domestic,
      baseFee: { amount: 0, currency: 'KRW' },
      freeShippingThreshold: null,
    });

    const html = renderToStaticMarkup(await loadPage());
    expect(html).toContain('기본 배송비 0원');
    expect(html).not.toContain('할인 후 상품 합계');
    expect(html).toContain('합성 권역 2,500원');
  });

  it('영문에는 대상 국가, 무게 요금 조건과 기본료가 0이어도 적용되는 무료 기준을 표시한다', async () => {
    getI18n.mockResolvedValue(i18n('en'));
    loadStoreProfile.mockResolvedValue(registered);
    fetchShippingPolicy.mockResolvedValue(international);

    const html = renderToStaticMarkup(await loadPage());
    expect(fetchShippingPolicy).toHaveBeenCalledTimes(1);
    expect(serverFetch).toHaveBeenCalledWith(
      '/api/v1/shipping-fees/international-policy',
      { signal: expect.any(AbortSignal) },
      { anonymous: true },
    );
    expect(html).toContain('>International shipping fees</h2>');
    expect(html).toContain('$0.00');
    expect(html).toContain('Eligible destinations: United States');
    expect(html).toContain('The base and weight-based shipping fees are waived');
    expect(html).toContain('$100.00');
    expect(html).not.toContain('Japan');
    expect(html).not.toContain(international.customsNotice);
  });

  it.each([
    ['지원하지 않는 국내 통화', 'ko', { ...domestic, baseFee: { amount: 300, currency: 'USD' } }],
    ['지원하지 않는 해외 통화', 'en', { ...international, baseFee: domestic.baseFee }],
    ['기준 통화 불일치', 'ko', { ...domestic, freeShippingThreshold: international.baseFee }],
    ['기준 필드 누락', 'ko', { baseFee: domestic.baseFee }],
    ['음수 요금', 'ko', { ...domestic, baseFee: { amount: -1, currency: 'KRW' } }],
    ['최소 화폐 단위 소수', 'ko', { ...domestic, baseFee: { amount: 1.1, currency: 'KRW' } }],
    [
      '배송할 수 있는 해외 국가 없음',
      'en',
      { ...international, zones: [{ ...international.zones[0], countryCodes: ['KR', 'ZZ'] }] },
    ],
    [
      '확인된 요금표 없음',
      'en',
      { ...international, zones: [{ countryCodes: ['US'], rates: [] }] },
    ],
    ['미등록 정책', 'ko', null],
    ['해외 정책 꺼짐', 'en', null],
  ] as const)('%s이면 배송비 섹션만 숨긴다', async (_case, locale, policy) => {
    const dict = getDictionary(locale);
    getI18n.mockResolvedValue(i18n(locale));
    loadStoreProfile.mockResolvedValue(registered);
    fetchShippingPolicy.mockResolvedValue(policy);

    const html = renderToStaticMarkup(await loadPage());
    expect(html).not.toContain(dict.customerCare.shippingHeading);
    expect(html).toContain('href="mailto:care%2Borders@example.test"');
  });

  it('배송 정책 조회 실패에도 기존 연락처는 유지한다', async () => {
    loadStoreProfile.mockResolvedValue(registered);
    fetchShippingPolicy.mockRejectedValue(new Error('fixture network failure'));

    const html = renderToStaticMarkup(await loadPage());
    expect(html).not.toContain(getDictionary('ko').customerCare.shippingHeading);
    expect(html).toContain('href="mailto:care%2Borders@example.test"');
  });
});

const publishedAt = '2026-12-03T00:00:00Z';
const koGuide = {
  locale: 'ko',
  publishedAt,
  deliveryPeriodText: '합성 배송 안내\n\t<b>다음 줄</b>',
  exchangeReturnText: '합성 교환 안내',
} as const;
const enGuide = {
  locale: 'en',
  publishedAt,
  deliveryPeriodText: 'Example delivery details',
  exchangeReturnText: 'Example returns details',
} as const;

describe('고객센터 게시 안내', () => {
  beforeEach(() => {
    loadStoreProfile.mockResolvedValue(registered);
  });

  it.each([
    [koGuide, '배송 기간', '교환 및 반품', '합성 배송 안내\n\t&lt;b&gt;다음 줄&lt;/b&gt;'],
    [enGuide, 'Delivery times', 'Exchanges and returns', enGuide.deliveryPeriodText],
  ] as const)(
    '$0.locale 게시본에만 현재 언어의 본문과 링크를 표시한다',
    async (guide, deliveryHeading, returnsHeading, deliveryMarkup) => {
      getI18n.mockResolvedValue(i18n(guide.locale));
      fetchGuide.mockResolvedValue({
        ...guide,
        draft: { deliveryPeriodText: 'Unpublished fixture' },
      });
      fetchShippingPolicy.mockResolvedValue(guide.locale === 'ko' ? domestic : international);

      const html = renderToStaticMarkup(await loadPage());
      expect(fetchGuide).toHaveBeenCalledTimes(1);
      expect(serverFetch).toHaveBeenCalledWith(
        `/api/v1/store/customer-care-guides?locale=${guide.locale}`,
        { cache: 'no-store', signal: expect.any(AbortSignal) },
        { anonymous: true },
      );
      expect(html).toContain(`>${deliveryHeading}</h3>`);
      expect(html).toContain(`>${returnsHeading}</h3>`);
      expect(html).toContain('href="#delivery-period"');
      expect(html).toContain('href="#exchange-return"');
      expect(html).not.toContain('next=%2Fcustomer-care%23');
      expect(html).toContain('id="delivery-period"');
      expect(html).toContain('id="exchange-return"');
      expect(html).toContain('whitespace-pre-wrap');
      expect(html).toContain(deliveryMarkup);
      expect(html).toContain(guide.exchangeReturnText);
      expect(html).toContain(getDictionary(guide.locale).customerCare.guideSearch);
      expect(html).toContain('href="#customer-care-contact"');
      expect(html).toContain('href="mailto:care%2Borders@example.test"');
      expect(html).toContain(getDictionary(guide.locale).customerCare.shippingHeading);
      expect(html).not.toContain('<b>다음 줄</b>');
      expect(html).not.toContain('Unpublished fixture');
    },
  );

  it.each([
    ['delivery-period', 'exchange-return', { deliveryPeriodText: koGuide.deliveryPeriodText }],
    [
      'exchange-return',
      'delivery-period',
      { deliveryPeriodText: ' \n\t ', exchangeReturnText: koGuide.exchangeReturnText },
    ],
  ] as const)('%s 안내만 있으면 해당 링크와 섹션만 표시한다', async (shown, hidden, fields) => {
    fetchGuide.mockResolvedValue({ locale: 'ko', publishedAt, ...fields });
    fetchShippingPolicy.mockRejectedValue(new Error('fixture shipping failure'));

    const html = renderToStaticMarkup(await loadPage());
    expect(html).toContain(`href="#${shown}"`);
    expect(html).toContain(`id="${shown}"`);
    expect(html).not.toContain(`href="#${hidden}"`);
    expect(html).not.toContain(`id="${hidden}"`);
    expect(html).not.toContain(getDictionary('ko').customerCare.shippingHeading);
    expect(html).toContain('href="mailto:care%2Borders@example.test"');
  });

  it.each([
    ['다른 언어', enGuide],
    ['게시 시각 없음', { ...koGuide, publishedAt: null }],
    [
      '표시할 항목 없음',
      { locale: 'ko', publishedAt, deliveryPeriodText: ' ', exchangeReturnText: null },
    ],
  ] as const)('%s 응답에서 안내 링크는 숨기고 연락처와 배송비는 유지한다', async (_case, body) => {
    fetchGuide.mockResolvedValue(body);
    fetchShippingPolicy.mockResolvedValue(domestic);

    const html = renderToStaticMarkup(await loadPage());
    expect(html).not.toContain('href="#delivery-period"');
    expect(html).not.toContain('href="#exchange-return"');
    expect(html).not.toContain('id="delivery-period"');
    expect(html).not.toContain('id="exchange-return"');
    expect(html).toContain('href="mailto:care%2Borders@example.test"');
    expect(html).toContain('기본 배송비 3,000원');
  });

  it.each([
    ['미게시', new ApiError('notFound', 404, 'CUSTOMER_CARE_GUIDE_001', null)],
    ['장애', new ApiError('unavailable', 503, null, null)],
    ['시간 초과', new DOMException('fixture timeout', 'TimeoutError')],
  ] as const)(
    '%s는 미게시와 장애를 구분하고 영어 연락처 및 기존 페이지를 보존한다',
    async (scenario, cause) => {
      getI18n.mockResolvedValue(i18n('en'));
      fetchGuide.mockRejectedValue(cause);
      fetchShippingPolicy.mockResolvedValue(international);

      const html = renderToStaticMarkup(await loadPage());
      expect(fetchGuide).toHaveBeenCalledTimes(1);
      expect(serverFetch.mock.calls.map(([path]) => path)).not.toContain(
        '/api/v1/store/customer-care-guides?locale=ko',
      );
      expect(html).not.toContain('href="#delivery-period"');
      expect(html).not.toContain('href="#exchange-return"');
      expect(html).not.toContain('id="delivery-period"');
      expect(html).not.toContain('id="exchange-return"');
      expect(html).toContain('href="mailto:care%2Borders@example.test"');
      expect(html).toContain('International shipping fees');
      const copy = getDictionary('en').customerCare;
      expect(html).toContain(scenario === '미게시' ? copy.guideEmpty : copy.guideUnavailable);
      expect(html).not.toContain(scenario === '미게시' ? copy.guideUnavailable : copy.guideEmpty);
      expect(html).toContain('href="#customer-care-contact"');
      expect(html).not.toContain('fixture timeout');
    },
  );
});

describe('고객센터 진입 링크', () => {
  it.each(['ko', 'en'] as const)(
    '%s 게시본이 없거나 장애면 기본 전체 메뉴와 푸터에 추가한다',
    (locale) => {
      const title = getDictionary(locale).customerCare.title;
      const expected = { href: CUSTOMER_CARE_PATH, label: title };
      for (const kind of ['unpublished', 'unavailable'] as const) {
        const actual = customerCareLinks({ ...fallback, menu: { kind }, label: title });
        expect(actual.navigation).toEqual([shop, { ...expected, description: '' }]);
        expect(actual.footerLinks).toEqual([terms, expected]);
      }
    },
  );

  it('게시하거나 비워 둔 메뉴는 유지하고 기존 푸터 진입을 중복 추가하지 않는다', () => {
    const published = { href: `/en${CUSTOMER_CARE_PATH}/`, label: 'Help', description: '' };
    const footer = { href: CUSTOMER_CARE_PATH, label: 'Help' };
    expect(
      customerCareLinks({
        ...fallback,
        menu: { kind: 'published', items: [published] },
        footerLinks: [terms, footer],
      }),
    ).toEqual({
      navigation: [{ ...published, href: CUSTOMER_CARE_PATH }],
      footerLinks: [terms, footer],
    });
    expect(
      customerCareLinks({ ...fallback, menu: { kind: 'published', items: [] } }).navigation,
    ).toEqual([]);
  });

  it('연락처가 없으면 게시한 고객센터 주소는 숨기고 관련 없는 하위 메뉴와 링크는 보존한다', () => {
    const child = { href: '/privacy', label: 'Privacy' };
    const badChild = { href: `/en${CUSTOMER_CARE_PATH}`, label: 'Help' };
    const external = {
      href: 'https://example.test/customer-care',
      label: 'External',
      external: true,
    };
    const group = {
      href: `/ko${CUSTOMER_CARE_PATH}/`,
      label: 'Help group',
      description: '',
      children: [badChild, child],
    };

    expect(
      customerCareLinks({
        ...fallback,
        store: { kind: 'unavailable' },
        menu: { kind: 'published', items: [shop, group, { ...external, description: '' }] },
        footerLinks: [terms, { href: CUSTOMER_CARE_PATH, label }],
      }),
    ).toEqual({
      navigation: [
        shop,
        { ...group, href: null, children: [child] },
        { ...external, description: '' },
      ],
      footerLinks: [terms],
    });
    expect(customerCareLinks({ ...fallback, store: { kind: 'unregistered' } })).toEqual({
      navigation: [shop],
      footerLinks: [terms],
    });
  });
});

const faqItem = (documentId: string, code: string, question: string, answer: string) => ({
  documentId,
  revisionNumber: 1,
  category: { code, name: '합성 국문 카테고리명' },
  question,
  answer,
});
const faqPage = (contents: unknown[], page = 0, totalPages = 1) => ({
  contents,
  page,
  size: 10,
  totalElements: contents.length,
  totalPages,
});

/** href 가 일치하는 첫 링크의 여는 태그. HTML 의 & 는 &amp; 로 나온다 */
function anchorTag(html: string, href: string): string | undefined {
  const escaped = href.replaceAll('&', '&amp;');
  return html.match(/<a\b[^>]*>/g)?.find((tag) => tag.includes(`href="${escaped}"`));
}

function anchorByText(html: string, text: string): string | undefined {
  return html.match(new RegExp(`<a\\b[^>]*>${text}</a>`))?.[0];
}

const faqPath = (path: string) => fetchFaqs.mock.calls.map(([called]) => called).at(-1) === path;

describe('고객센터 FAQ', () => {
  beforeEach(() => {
    loadStoreProfile.mockResolvedValue(registered);
  });

  it.each([
    ['ko', 'KO', '사이즈', '전체'],
    ['en', 'EN', 'Sizing', 'All'],
  ] as const)(
    '%s 게시 FAQ를 이 언어 라벨과 함께 plain text로 표시한다',
    async (locale, apiLocale, sizeLabel, allLabel) => {
      const dict = getDictionary(locale);
      getI18n.mockResolvedValue(i18n(locale));
      fetchFaqs.mockResolvedValue(
        faqPage([
          faqItem('1', 'SIZE', 'Example size question <script>alert(1)</script>', '첫 줄\n둘째 줄'),
          faqItem('2', 'FUTURE_CODE', 'Example unknown category question', 'Example answer'),
        ]),
      );

      const html = renderToStaticMarkup(await loadPage());
      expect(serverFetch).toHaveBeenCalledWith(
        `/api/v1/support/faqs?locale=${apiLocale}&page=0&size=10`,
        { cache: 'no-store', signal: expect.any(AbortSignal) },
        { anonymous: true },
      );
      expect(html).toContain(`>${dict.customerCare.faqHeading}</h2>`);
      expect(html).toContain('id="customer-care-faq"');
      expect(html).toContain('<details');
      expect(html).toContain('<summary');
      expect(html).toContain('Example size question &lt;script&gt;alert(1)&lt;/script&gt;');
      expect(html).not.toContain('<script>alert(1)</script>');
      expect(html).toContain('첫 줄\n둘째 줄');
      expect(html).toContain('whitespace-pre-line');
      expect(html).toContain(`>${sizeLabel}</span>`);
      expect(html).not.toContain('합성 국문 카테고리명');
      expect(html).toContain('Example unknown category question');
      // 필터는 전체 + 아홉 카테고리이고 지금 보기는 전체다
      const all = anchorTag(html, '/customer-care#customer-care-faq');
      expect(all).toContain('aria-current="page"');
      expect(html).toContain(`>${allLabel}</a>`);
      const size = anchorTag(html, '/customer-care?faqCategory=SIZE#customer-care-faq');
      expect(size).toBeDefined();
      expect(size).not.toContain('aria-current');
      expect(html.match(/faqCategory=/g)).toHaveLength(9);
      // 한 페이지뿐이면 페이지 이동을 그리지 않는다
      expect(html).not.toContain(dict.customerCare.faqPagination);
      expect(html).toContain('href="mailto:care%2Borders@example.test"');
    },
  );

  it('카테고리와 페이지 쿼리를 API에 전달하고 이전 · 다음 링크를 그린다', async () => {
    fetchFaqs.mockResolvedValue(
      faqPage([faqItem('11', 'SIZE', 'Example question', 'Example answer')], 1, 3),
    );

    const html = renderToStaticMarkup(await loadPage({ faqCategory: 'SIZE', faqPage: '2' }));
    expect(faqPath('/api/v1/support/faqs?locale=KO&category=SIZE&page=1&size=10')).toBe(true);
    expect(anchorTag(html, '/customer-care?faqCategory=SIZE#customer-care-faq')).toContain(
      'aria-current="page"',
    );
    expect(anchorTag(html, '/customer-care#customer-care-faq')).not.toContain('aria-current');
    expect(html).toContain('aria-label="FAQ 페이지"');
    const previous = anchorByText(html, '이전');
    expect(previous).toContain('href="/customer-care?faqCategory=SIZE#customer-care-faq"');
    expect(previous).toContain('rel="prev"');
    expect(
      anchorTag(html, '/customer-care?faqCategory=SIZE&faqPage=3#customer-care-faq'),
    ).toContain('rel="next"');
    expect(html).toContain('2 / 3 페이지');
    // 카테고리를 고른 화면에서는 항목마다 같은 카테고리 라벨을 반복하지 않는다
    expect(html).not.toContain('>사이즈</span>');
  });

  it('첫 페이지에는 이전 링크가, 마지막 페이지에는 다음 링크가 없다', async () => {
    fetchFaqs.mockResolvedValue(faqPage([faqItem('1', 'SHIPPING', 'Q', 'A')], 0, 2));
    let html = renderToStaticMarkup(await loadPage());
    expect(html).not.toContain('>이전</a>');
    expect(anchorTag(html, '/customer-care?faqPage=2#customer-care-faq')).toContain('rel="next"');

    fetchFaqs.mockResolvedValue(faqPage([faqItem('2', 'SHIPPING', 'Q', 'A')], 1, 2));
    html = renderToStaticMarkup(await loadPage({ faqPage: '2' }));
    const previous = anchorByText(html, '이전');
    expect(previous).toContain('href="/customer-care#customer-care-faq"');
    expect(previous).toContain('rel="prev"');
    expect(html).not.toContain('>다음</a>');
  });

  it.each<[string, Record<string, string | string[]>]>([
    ['모르는 카테고리', { faqCategory: 'BOGUS' }],
    ['소문자 카테고리', { faqCategory: 'size' }],
    ['음수 페이지', { faqPage: '-1' }],
    ['0 페이지', { faqPage: '0' }],
    ['숫자가 아닌 페이지', { faqPage: 'abc' }],
    ['소수 페이지', { faqPage: '1.5' }],
    ['너무 큰 페이지', { faqPage: '99999999999' }],
    ['반복 쿼리의 잘못된 첫 값', { faqCategory: ['BOGUS', 'SIZE'], faqPage: ['x', '2'] }],
  ])('%s는 API에 보내지 않고 전체 첫 페이지로 정규화한다', async (_case, query) => {
    const html = renderToStaticMarkup(await loadPage(query));
    expect(faqPath('/api/v1/support/faqs?locale=KO&page=0&size=10')).toBe(true);
    expect(anchorTag(html, '/customer-care#customer-care-faq')).toContain('aria-current="page"');
  });

  it.each([
    ['전체', {}, '이 언어로 게시된 자주 묻는 질문이 아직 없습니다.'],
    ['카테고리', { faqCategory: 'MATERIAL' }, '소재 카테고리에 게시된 질문이 없습니다.'],
  ] as const)('%s 결과가 없으면 빈 상태를 표시한다', async (_case, query, message) => {
    fetchFaqs.mockResolvedValue(faqPage([], 0, 0));
    const html = renderToStaticMarkup(await loadPage(query));
    expect(html).toContain(message);
    expect(html).not.toContain('<details');
    expect(html).not.toContain('FAQ 페이지');
  });

  it('페이지 범위를 넘으면 빈 상태와 같은 카테고리의 첫 페이지 링크를 표시한다', async () => {
    fetchFaqs.mockResolvedValue(faqPage([], 7, 2));
    const html = renderToStaticMarkup(await loadPage({ faqCategory: 'OTHER', faqPage: '8' }));
    expect(faqPath('/api/v1/support/faqs?locale=KO&category=OTHER&page=7&size=10')).toBe(true);
    expect(html).toContain('이 페이지에는 질문이 없습니다.');
    expect(html).toContain('>첫 페이지로</a>');
    expect(html).toContain('href="/customer-care?faqCategory=OTHER#customer-care-faq"');
    expect(html).not.toContain('<details');
  });

  it.each([
    ['장애', new ApiError('unavailable', 503, null, null)],
    ['잘못된 요청', new ApiError('server', 400, 'SUPPORT_198', 'fixture message')],
    ['시간 초과', new DOMException('fixture timeout', 'TimeoutError')],
    ['형식 오류', null],
  ] as const)('FAQ %s에도 연락처 · 배송비 · 고객 안내는 유지한다', async (_case, cause) => {
    getI18n.mockResolvedValue(i18n('en'));
    if (cause) fetchFaqs.mockRejectedValue(cause);
    else fetchFaqs.mockResolvedValue({ contents: 'not-a-list', totalPages: 1 });
    fetchShippingPolicy.mockResolvedValue(international);
    fetchGuide.mockResolvedValue(enGuide);

    const html = renderToStaticMarkup(await loadPage());
    const copy = getDictionary('en').customerCare;
    expect(html).toContain(copy.faqUnavailable);
    expect(html).toContain(`>${copy.faqHeading}</h2>`);
    expect(html).not.toContain('fixture message');
    expect(html).not.toContain('fixture timeout');
    expect(html).toContain('href="mailto:care%2Borders@example.test"');
    expect(html).toContain('International shipping fees');
    expect(html).toContain(enGuide.deliveryPeriodText);
    expect(html).toContain('href="#customer-care-contact"');
  });

  it.each([
    ['ko', 'KO', '/customer-care'],
    ['en', 'EN', '/en/customer-care'],
  ] as const)(
    '%s 검색 폼은 카테고리를 숨은 값으로 싣고 검색어를 필터 · 페이지 링크에 유지한다',
    async (locale, apiLocale, path) => {
      const copy = getDictionary(locale).customerCare;
      getI18n.mockResolvedValue(i18n(locale));
      fetchFaqs.mockResolvedValue(
        faqPage([faqItem('1', 'SIZE', 'Example question', 'Example answer')], 1, 3),
      );

      const html = renderToStaticMarkup(
        await loadPage({ faqCategory: 'SIZE', faqKeyword: '  hem  ', faqPage: '2' }),
      );
      expect(
        faqPath(
          `/api/v1/support/faqs?locale=${apiLocale}&category=SIZE&keyword=hem&page=1&size=10`,
        ),
      ).toBe(true);
      const form = html.match(/<form[^>]*>.*?<\/form>/)?.[0] ?? '';
      expect(form).toContain(`action="${path}#customer-care-faq"`);
      expect(form).toContain('method="get"');
      expect(form).toContain('role="search"');
      expect(form).toContain(`aria-label="${copy.faqSearch}"`);
      expect(form).toContain('<input type="hidden" name="faqCategory" value="SIZE"/>');
      expect(form).toContain('name="faqKeyword"');
      expect(form).toContain('value="hem"');
      expect(form).toContain('maxLength="100"');
      expect(form).not.toContain('faqPage');
      expect(form).toContain(`>${copy.faqSearchSubmit}</button>`);
      // Link 의 언어 접두어는 LocaleProvider 가 붙이므로 여기서는 앱 경로다
      expect(anchorByText(html, copy.faqSearchClear)).toContain(
        'href="/customer-care?faqCategory=SIZE#customer-care-faq"',
      );
      expect(anchorByText(html, copy.faqAllCategories)).toContain(
        'href="/customer-care?faqKeyword=hem#customer-care-faq"',
      );
      expect(anchorByText(html, copy.faqPrevious)).toContain(
        'href="/customer-care?faqCategory=SIZE&amp;faqKeyword=hem#customer-care-faq"',
      );
      expect(anchorByText(html, copy.faqNext)).toContain(
        'href="/customer-care?faqCategory=SIZE&amp;faqKeyword=hem&amp;faqPage=3#customer-care-faq"',
      );
    },
  );

  it('검색 중이 아니면 숨은 값과 지우기 링크가 없고, 100자를 넘는 검색어는 보내지 않는다', async () => {
    const html = renderToStaticMarkup(await loadPage({ faqKeyword: 'a'.repeat(101) }));
    expect(faqPath('/api/v1/support/faqs?locale=KO&page=0&size=10')).toBe(true);
    expect(html).not.toContain('type="hidden"');
    expect(html).not.toContain(getDictionary('ko').customerCare.faqSearchClear);
    expect(html).not.toContain('a'.repeat(101));
  });

  it.each([
    ['ko', {}, '‘&lt;b&gt;$&amp;’에 맞는 질문이 없습니다.'],
    ['ko', { faqCategory: 'SIZE' }, '사이즈 카테고리에 ‘&lt;b&gt;$&amp;’에 맞는 질문이 없습니다.'],
    ['en', {}, 'No questions match “&lt;b&gt;$&amp;”.'],
    ['en', { faqCategory: 'SIZE' }, 'No questions in Sizing match “&lt;b&gt;$&amp;”.'],
  ] as const)('%s 검색 결과가 없으면 검색어를 텍스트로 알린다', async (locale, query, message) => {
    getI18n.mockResolvedValue(i18n(locale));
    fetchFaqs.mockResolvedValue(faqPage([], 0, 0));
    const html = renderToStaticMarkup(await loadPage({ ...query, faqKeyword: '<b>$&' }));
    expect(html).toContain(message);
    expect(html).not.toContain('<b>');
  });

  it('검색 중 페이지 범위를 넘으면 검색어를 유지한 첫 페이지 링크를 표시한다', async () => {
    fetchFaqs.mockResolvedValue(faqPage([], 7, 2));
    const html = renderToStaticMarkup(await loadPage({ faqKeyword: 'hem', faqPage: '8' }));
    expect(anchorByText(html, '첫 페이지로')).toContain(
      'href="/customer-care?faqKeyword=hem#customer-care-faq"',
    );
  });

  it.each(['ko', 'en'] as const)(
    '%s 낱말이 너무 많으면 줄여 달라고 안내하고 입력값 · 링크를 남긴다',
    async (locale) => {
      const copy = getDictionary(locale).customerCare;
      const keyword = 'a b c d e f g h i j k';
      getI18n.mockResolvedValue(i18n(locale));
      fetchFaqs.mockRejectedValue(new ApiError('server', 400, 'SUPPORT_134', 'fixture message'));

      const html = renderToStaticMarkup(
        await loadPage({ faqCategory: 'SIZE', faqKeyword: keyword }),
      );
      expect(html).toContain(copy.faqSearchTooManyWords);
      expect(html).not.toContain(copy.faqUnavailable);
      expect(html).not.toContain('fixture message');
      expect(html).toContain(`value="${keyword}"`);
      expect(html).toContain('aria-invalid="true"');
      expect(html).toContain('aria-describedby="customer-care-faq-keyword-error"');
      expect(html).toContain('id="customer-care-faq-keyword-error"');
      expect(anchorByText(html, copy.faqSearchClear)).toContain(
        'href="/customer-care?faqCategory=SIZE#customer-care-faq"',
      );
      expect(anchorByText(html, copy.faqAllCategories)).toContain('faqKeyword=a+b+c');
    },
  );

  it('그 밖의 검색 실패는 기존 조회 실패 문구를 보인다', async () => {
    fetchFaqs.mockRejectedValue(new ApiError('server', 400, 'SUPPORT_198', 'fixture message'));
    const html = renderToStaticMarkup(await loadPage({ faqKeyword: 'hem' }));
    const copy = getDictionary('ko').customerCare;
    expect(html).toContain(copy.faqUnavailable);
    expect(html).not.toContain(copy.faqSearchTooManyWords);
    expect(html).not.toContain('aria-invalid');
  });
});
