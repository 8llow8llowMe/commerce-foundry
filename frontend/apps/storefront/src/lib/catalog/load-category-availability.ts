import type { Locale } from '@cf/ui';
import { unstable_rethrow } from 'next/navigation';
import { cache } from 'react';
import { serverFetch } from '@/lib/server-api';
import { NO_UNAVAILABLE_CATEGORIES, readUnavailableCategoryIds } from './category-availability';

export const CATEGORY_AVAILABILITY_PATH = '/api/v1/categories/availability?market=KR';
const TIMEOUT_MS = 3000;

/** 국제 배송을 안내하는 영문 화면에는 국내 시장의 판정을 적용하지 않는다. */
export const loadUnavailableCategoryIds = cache(async (locale: Locale) => {
  if (locale !== 'ko') return NO_UNAVAILABLE_CATEGORIES;

  try {
    const body = await serverFetch<unknown>(
      CATEGORY_AVAILABILITY_PATH,
      { cache: 'no-store', signal: AbortSignal.timeout(TIMEOUT_MS) },
      { anonymous: true },
    );
    return readUnavailableCategoryIds(body);
  } catch (cause) {
    unstable_rethrow(cause);
    return NO_UNAVAILABLE_CATEGORIES;
  }
});
