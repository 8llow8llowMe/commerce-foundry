import type { Locale } from '@cf/ui';
import { unstable_rethrow } from 'next/navigation';
import { cache } from 'react';
import type { Dictionary } from '@/lib/i18n/dictionaries';
import { getI18n } from '@/lib/i18n/server';
import { serverFetch } from '@/lib/server-api';
import { customerCareShippingLines } from './customer-care-shipping';
import { readShippingPolicy, shippingNotice, type ShippingNotice } from './shipping-policy';

const CUSTOMER_CARE_SHIPPING_TIMEOUT_MS = 3000;

const loadShippingPolicyBody = cache((locale: Locale, anonymous: boolean) => {
  const path =
    locale === 'ko' ? '/api/v1/shipping-fees/policy' : '/api/v1/shipping-fees/international-policy';
  return anonymous
    ? serverFetch<unknown>(
        path,
        { signal: AbortSignal.timeout(CUSTOMER_CARE_SHIPPING_TIMEOUT_MS) },
        { anonymous: true },
      )
    : serverFetch<unknown>(path, undefined, { publicRead: true });
});

/**
 * 지금 언어의 배송비 안내. 국문은 국내 정책, 영문은 해외 정책이다(영문 스토어 고객은 해외 배송).
 * 정책이 없거나(null) 조회가 실패하면 null — 안내 없이 화면은 그대로 뜬다. 한 요청 안에서는 한 번만 부른다.
 */
export const loadShippingNotice = cache(async (): Promise<ShippingNotice | null> => {
  const { locale, dict } = await getI18n();
  const body = await loadShippingPolicyBody(locale, false).catch(() => null);
  const policy = readShippingPolicy(body, locale !== 'ko');
  return policy ? shippingNotice(policy, locale, dict.shipping) : null;
});

export async function loadCustomerCareShippingLines(
  locale: Locale,
  dict: Dictionary,
): Promise<string[]> {
  const body = await loadShippingPolicyBody(locale, true).catch((cause: unknown) => {
    unstable_rethrow(cause);
    return null;
  });
  return customerCareShippingLines(body, locale, dict);
}
