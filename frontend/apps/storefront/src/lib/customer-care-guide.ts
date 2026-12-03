import type { Locale } from '@cf/ui';
import { unstable_rethrow } from 'next/navigation';
import { serverFetch } from '@/lib/server-api';

const CUSTOMER_CARE_GUIDE_TIMEOUT_MS = 3000;

function publishedText(value: unknown): string | null {
  return typeof value === 'string' && value.trim() ? value : null;
}

export async function loadCustomerCareGuide(locale: Locale) {
  const query = new URLSearchParams({ locale });
  const body = await serverFetch<unknown>(
    `/api/v1/store/customer-care-guides?${query}`,
    { cache: 'no-store', signal: AbortSignal.timeout(CUSTOMER_CARE_GUIDE_TIMEOUT_MS) },
    { anonymous: true },
  ).catch((cause: unknown) => {
    unstable_rethrow(cause);
    return null;
  });

  if (typeof body !== 'object' || body === null) return null;
  const {
    locale: publishedLocale,
    publishedAt,
    deliveryPeriodText,
    exchangeReturnText,
  } = body as Record<string, unknown>;
  if (publishedLocale !== locale || !publishedText(publishedAt)) return null;

  return {
    deliveryPeriodText: publishedText(deliveryPeriodText),
    exchangeReturnText: publishedText(exchangeReturnText),
  };
}
