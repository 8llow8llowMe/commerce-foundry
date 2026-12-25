import { Button, cx } from '@cf/ui';
import { Link } from '@/components/i18n/Link';
import {
  CUSTOMER_FAQ_KEYWORD_MAX_LENGTH,
  CUSTOMER_FAQ_SECTION_ID,
  FAQ_CATEGORIES,
  customerFaqHref,
  type CustomerFaqLoad,
  type CustomerFaqQuery,
} from '@/lib/customer-faqs';
import type { Dictionary } from '@/lib/i18n/dictionaries';
import { fill } from '@/lib/i18n/format';

const headingId = `${CUSTOMER_FAQ_SECTION_ID}-heading`;
const keywordId = `${CUSTOMER_FAQ_SECTION_ID}-keyword`;
const keywordErrorId = `${keywordId}-error`;
const FILTER_ITEM = 'inline-block py-1 whitespace-nowrap';

/**
 * 게시된 고객 FAQ(#223). 검색 · 필터 · 페이지는 URL 쿼리로 서버에서 그리고, 답변은 네이티브 details 로 펼친다(JS 불필요).
 * 질문 · 답변은 plain text 라 JSX 텍스트로만 출력한다.
 */
export function CustomerFaqSection({
  faqs,
  query,
  labels,
  searchAction,
}: {
  faqs: CustomerFaqLoad;
  query: CustomerFaqQuery;
  labels: Dictionary['customerCare'];
  /** 지금 언어의 고객센터 경로(언어 접두어 포함) */
  searchAction: string;
}) {
  const filters = [
    { category: null, label: labels.faqAllCategories },
    ...FAQ_CATEGORIES.map((category) => ({ category, label: labels.faqCategories[category] })),
  ];

  return (
    <section
      id={CUSTOMER_FAQ_SECTION_ID}
      tabIndex={-1}
      aria-labelledby={headingId}
      className="mt-10 scroll-mt-28"
    >
      <h2 id={headingId} className="font-display text-2xl">
        {labels.faqHeading}
      </h2>
      {/* JS 없이 동작하는 GET 폼. faqPage 를 싣지 않아 검색하면 첫 페이지다 */}
      <form
        key={query.keyword ?? ''}
        action={`${searchAction}#${CUSTOMER_FAQ_SECTION_ID}`}
        method="get"
        role="search"
        aria-label={labels.faqSearch}
        className="mt-4 max-w-md"
      >
        {query.category && <input type="hidden" name="faqCategory" value={query.category} />}
        <label htmlFor={keywordId} className="mb-2 block text-sm font-medium">
          {labels.faqSearch}
        </label>
        <div className="flex items-center gap-2">
          <input
            id={keywordId}
            name="faqKeyword"
            type="search"
            defaultValue={query.keyword ?? ''}
            maxLength={CUSTOMER_FAQ_KEYWORD_MAX_LENGTH}
            aria-invalid={faqs.kind === 'tooManyKeywords' || undefined}
            aria-describedby={faqs.kind === 'tooManyKeywords' ? keywordErrorId : undefined}
            className="h-11 min-w-0 flex-1 rounded-md border border-border bg-bg px-3 text-base text-fg focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-fg"
          />
          <Button type="submit" className="h-11 shrink-0">
            {labels.faqSearchSubmit}
          </Button>
        </div>
      </form>
      {query.keyword && (
        <Link
          href={customerFaqHref({ ...query, keyword: null, page: 1 })}
          className="mt-2 inline-block py-1 text-sm underline underline-offset-4"
        >
          {labels.faqSearchClear}
        </Link>
      )}
      <nav aria-label={labels.faqCategoryNav} className="mt-4">
        <ul className="flex flex-wrap gap-x-5 gap-y-2 text-sm">
          {filters.map(({ category, label }) => {
            const active = query.category === category;
            return (
              <li key={category ?? 'ALL'}>
                <Link
                  href={customerFaqHref({ ...query, category, page: 1 })}
                  aria-current={active ? 'page' : undefined}
                  className={cx(
                    FILTER_ITEM,
                    active ? 'text-fg underline underline-offset-8' : 'text-muted-fg',
                  )}
                >
                  {label}
                </Link>
              </li>
            );
          })}
        </ul>
      </nav>
      <CustomerFaqList faqs={faqs} query={query} labels={labels} />
    </section>
  );
}

function emptyMessage(
  { category, keyword }: CustomerFaqQuery,
  labels: Dictionary['customerCare'],
): string {
  const categoryLabel = category && labels.faqCategories[category];
  if (keyword) {
    return categoryLabel
      ? fill(labels.faqCategorySearchEmpty, { category: categoryLabel, keyword })
      : fill(labels.faqSearchEmpty, { keyword });
  }
  return categoryLabel
    ? fill(labels.faqCategoryEmpty, { category: categoryLabel })
    : labels.faqEmpty;
}

function CustomerFaqList({
  faqs,
  query,
  labels,
}: {
  faqs: CustomerFaqLoad;
  query: CustomerFaqQuery;
  labels: Dictionary['customerCare'];
}) {
  if (faqs.kind === 'tooManyKeywords') {
    return (
      <p id={keywordErrorId} className="mt-4 text-sm">
        {labels.faqSearchTooManyWords}
      </p>
    );
  }
  if (faqs.kind === 'unavailable') {
    return <p className="mt-4 text-sm">{labels.faqUnavailable}</p>;
  }
  if (faqs.items.length === 0) {
    if (query.page > 1) {
      // 페이지 범위를 넘은 주소 — 같은 카테고리 · 검색어의 첫 페이지로 돌려보낸다
      return (
        <div className="mt-4 flex flex-wrap items-center gap-4 text-sm">
          <p>{labels.faqPageEmpty}</p>
          <Link
            href={customerFaqHref({ ...query, page: 1 })}
            className="underline underline-offset-4"
          >
            {labels.faqFirstPage}
          </Link>
        </div>
      );
    }
    return <p className="mt-4 text-sm wrap-anywhere">{emptyMessage(query, labels)}</p>;
  }

  const hasPrevious = query.page > 1;
  const hasNext = query.page < faqs.totalPages;
  return (
    <>
      <ul className="mt-6 space-y-3">
        {faqs.items.map(({ documentId, category, question, answer }) => (
          <li key={documentId}>
            <details className="bg-muted">
              <summary className="cursor-pointer px-4 py-4 text-sm leading-relaxed">
                {category && !query.category && (
                  <span className="mr-3 text-muted-fg">{labels.faqCategories[category]}</span>
                )}
                <span className="wrap-anywhere">{question}</span>
              </summary>
              <p className="px-4 pb-5 text-sm leading-relaxed wrap-anywhere whitespace-pre-line">
                {answer}
              </p>
            </details>
          </li>
        ))}
      </ul>
      {(hasPrevious || hasNext) && (
        <nav
          aria-label={labels.faqPagination}
          className="mt-6 flex flex-wrap items-center gap-x-6 gap-y-2 text-sm"
        >
          {hasPrevious && (
            <Link
              href={customerFaqHref({ ...query, page: query.page - 1 })}
              rel="prev"
              className="underline underline-offset-4"
            >
              {labels.faqPrevious}
            </Link>
          )}
          {query.page <= faqs.totalPages && (
            <span className="text-muted-fg">
              {fill(labels.faqPageStatus, { page: query.page, total: faqs.totalPages })}
            </span>
          )}
          {hasNext && (
            <Link
              href={customerFaqHref({ ...query, page: query.page + 1 })}
              rel="next"
              className="underline underline-offset-4"
            >
              {labels.faqNext}
            </Link>
          )}
        </nav>
      )}
    </>
  );
}
