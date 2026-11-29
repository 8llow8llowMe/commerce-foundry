import type { BrandConfig } from '@cf/ui';
import { home } from './home';
import { homeEn } from './home-en';

// 메인 Our Story 아래 인스타그램 줄(#59 06). 계정은 언어와 무관하다. 사진은 고객사에서 받기 전까지 빈 자리(촬영 안내라 국문)
const instagram = {
  href: 'https://www.instagram.com/moko_yuri/',
  handle: '@moko_yuri',
  photos: Array.from({ length: 4 }, (_, index) => ({
    image: null,
    placeholder: `게시물 ${index + 1} · 1:1`,
  })),
};

export const brand: BrandConfig = {
  name: 'MOKOYURI',
  logoSrc: null,
  defaultLocale: 'ko',
  locales: ['ko', 'en'],
  content: {
    ko: {
      seo: {
        titleTemplate: '%s | MOKOYURI',
        // 최종 문구는 고객사 확인 (#57)
        description: '한복에서 출발한 로맨틱 디자이너 패션 브랜드 MOKOYURI',
      },
      // 메뉴 미게시 · 메뉴 API 실패 때 그리는 기본값이다(#602). 기본 링크는 실제 화면만 가리킨다(#836, default-links.test.ts) —
      // 컬렉션 · 브랜드 이야기 · 저널 · 입점처 · 고객센터는 화면이 생기면 운영자가 메뉴 게시로 넣는다
      navigation: [
        {
          label: 'SHOP',
          description: '전체 상품 / 카테고리',
          href: '/shop',
          primary: true,
          shortcut: true,
        },
      ],
      footerLinks: [
        { label: '이용약관', href: '/terms' },
        { label: '개인정보처리방침', href: '/privacy', emphasis: true },
      ],
      // 촬영 전 — 빈 자리면 어두운 단색 면으로 둔다(화보 placeholder 는 촬영 안내라 국문 그대로)
      footerBackdrop: {
        image: null,
        placeholder:
          '메인 마지막 화보 · 전폭 가로 · 아래쪽이 어둡고 여백이 넉넉한 컷(법정 정보 13px 가 얹힌다)',
      },
      instagram,
      // 배송비 · 기간 · 교환 조건과 사이즈 치수는 고객사 확인 값만 넣는다 — 받기 전에는 숨긴다(#60)
      productInfo: { sizeGuide: null, shipping: null },
      home,
    },
    // 영문 문구는 초안이다 — 고객사 확인 대상 (#31)
    en: {
      seo: {
        titleTemplate: '%s | MOKOYURI',
        description: 'MOKOYURI — a romantic designer fashion label rooted in hanbok',
      },
      navigation: [
        {
          label: 'SHOP',
          description: 'All products / Categories',
          href: '/shop',
          primary: true,
          shortcut: true,
        },
      ],
      footerLinks: [
        { label: 'Terms of Use', href: '/terms' },
        { label: 'Privacy Policy', href: '/privacy', emphasis: true },
      ],
      footerBackdrop: {
        image: null,
        placeholder:
          '메인 마지막 화보 · 전폭 가로 · 아래쪽이 어둡고 여백이 넉넉한 컷(법정 정보 13px 가 얹힌다)',
      },
      instagram,
      // 배송비 · 기간 · 교환 조건과 사이즈 치수는 고객사 확인 값만 넣는다 — 받기 전에는 숨긴다(#60)
      productInfo: { sizeGuide: null, shipping: null },
      home: homeEn,
    },
  },
};
