import type { FooterLink, NavItem, NavLink } from '@cf/ui';
import { navigationFor, type StoreNavigationState } from '@/lib/store-navigation';
import type { StoreProfileState } from '@/lib/store-profile';

export const CUSTOMER_CARE_PATH = '/customer-care';

type ContactLink = { label: string; href: string };

/** 공개 프로필의 공용 연락처만 사용한다. 운영 시간은 언어가 지정되지 않은 자유 문구다. */
export function customerCareContact(store: StoreProfileState): {
  email: ContactLink;
  phone: ContactLink | null;
} | null {
  if (store.kind !== 'registered') return null;
  const { customerServiceEmail: email, customerServicePhone: phone } = store.profile;
  // 메일 헤더 또는 수신자를 추가할 수 있는 구분자가 주소에 섞이지 않게 한다.
  const match = /^([a-z\d.!#$%&'*+/?=_~^`{|}-]+)@([a-z\d-]+(?:\.[a-z\d-]+)+)$/i.exec(email);
  const local = match?.[1];
  const domain = match?.[2];
  if (!local || !domain) return null;

  const dial = phone?.replace(/[(). -]/g, '');
  return {
    email: { label: email, href: `mailto:${encodeURIComponent(local)}@${domain}` },
    phone:
      phone && dial && /^\+?\d{3,15}$/.test(dial) ? { label: phone, href: `tel:${dial}` } : null,
  };
}

function isCustomerCarePath(href: string | null): boolean {
  const path = href?.split(/[?#]/, 1)[0]?.replace(/^\/(?:ko|en)(?=\/)/, '');
  return path === CUSTOMER_CARE_PATH || path === `${CUSTOMER_CARE_PATH}/`;
}

function hasCustomerCare(items: NavLink[]): boolean {
  return items.some(
    (item) =>
      (!item.external && isCustomerCarePath(item.href)) || hasCustomerCare(item.children ?? []),
  );
}

function gateCustomerCare<T extends NavLink>(items: T[], available: boolean): T[] {
  return items.flatMap((item) => {
    const children = item.children ? gateCustomerCare(item.children, available) : undefined;
    const care = !item.external && isCustomerCarePath(item.href);
    if (care && !available && !children?.length) return [];
    const href = care ? (available ? CUSTOMER_CARE_PATH : null) : item.href;
    return [{ ...item, href, ...(children && { children }) }];
  });
}

/** 게시 메뉴를 우선하며, 열 수 있는 고객센터만 메뉴와 푸터에 연결한다. */
export function customerCareLinks({
  store,
  menu,
  navigation,
  footerLinks,
  label,
}: {
  store: StoreProfileState;
  menu: StoreNavigationState;
  navigation: NavItem[];
  footerLinks: FooterLink[];
  label: string;
}): { navigation: NavItem[]; footerLinks: FooterLink[] } {
  const available = customerCareContact(store) !== null;
  const items = gateCustomerCare(navigationFor(menu, navigation), available);
  if (!available) {
    return {
      navigation: items,
      footerLinks: footerLinks.filter((link) => !isCustomerCarePath(link.href)),
    };
  }

  const link = { href: CUSTOMER_CARE_PATH, label };
  return {
    navigation:
      menu.kind === 'published' || hasCustomerCare(items)
        ? items
        : [...items, { ...link, description: '' }],
    footerLinks: footerLinks.some((item) => isCustomerCarePath(item.href))
      ? footerLinks.map((item) =>
          isCustomerCarePath(item.href) ? { ...item, href: CUSTOMER_CARE_PATH } : item,
        )
      : [...footerLinks, link],
  };
}
