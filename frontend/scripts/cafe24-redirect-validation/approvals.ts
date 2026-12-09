import type { LocaleRouting } from '../../apps/storefront/src/lib/i18n/routing.ts';

export const siteOrigin = 'https://store.example.test';

export const routing: LocaleRouting = {
  defaultLocale: 'ko',
  locales: ['ko', 'en'],
  hosts: {},
};

// D9의 합성 승인 근거. 검증할 후보 JSON과 독립적으로 관리한다.
export const approvedSources = [
  {
    sourceSite: 'synthetic-store',
    legacyPath: '/legacy/catalog/101',
    sourceSystem: 'CAFE24',
    sourceKey: 'P00000001',
    locale: 'ko',
  },
  {
    sourceSite: 'synthetic-store',
    legacyPath: '/legacy/en/catalog/101',
    sourceSystem: 'CAFE24',
    sourceKey: 'P00000001',
    locale: 'en',
  },
  {
    sourceSite: 'synthetic-store',
    legacyPath: '/legacy/catalog/102',
    sourceSystem: 'CAFE24',
    sourceKey: 'P00000002',
    locale: 'ko',
  },
];

export const approvedPublicProducts = [
  { sourceSystem: 'CAFE24', sourceKey: 'P00000001', productId: '9001' },
  { sourceSystem: 'CAFE24', sourceKey: 'P00000004', productId: '9004' },
];
