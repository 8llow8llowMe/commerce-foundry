import { ApiError } from '@cf/api-client';
import type { Locale } from '@cf/ui';
import { unstable_rethrow } from 'next/navigation';
import { CUSTOMER_CARE_PATH } from '@/lib/customer-care';
import { serverFetch } from '@/lib/server-api';

const CUSTOMER_FAQS_TIMEOUT_MS = 3000;

/** 한 화면에 보이는 FAQ 수. BE 허용 범위는 1~100 이다 */
export const CUSTOMER_FAQ_PAGE_SIZE = 10;

/** 사람이 고친 URL 의 큰 숫자를 그대로 보내지 않는다. 이보다 뒤는 첫 페이지로 둔다 */
const MAX_FAQ_PAGE = 10_000;

/** BE FAQ 카테고리 코드(#222). 표시 이름은 언어 사전에서 코드로 찾는다 — 응답의 name 은 국문이다 */
export const FAQ_CATEGORIES = [
  'SHIPPING',
  'SHIPPING_FEE',
  'INTERNATIONAL_SHIPPING',
  'EXCHANGE_REFUND',
  'SIZE',
  'MATERIAL',
  'PRODUCTION_TIME',
  'CUSTOMIZATION',
  'OTHER',
] as const;
export type FaqCategory = (typeof FAQ_CATEGORIES)[number];

/** BE 검색어 상한(앞뒤 공백 제외, UTF-16 길이). 넘으면 400 이다 */
export const CUSTOMER_FAQ_KEYWORD_MAX_LENGTH = 100;

/**
 * 고객센터 화면의 FAQ 상태. URL 쿼리(`?faqCategory=&faqKeyword=&faqPage=`)가 정본이고 page 는 1 부터다.
 * keyword 는 고객이 쓴 글이라 로그로 남기지 않는다.
 */
export type CustomerFaqQuery = {
  category: FaqCategory | null;
  keyword: string | null;
  page: number;
};

/** FAQ 링크가 고객센터의 FAQ 섹션으로 돌아오게 한다 */
export const CUSTOMER_FAQ_SECTION_ID = 'customer-care-faq';

export type CustomerFaqItem = {
  documentId: string;
  category: FaqCategory | null;
  question: string;
  answer: string;
};

export type CustomerFaqLoad =
  | { kind: 'loaded'; items: CustomerFaqItem[]; totalPages: number }
  /** 검색 낱말이 BE 상한을 넘었다(SUPPORT_134). 낱말 나누기 규칙은 BE 에만 둔다 */
  | { kind: 'tooManyKeywords' }
  | { kind: 'unavailable' };

type RawSearchParams = Record<string, string | string[] | undefined>;

const first = (value: string | string[] | undefined) => (Array.isArray(value) ? value[0] : value);

export function isFaqCategory(value: unknown): value is FaqCategory {
  return FAQ_CATEGORIES.some((category) => category === value);
}

/** 잘못된 값은 API 에 보내지 않고 기본값(전체 · 검색 없음 · 1페이지)으로 둔다 */
export function parseCustomerFaqQuery(raw: RawSearchParams): CustomerFaqQuery {
  const category = first(raw.faqCategory);
  const keyword = first(raw.faqKeyword)?.trim() ?? '';
  const page = first(raw.faqPage);
  const pageNumber = page && /^\d{1,5}$/.test(page) ? Number(page) : 1;
  return {
    category: isFaqCategory(category) ? category : null,
    keyword: keyword && keyword.length <= CUSTOMER_FAQ_KEYWORD_MAX_LENGTH ? keyword : null,
    page: pageNumber >= 1 && pageNumber <= MAX_FAQ_PAGE ? pageNumber : 1,
  };
}

/** 화면 URL(언어 없는 앱 경로). 기본값은 쿼리에서 빼고 FAQ 섹션으로 이동한다 */
export function customerFaqHref(query: CustomerFaqQuery): string {
  const params = new URLSearchParams();
  if (query.category) params.set('faqCategory', query.category);
  if (query.keyword) params.set('faqKeyword', query.keyword);
  if (query.page > 1) params.set('faqPage', String(query.page));
  const search = params.toString();
  return `${CUSTOMER_CARE_PATH}${search ? `?${search}` : ''}#${CUSTOMER_FAQ_SECTION_ID}`;
}

const API_LOCALES: Record<Locale, 'KO' | 'EN'> = { ko: 'KO', en: 'EN' };

const isCount = (value: unknown): value is number =>
  typeof value === 'number' && Number.isSafeInteger(value) && value >= 0;

const filledText = (value: unknown): value is string =>
  typeof value === 'string' && value.trim() !== '';

/** 형식이 틀린 항목은 빼고, 모르는 카테고리는 항목은 보이되 라벨을 붙이지 않는다 */
function faqItem(value: unknown): CustomerFaqItem | null {
  if (typeof value !== 'object' || value === null) return null;
  const { documentId, revisionNumber, category, question, answer } = value as Record<
    string,
    unknown
  >;
  if (
    !filledText(documentId) ||
    !isCount(revisionNumber) ||
    !filledText(question) ||
    !filledText(answer)
  ) {
    return null;
  }
  const code =
    typeof category === 'object' && category !== null
      ? (category as { code?: unknown }).code
      : undefined;
  return { documentId, category: isFaqCategory(code) ? code : null, question, answer };
}

/** 게시된 고객 FAQ 한 페이지. 비로그인 공개 API 라 토큰을 싣지 않고, BE 가 no-store 라 캐시하지 않는다 */
export async function loadCustomerFaqs(
  locale: Locale,
  query: CustomerFaqQuery,
): Promise<CustomerFaqLoad> {
  const params = new URLSearchParams({ locale: API_LOCALES[locale] });
  if (query.category) params.set('category', query.category);
  if (query.keyword) params.set('keyword', query.keyword);
  params.set('page', String(query.page - 1));
  params.set('size', String(CUSTOMER_FAQ_PAGE_SIZE));
  try {
    const body = await serverFetch<unknown>(
      `/api/v1/support/faqs?${params}`,
      { cache: 'no-store', signal: AbortSignal.timeout(CUSTOMER_FAQS_TIMEOUT_MS) },
      { anonymous: true },
    );
    if (typeof body !== 'object' || body === null) return { kind: 'unavailable' };
    const { contents, totalPages } = body as Record<string, unknown>;
    if (!Array.isArray(contents) || !isCount(totalPages)) return { kind: 'unavailable' };

    const seen = new Set<string>();
    const items = contents.flatMap((value) => {
      const item = faqItem(value);
      if (!item || seen.has(item.documentId)) return [];
      seen.add(item.documentId);
      return [item];
    });
    // 받은 항목이 모두 형식 오류면 빈 목록이 아니라 조회 실패로 본다.
    if (contents.length > 0 && items.length === 0) return { kind: 'unavailable' };
    return { kind: 'loaded', items, totalPages };
  } catch (cause) {
    unstable_rethrow(cause);
    if (cause instanceof ApiError && cause.code === 'SUPPORT_134') {
      return { kind: 'tooManyKeywords' };
    }
    // 쿼리는 정규화해 보내므로 그 밖의 4xx(SUPPORT_102 · 113 · 114 · 198 · 검색어 길이) · 시간 초과 · 연결 실패는 모두
    // FAQ 영역만 장애로 안내한다 — 연락처 · 배송 · 고객 안내는 그대로 보인다
    return { kind: 'unavailable' };
  }
}
