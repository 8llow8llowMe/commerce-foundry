import { ApiError, type Currency } from '@cf/api-client';
import { sanitizeProductHtml } from '@cf/sanitize';
import type { Metadata } from 'next';
import { VisitAnalyticsProductView } from '@/components/analytics/VisitAnalytics';
import { Link } from '@/components/i18n/Link';
import { notFound } from 'next/navigation';
import { cache, Suspense } from 'react';
import { CatalogCurrencySelector } from '@/components/product/CatalogCurrencySelector';
import { ProductContentBlocks } from '@/components/product/detail/ProductContentBlocks';
import { ProductGallery } from '@/components/product/detail/ProductGallery';
import { ProductInfoAccordion } from '@/components/product/detail/ProductInfoAccordion';
import { PurchasePanel, type PurchaseProduct } from '@/components/product/detail/PurchasePanel';
import { RestockAlerts } from '@/components/product/detail/RestockAlerts';
import { ProductLooks } from '@/components/product/look/ProductLooks';
import { getCatalogCurrencyPreference } from '@/lib/catalog/currency-preference';
import { deliveryNote } from '@/lib/catalog/delivery-note';
import { loadShippingNotice } from '@/lib/catalog/load-shipping-notice';
import { loadSizeChart } from '@/lib/catalog/load-size-chart';
import { preorderNote } from '@/lib/catalog/preorder';
import { PRODUCT_HTML_CLASS } from '@/lib/catalog/product-html';
import { productJsonLd } from '@/lib/catalog/product-jsonld';
import { catalogCurrencyPath, shopHref } from '@/lib/catalog/shop-query';
import type { ProductDetail } from '@/lib/catalog/types';
import { visitAnalyticsEnabled } from '@/lib/env';
import { getI18n, localeAlternates } from '@/lib/i18n/server';
import { serverFetch } from '@/lib/server-api';

/**
 * 상품 하나. 404 PRODUCT_001(선택 통화 미판매 포함)과 숫자가 아닌 id 는 null.
 * generateMetadata 와 페이지가 같은 상품과 통화를 한 번만 부르도록 요청 안에서 cache 로 묶는다.
 */
const getProduct = cache(
  async (productId: string, currency: Currency | undefined): Promise<ProductDetail | null> => {
    if (!/^\d{1,19}$/.test(productId)) return null;
    try {
      return await serverFetch<ProductDetail>(
        catalogCurrencyPath(`/api/v1/products/${productId}`, currency),
        undefined,
        { publicRead: true },
      );
    } catch (cause) {
      if (cause instanceof ApiError && cause.kind === 'notFound') return null;
      throw cause;
    }
  },
);

export async function generateMetadata({
  params,
}: PageProps<'/[locale]/products/[productId]'>): Promise<Metadata> {
  const [{ productId }, { currency }] = await Promise.all([params, getCatalogCurrencyPreference()]);
  const product = await getProduct(productId, currency).catch(() => null);
  if (!product) return {};
  const description = product.summary ?? undefined;
  return {
    title: product.name,
    description,
    alternates: await localeAlternates(`/products/${product.productId}`),
    openGraph: {
      title: product.name,
      description,
      images: product.thumbnail
        ? [
            {
              url: product.thumbnail.url,
              width: product.thumbnail.width ?? undefined,
              height: product.thumbnail.height ?? undefined,
              alt: product.thumbnail.altText ?? product.name,
            },
          ]
        : undefined,
    },
  };
}

export default async function ProductPage({ params }: PageProps<'/[locale]/products/[productId]'>) {
  const [{ productId }, { href, dict, content, locale }, preference] = await Promise.all([
    params,
    getI18n(),
    getCatalogCurrencyPreference(),
  ]);
  const { currency } = preference;
  const currencySelector = (
    <CatalogCurrencySelector preference={preference} labels={dict.catalogCurrency} />
  );
  // 상품과 함께 읽는다 — 실패해도 null 이라 상품 화면을 막지 않는다(사이즈표도 같다, #218)
  const shippingNotice = loadShippingNotice();
  const sizeChartLoad = loadSizeChart(productId);

  let product: ProductDetail | null;
  let unavailableInCurrency = false;
  try {
    product = await getProduct(productId, currency);
    // 같은 404 를 쓰는 숨김·없는 상품과 미판매 상품을 구분한다. 기본 통화 응답은 노출하지 않는다.
    if (!product && currency)
      unavailableInCurrency = (await getProduct(productId, undefined)) !== null;
  } catch {
    return (
      <main className="mx-auto flex max-w-xl flex-col items-center gap-4 px-4 py-24 text-center">
        {currencySelector}
        <p className="text-sm text-muted-fg">{dict.product.loadFailed}</p>
        {/* 같은 URL 이라 문서를 새로 받는다 */}
        <a href={href(`/products/${productId}`)} className="text-sm underline underline-offset-4">
          {dict.product.reload}
        </a>
      </main>
    );
  }
  if (unavailableInCurrency) {
    return (
      <main className="mx-auto flex max-w-xl flex-col items-center gap-4 px-4 py-24 text-center">
        {currencySelector}
        <h1 className="font-serif text-lg">{dict.catalogCurrency.unavailable}</h1>
      </main>
    );
  }
  if (!product) notFound();

  // 클라이언트 컴포넌트에는 필요한 것만 넘긴다(원문 HTML · 갤러리는 서버에서만 쓴다)
  const { descriptionHtml, images, categoryPath, contentBlocks, ...purchase } = product;
  const purchaseProduct: PurchaseProduct = purchase;
  const currencyKey = `${product.productId}:${currency ?? 'default'}`;
  const [shipping, sizeChart] = await Promise.all([shippingNotice, sizeChartLoad]);
  // 프리오더 발송 예정일은 서버에서 문구로 만든다 — 올해 여부(연도 표시)를 서버 시계 하나로 정한다
  const delivery = deliveryNote(
    shipping,
    preorderNote(product.preorder, locale, dict.product.preorder, new Date()),
  );

  return (
    // 모바일은 첫 화면에 사진 · 이름 · 가격 · 배송 안내가 함께 들어오도록 사진을 헤더 바로 아래에 붙이고
    // 경로(breadcrumb)는 PC 에서만 보인다(#60, 390×844 기준)
    <main className="mx-auto max-w-screen-xl px-4 pb-24 lg:px-8 lg:pt-10">
      {categoryPath.length > 0 && (
        <nav
          aria-label={dict.product.breadcrumb}
          className="mb-6 hidden text-xs tracking-[0.15em] text-muted-fg lg:block"
        >
          <ol className="flex flex-wrap gap-2">
            {categoryPath.map((category, index) => (
              <li key={category.categoryId} className="flex gap-2">
                {index > 0 && <span aria-hidden>/</span>}
                <Link
                  href={shopHref({ categoryId: category.categoryId, sort: 'NEWEST' })}
                  className="hover:text-fg"
                >
                  {category.name}
                </Link>
              </li>
            ))}
          </ol>
        </nav>
      )}

      {/* PC: 왼쪽 7열 이미지 세로 이어 붙이기, 오른쪽 5열 구매 정보(#60) */}
      <div className="lg:grid lg:grid-cols-12 lg:gap-x-12">
        <div className="lg:col-span-7">
          <ProductGallery name={product.name} thumbnail={product.thumbnail} images={images} />
        </div>

        {/* PC 에서는 이미지를 내리는 동안 구매 정보가 따라온다(헤더 높이만큼 띄운다) */}
        <div className="mt-5 flex flex-col gap-4 lg:sticky lg:col-span-5 lg:top-[calc(var(--site-header-h)+1.5rem)] lg:mt-0 lg:self-start">
          <h1 className="font-serif text-xl leading-snug">{product.name}</h1>
          {/* 요약은 PC 에서 상품명 아래, 모바일은 첫 화면에 가격 · 배송 안내가 들어오도록 구매 패널 아래 */}
          {product.summary && (
            <p className="hidden text-sm text-muted-fg lg:block">{product.summary}</p>
          )}
          {currencySelector}
          <PurchasePanel
            key={currencyKey}
            product={purchaseProduct}
            delivery={delivery}
            browseOnly={currency !== undefined}
          />
          {!currency && <RestockAlerts product={purchaseProduct} />}
          {product.summary && <p className="text-sm text-muted-fg lg:hidden">{product.summary}</p>}
          <ProductInfoAccordion
            info={content.productInfo}
            shippingFee={shipping?.lines ?? []}
            sizeChart={sizeChart}
            labels={dict.product.info}
          />
        </div>
      </div>

      {/* 제작 공정 · 소재 · 착용 정보 블록(#60). 블록이 없는 상품은 아무것도 그리지 않아 룩이 구매 패널 바로 아래에 온다.
          상세 구성은 가격이 아니라 이 블록 유무로만 달라진다 */}
      <ProductContentBlocks blocks={contentBlocks} labels={dict.product.contentBlocks} />

      {/* 룩은 덧붙이는 영역이라 구매 정보를 기다리게 하지 않는다 */}
      <Suspense key={currencyKey} fallback={null}>
        <ProductLooks productId={product.productId} currency={currency} />
      </Suspense>

      {descriptionHtml && (
        <section aria-labelledby="product-description" className="mx-auto mt-24 max-w-3xl lg:mt-32">
          <h2
            id="product-description"
            className="text-center font-display text-2xl tracking-[0.15em] uppercase"
          >
            Details
          </h2>
          <div
            className={`mt-8 ${PRODUCT_HTML_CLASS}`}
            // 서버에서 허용 목록으로 거른 HTML 만 넣는다 (@cf/sanitize)
            dangerouslySetInnerHTML={{ __html: sanitizeProductHtml(descriptionHtml) }}
          />
        </section>
      )}

      {/* 방문 분석 — 수집을 켰고(런타임 플래그) 동의했을 때만 이 조회를 한 번 보낸다(#227) */}
      <VisitAnalyticsProductView enabled={visitAnalyticsEnabled} productId={product.productId} />

      {!currency && (
        <script
          type="application/ld+json"
          // productJsonLd 가 < 를 이스케이프한다
          dangerouslySetInnerHTML={{ __html: productJsonLd(product) }}
        />
      )}
    </main>
  );
}
