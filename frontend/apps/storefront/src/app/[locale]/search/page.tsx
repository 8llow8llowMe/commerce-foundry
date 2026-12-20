import type { SliceResponse } from '@cf/api-client';
import { Button, FieldError } from '@cf/ui';
import type { Metadata } from 'next';
import type { ReactNode } from 'react';
import { CatalogCurrencySelector } from '@/components/product/CatalogCurrencySelector';
import { ProductGrid } from '@/components/product/ProductGrid';
import { getCatalogCurrencyPreference } from '@/lib/catalog/currency-preference';
import { productsApiPath, type ProductListQuery } from '@/lib/catalog/shop-query';
import type { ProductListItem } from '@/lib/catalog/types';
import { getI18n } from '@/lib/i18n/server';
import { serverFetch } from '@/lib/server-api';

const KEYWORD_MAX_LENGTH = 100;

export async function generateMetadata(): Promise<Metadata> {
  const { dict } = await getI18n();
  return { title: dict.search.title, robots: { index: false } };
}

export default async function SearchPage({ searchParams }: PageProps<'/[locale]/search'>) {
  const [{ keyword: value }, { href, dict }, preference] = await Promise.all([
    searchParams,
    getI18n(),
    getCatalogCurrencyPreference(),
  ]);
  const raw = (Array.isArray(value) ? value[0] : value) ?? '';
  const keyword = raw.trim();
  // API는 공백을 제거하기 전의 길이를 검증한다.
  const tooLong = raw.length > KEYWORD_MAX_LENGTH;
  const labels = dict.search;
  let results: ReactNode = null;

  if (keyword && !tooLong) {
    const query: ProductListQuery = {
      keyword,
      categoryId: null,
      sort: 'NEWEST',
      currency: preference.currency,
    };
    const listPath = productsApiPath(query, 0);
    const initial = await serverFetch<SliceResponse<ProductListItem>>(listPath, undefined, {
      anonymous: true,
    }).catch(() => null);
    if (initial) {
      results = initial.contents.length ? (
        <ProductGrid key={listPath} query={query} initial={initial} />
      ) : (
        <p className="py-24 text-center text-sm text-muted-fg">{labels.empty}</p>
      );
    } else {
      const params = new URLSearchParams({ keyword });
      results = (
        <div className="flex flex-col items-center gap-4 py-24 text-center">
          <p className="text-sm text-muted-fg">{labels.loadFailed}</p>
          <a href={href(`/search?${params}`)} className="text-sm underline underline-offset-4">
            {dict.shop.reload}
          </a>
        </div>
      );
    }
  }

  return (
    <main className="mx-auto max-w-screen-xl px-4 pt-10 pb-24 lg:px-8 lg:pt-14">
      <h1 className="mb-8 text-center font-serif text-3xl lg:mb-12 lg:text-4xl">{labels.title}</h1>
      <CatalogCurrencySelector
        preference={preference}
        labels={dict.catalogCurrency}
        className="mx-auto mb-6 max-w-xl"
      />

      <form
        key={raw}
        action={href('/search')}
        method="get"
        role="search"
        className="mx-auto max-w-xl"
      >
        <label htmlFor="product-search-keyword" className="mb-2 block text-sm font-medium">
          {labels.keyword}
        </label>
        <div className="flex items-center gap-2">
          <input
            id="product-search-keyword"
            name="keyword"
            type="search"
            defaultValue={keyword}
            maxLength={KEYWORD_MAX_LENGTH}
            aria-invalid={tooLong || undefined}
            aria-describedby={tooLong ? 'product-search-keyword-error' : undefined}
            className="h-11 min-w-0 flex-1 rounded-md border border-border bg-bg px-3 text-base text-fg focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-fg"
          />
          <Button type="submit" className="h-11 shrink-0">
            {labels.submit}
          </Button>
        </div>
        {tooLong && (
          <FieldError id="product-search-keyword-error" messages={[labels.keywordTooLong]} />
        )}
      </form>

      {results && (
        <section aria-label={labels.results} className="mt-8 lg:mt-10">
          {results}
        </section>
      )}
    </main>
  );
}
