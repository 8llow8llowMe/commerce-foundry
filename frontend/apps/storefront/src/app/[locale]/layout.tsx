import { brand } from '@cf/brand';
import type { Metadata } from 'next';
import { notFound } from 'next/navigation';
import { VisitAnalyticsConsent } from '@/components/analytics/VisitAnalytics';
import { SiteFooter } from '@/components/footer/SiteFooter';
import { SessionProvider } from '@/components/auth/SessionProvider';
import { CartMerge } from '@/components/cart/CartMerge';
import { SiteHeader } from '@/components/header/SiteHeader';
import { LocaleProvider } from '@/components/i18n/LocaleProvider';
import { SupportWidget } from '@/components/support/SupportWidget';
import { hasSession } from '@/lib/auth/session';
import { CUSTOMER_CARE_PATH, customerCareContact, customerCareLinks } from '@/lib/customer-care';
import {
  siteUrl,
  supportGuestEnabled,
  supportRealtimeEnabled,
  supportWidgetEnabled,
  visitAnalyticsEnabled,
} from '@/lib/env';
import { hasLocale, localeRouting } from '@/lib/i18n/config';
import { getDictionary } from '@/lib/i18n/dictionaries';
import { localePrefix, localeTarget, localeUrl } from '@/lib/i18n/routing';
import { getI18n, localeHomeHref } from '@/lib/i18n/server';
import { headerLogoOf, iconsOf, loadStoreBrandAssets } from '@/lib/store-brand-assets';
import { loadStoreFooter } from '@/lib/store-footer';
import { loadStoreNavigation } from '@/lib/store-navigation';
import { loadStoreProfile } from '@/lib/store-profile';
import { loadStoreThemeStyle } from '@/lib/store-theme';
import '../globals.css';

// 언어 접두어(/en)든 언어 호스트든 proxy 가 /[locale]/... 로 바꿔 들어온다 (lib/i18n/routing.ts)
export function generateStaticParams() {
  return brand.locales.map((locale) => ({ locale }));
}

export async function generateMetadata(): Promise<Metadata> {
  const { locale, content } = await getI18n();
  // 표시 이름은 어드민이 저장한 쇼핑몰 이름(#568). 미등록 · 장애면 브랜드 패키지 이름과 문구.
  // 사이트 아이콘은 어드민이 게시한 아이콘(#601). 없거나 읽지 못하면 지정하지 않는다(기존 동작)
  const [store, brandAssets] = await Promise.all([loadStoreProfile(), loadStoreBrandAssets()]);
  const title =
    store.kind === 'registered'
      ? { default: store.profile.storeName, template: `%s | ${store.profile.storeName}` }
      : { default: brand.name, template: content.seo.titleTemplate };
  const icons = iconsOf(brandAssets);
  return {
    // 상대 경로 메타(canonical · OG 이미지)를 이 언어의 정식 주소로 푼다
    metadataBase: new URL(localeUrl(localeRouting, locale, '/', siteUrl)),
    title,
    description: content.seo.description,
    // 아이콘 주소는 metadataBase 와 합치지 않고 그대로 나간다(`/api/v1/...` — 언어 접두어가 붙지 않는다)
    ...(icons && { icons }),
  };
}

export default async function LocaleLayout({ children, params }: LayoutProps<'/[locale]'>) {
  const { locale } = await params;
  if (!hasLocale(locale)) notFound();
  const dict = getDictionary(locale);
  const content = brand.content[locale];
  // 스토어프론트 화면은 이미 요청마다 렌더링된다(언어 판별) — 쿠키를 읽어도 정적 생성을 잃지 않는다
  const signedIn = await hasSession();
  // 사업자 정보(#566) · 게시 푸터(#600) · 게시 메뉴(#602) · 브랜드 이미지(#601)는 따로 실패한다 — 한쪽 장애가 다른 쪽을 숨기지 않게 나란히 부른다.
  // 메뉴는 게시본이 없거나(404) 읽지 못하면 브랜드 설정 메뉴로, 로고는 없거나 읽지 못하면 텍스트 워드마크로 그린다
  const [store, channels, menu, brandAssets, themeStyle] = await Promise.all([
    loadStoreProfile(),
    loadStoreFooter(locale),
    loadStoreNavigation(locale),
    loadStoreBrandAssets(),
    loadStoreThemeStyle(false), // #73 게시 테마 적용은 출시 이후 켠다.
  ]);
  const { navigation, footerLinks } = customerCareLinks({
    store,
    menu,
    navigation: content.navigation,
    footerLinks: content.footerLinks,
    label: dict.customerCare.title,
  });
  const languages = brand.locales.map((code) => ({
    locale: code,
    name: getDictionary(code).languageName,
    href: localeHomeHref(code),
    target: localeTarget(localeRouting, code, siteUrl),
  }));

  return (
    <html lang={locale} style={themeStyle}>
      {/* 내용이 짧은 페이지에서도 푸터가 화면 아래에 붙게 한다 */}
      <body className="flex min-h-dvh flex-col bg-bg font-sans text-fg antialiased">
        <LocaleProvider locale={locale} prefix={localePrefix(localeRouting, locale)} dict={dict}>
          <SessionProvider signedIn={signedIn} supportGuest={supportGuestEnabled()}>
            <SiteHeader
              brandName={brand.name}
              logo={headerLogoOf(brandAssets)}
              navigation={navigation}
              labels={dict.header}
              languages={languages}
              signedIn={signedIn}
            />
            <CartMerge />
            {supportWidgetEnabled && (
              <SupportWidget
                realtime={supportRealtimeEnabled}
                customerCareHref={customerCareContact(store) ? CUSTOMER_CARE_PATH : undefined}
              />
            )}
            <div className="flex-1">{children}</div>
            {/* 방문 분석 동의(#227) — 고르기 전 · 다시 열었을 때만 보인다. 모바일은 푸터 바로 위, PC 는 왼쪽 아래에 떠 있다.
                런타임 플래그(VISIT_ANALYTICS_ENABLED, 기본 꺼짐)가 꺼져 있으면 배너 · 푸터 설정 버튼을 그리지 않는다 */}
            <VisitAnalyticsConsent enabled={visitAnalyticsEnabled} />
            <SiteFooter
              brandName={brand.name}
              links={footerLinks}
              store={store}
              channels={channels}
              labels={dict.footer}
              backdrop={content.footerBackdrop}
              analyticsEnabled={visitAnalyticsEnabled}
            />
          </SessionProvider>
        </LocaleProvider>
      </body>
    </html>
  );
}
