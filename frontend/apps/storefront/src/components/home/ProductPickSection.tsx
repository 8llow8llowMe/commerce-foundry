import type { Currency, SliceResponse } from '@cf/api-client';
import { cx, type ProductPickSection as ProductPickSectionData } from '@cf/ui';
import { Link } from '@/components/i18n/Link';
import { ProductCard } from '@/components/product/ProductCard';
import { productsApiPath } from '@/lib/catalog/shop-query';
import type { ProductListItem } from '@/lib/catalog/types';
import { linkRel, type DisplayProductPickSection } from '@/lib/display/home-sections';
import { serverFetch } from '@/lib/server-api';
import { ProductPickList } from './ProductPickList';
import { SectionHeading, sectionLabel } from './SectionHeading';

// 4열의 카드 및 gap-6 폭을 기준으로 제목과 상품 묶음의 양쪽 끝을 맞춘다.
const compactWidths: Readonly<Record<number, string>> = {
  1: 'lg:max-w-[calc(25%-1.125rem)]',
  2: 'lg:max-w-[calc(50%-0.75rem)]',
  3: 'lg:max-w-[calc(75%-0.375rem)]',
};

/** 브랜드 설정의 상품 픽 — 상품 목록 API 에서 고른다. 못 받으면 ApiError 를 던진다 */
async function fetchPickProducts(
  section: ProductPickSectionData,
  fetchLocale: string | undefined,
  currency?: Currency,
): Promise<ProductListItem[]> {
  const path = productsApiPath(
    { categoryId: section.source.categoryId, sort: 'NEWEST', currency },
    0,
    section.source.limit,
  );
  const slice = await (fetchLocale
    ? serverFetch<SliceResponse<ProductListItem>>(
        path,
        { headers: { 'accept-language': fetchLocale } },
        { anonymous: true },
      )
    : serverFetch<SliceResponse<ProductListItem>>(path, undefined, { publicRead: true }));
  return slice.contents.slice(0, section.source.limit);
}

/**
 * 02 대표 상품. 메인 전시 API 의 상품 픽은 응답의 상품 카드(목록 항목과 같은 모양)를 그대로 그리고,
 * 브랜드 설정(기본)이면 상품 목록 API 에서 고른다 — 어느 쪽이든 이름 · 가격을 설정에 적지 않는다.
 * 못 받았거나 비었으면 메인을 깨뜨리지 않고 섹션을 그리지 않는다.
 * PC는 꽉 찬 행에서만 짝수 카드를 내리고, 모바일은 여러 장일 때만 가로 탐색을 제공한다.
 */
export async function ProductPickSection({
  section,
  fetchLocale,
  currency,
}: {
  section: ProductPickSectionData | DisplayProductPickSection;
  /** 요청 언어(root params)를 읽을 수 없는 서버 액션(메인 미리보기)에서 설정 상품 픽을 부를 언어 */
  fetchLocale?: string;
  currency?: Currency;
}) {
  let products: ProductListItem[];
  if ('products' in section) {
    products = section.products;
  } else {
    try {
      products = await fetchPickProducts(section, fetchLocale, currency);
    } catch {
      return null;
    }
  }
  if (products.length === 0) return null;

  const count = products.length;
  const fullRowEnd = count - (count % 4);
  const headingId = `${section.id}-title`;
  return (
    <section
      aria-labelledby={sectionLabel(headingId, section.title)}
      className="mx-auto w-full max-w-screen-xl px-4 lg:px-8"
    >
      <div className={cx('mx-auto min-w-0', compactWidths[count])}>
        <div className="mb-8 flex items-end justify-between gap-4 lg:mb-12 [&>div]:min-w-0 [&>div]:wrap-anywhere">
          <SectionHeading id={headingId} title={section.title} />
          {section.viewAll && (
            <Link
              href={section.viewAll.href}
              rel={linkRel(section.viewAll.href)}
              className="ml-auto max-w-[45%] shrink-0 border-b border-current pb-1 text-right text-xs wrap-anywhere tracking-[0.2em] uppercase hover:opacity-70"
            >
              {section.viewAll.label} <span aria-hidden>→</span>
            </Link>
          )}
        </div>
        {/* relative: 카드 안 sr-only(absolute)가 스크롤 상자 밖으로 새어 페이지 가로 스크롤을 만들지 않게 */}
        {/* 가로 스크롤 중에도 모바일 카드 포커스 윤곽은 스크롤 상자 안쪽에 표시한다. */}
        <ProductPickList
          className={cx(
            'relative flex lg:flex-wrap lg:items-start lg:justify-center lg:gap-6',
            count > 1 &&
              '-mx-4 snap-x snap-mandatory gap-4 overflow-x-auto px-4 lg:mx-0 lg:snap-none lg:overflow-visible lg:px-0 max-lg:[&_a:focus-visible]:outline-2 max-lg:[&_a:focus-visible]:-outline-offset-2 max-lg:[&_a:focus-visible]:outline-fg',
          )}
        >
          {products.map((product, index) => (
            <li
              key={product.productId}
              className={cx(
                'min-w-0',
                count === 1 ? 'w-full' : 'w-[72vw] shrink-0 snap-start',
                count < 4 ? 'lg:w-0 lg:grow' : 'lg:w-[calc((100%-4.5rem)/4)]',
                index < fullRowEnd && index % 2 === 1 && 'lg:mt-20',
              )}
            >
              <ProductCard product={product} />
            </li>
          ))}
        </ProductPickList>
      </div>
    </section>
  );
}
