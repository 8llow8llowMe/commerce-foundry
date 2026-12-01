import { renderToStaticMarkup } from 'react-dom/server';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { CUSTOMER_CARE_PATH, customerCareContact, customerCareLinks } from '@/lib/customer-care';
import { getDictionary } from '@/lib/i18n/dictionaries';
import type { StoreProfileState } from '@/lib/store-profile';
import CustomerCarePage, { generateMetadata } from './page';

const { getI18n, loadStoreProfile, localeAlternates } = vi.hoisted(() => ({
  getI18n: vi.fn(),
  localeAlternates: vi.fn(),
  loadStoreProfile: vi.fn<() => Promise<StoreProfileState>>(),
}));
vi.mock('@/lib/i18n/server', () => ({ getI18n, localeAlternates }));
vi.mock('@/lib/store-profile', () => ({ loadStoreProfile }));
vi.mock('@/lib/server-api', () => ({ serverFetch: vi.fn() }));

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
const shop = { href: '/shop', label: 'Shop', description: '' };
const terms = { href: '/terms', label: 'Terms' };
const fallback = {
  store: registered,
  menu: { kind: 'unpublished' },
  navigation: [shop],
  footerLinks: [terms],
  label,
} as const satisfies Parameters<typeof customerCareLinks>[0];

beforeEach(() => {
  getI18n.mockReset().mockResolvedValue({ dict: getDictionary('ko') });
  loadStoreProfile.mockReset();
  localeAlternates.mockReset();
});

describe('고객센터 화면', () => {
  it.each(['ko', 'en'] as const)(
    '%s 공개 공용 연락처를 이 언어의 제목과 함께 표시한다',
    async (locale) => {
      const dict = getDictionary(locale);
      getI18n.mockResolvedValue({ dict });
      loadStoreProfile.mockResolvedValue(registered);

      const html = renderToStaticMarkup(await CustomerCarePage());
      expect(html).toContain(`>${dict.customerCare.title}</h1>`);
      expect(html).toContain(dict.customerCare.email);
      expect(html).toContain('href="mailto:care%2Borders@example.test"');
      expect(html).toContain(dict.customerCare.phone);
      expect(html).toContain('href="tel:+10000000000"');
      expect(html).not.toContain(registered.profile.customerServiceHours);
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
      await expect(CustomerCarePage()).rejects.toThrow('NEXT_HTTP_ERROR_FALLBACK;404');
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
    const html = renderToStaticMarkup(await CustomerCarePage());
    expect(html).toContain('mailto:care%23tag%3Fpercent%250A@example.test');
    expect(html).not.toContain('tel:');
  });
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
