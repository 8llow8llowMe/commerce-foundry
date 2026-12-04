import { ApiError } from '@cf/api-client';
import type { Locale } from '@cf/ui';
import { unstable_rethrow } from 'next/navigation';
import { serverFetch } from '@/lib/server-api';

const CUSTOMER_CARE_GUIDE_TIMEOUT_MS = 3000;

export type CustomerCareGuideLoad =
  | { kind: 'published'; deliveryPeriodText: string | null; exchangeReturnText: string | null }
  | { kind: 'empty' }
  | { kind: 'unavailable' };

function publishedText(value: unknown): string | null {
  return typeof value === 'string' && value.trim() ? value : null;
}

export async function loadCustomerCareGuide(locale: Locale): Promise<CustomerCareGuideLoad> {
  const query = new URLSearchParams({ locale });
  try {
    const body = await serverFetch<unknown>(
      `/api/v1/store/customer-care-guides?${query}`,
      { cache: 'no-store', signal: AbortSignal.timeout(CUSTOMER_CARE_GUIDE_TIMEOUT_MS) },
      { anonymous: true },
    );
    if (typeof body !== 'object' || body === null) return { kind: 'unavailable' };
    const {
      locale: publishedLocale,
      publishedAt,
      deliveryPeriodText,
      exchangeReturnText,
    } = body as Record<string, unknown>;
    if (
      publishedLocale !== locale ||
      !publishedText(publishedAt) ||
      [deliveryPeriodText, exchangeReturnText].some(
        (value) => value != null && typeof value !== 'string',
      )
    ) {
      return { kind: 'unavailable' };
    }

    return {
      kind: 'published',
      deliveryPeriodText: publishedText(deliveryPeriodText),
      exchangeReturnText: publishedText(exchangeReturnText),
    };
  } catch (cause) {
    unstable_rethrow(cause);
    return cause instanceof ApiError &&
      cause.kind === 'notFound' &&
      cause.code === 'CUSTOMER_CARE_GUIDE_001'
      ? { kind: 'empty' }
      : { kind: 'unavailable' };
  }
}
