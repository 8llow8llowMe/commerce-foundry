import type { Metadata } from 'next';
import { HomeSections } from '@/components/home/HomeSections';
import { CatalogCurrencySelector } from '@/components/product/CatalogCurrencySelector';
import { getCatalogCurrencyPreference } from '@/lib/catalog/currency-preference';
import { loadHomeBlocks } from '@/lib/display/load-home';
import { getI18n, localeAlternates } from '@/lib/i18n/server';

// 화면은 요청마다 그린다(레이아웃이 세션 쿠키를 읽는다). 메인 전시 응답 · 설정 LOOK 대신 쓰는 룩 목록만 서버 데이터 캐시에
// 60초 둔다(loadHomeBlocks) — force-dynamic 을 두면 그 캐시까지 꺼진다. 대표 상품(설정 기본) · 룩 구성품 조회는 캐시하지 않는다.

export async function generateMetadata(): Promise<Metadata> {
  return { alternates: await localeAlternates('/') };
}

export default async function HomePage() {
  const [preference, { content, dict }] = await Promise.all([
    getCatalogCurrencyPreference(),
    getI18n(),
  ]);
  const sections = await loadHomeBlocks(preference.currency);
  return (
    <main>
      <CatalogCurrencySelector
        preference={preference}
        labels={dict.catalogCurrency}
        className="mx-auto max-w-screen-xl px-4 py-4 lg:px-8"
      />
      <HomeSections
        sections={sections}
        instagram={content.instagram}
        currency={preference.currency}
      />
    </main>
  );
}
