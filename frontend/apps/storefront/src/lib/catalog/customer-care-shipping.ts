import { formatMoney, type Money } from '@cf/api-client';
import type { Locale } from '@cf/ui';
import { DOMESTIC_COUNTRY } from '@/lib/account/address-form';
import { countryOptions, policyCountryCodes } from '@/lib/account/countries';
import type { Dictionary } from '@/lib/i18n/dictionaries';
import { fill } from '@/lib/i18n/format';
import { readShippingPolicy } from './shipping-policy';

function isMarketMoney(value: unknown, currency: Money['currency']): value is Money {
  if (typeof value !== 'object' || value === null) return false;
  const money = value as Partial<Money>;
  return (
    money.currency === currency &&
    typeof money.amount === 'number' &&
    Number.isSafeInteger(money.amount) &&
    money.amount >= 0
  );
}

/** 해외 공개 정책의 국가 그룹에는 국가 코드와 무게 구간별 요금이 함께 들어간다. */
function hasInternationalRates(zone: unknown): boolean {
  if (typeof zone !== 'object' || zone === null) return false;
  const { rates } = zone as { rates?: unknown };
  return (
    Array.isArray(rates) &&
    rates.length > 0 &&
    rates.every((rate: unknown) => {
      if (typeof rate !== 'object' || rate === null) return false;
      const { maxWeightGrams, fee } = rate as { maxWeightGrams?: number; fee?: unknown };
      return (
        typeof maxWeightGrams === 'number' &&
        Number.isSafeInteger(maxWeightGrams) &&
        maxWeightGrams > 0 &&
        isMarketMoney(fee, 'USD')
      );
    })
  );
}

/** 고객센터에는 이 시장에서 적용되는 공개 정책의 확인된 항목만 표시한다. */
export function customerCareShippingLines(
  body: unknown,
  locale: Locale,
  dict: Dictionary,
): string[] {
  if (typeof body !== 'object' || body === null || !('freeShippingThreshold' in body)) return [];
  const international = locale === 'en';
  const policy = readShippingPolicy(body, international);
  const currency = international ? 'USD' : 'KRW';
  if (!policy || !isMarketMoney(policy.baseFee, currency)) return [];
  const { freeShippingThreshold } = policy;
  if (
    body.freeShippingThreshold !== null &&
    (!isMarketMoney(freeShippingThreshold, currency) || freeShippingThreshold.amount === 0)
  ) {
    return [];
  }

  const { customerCare: labels, shipping } = dict;
  const money = (value: Money) => formatMoney(value, locale);
  const baseFee = money(policy.baseFee);
  const lines = [];
  if (international) {
    const { zones } = body as { zones?: unknown };
    const codes = policyCountryCodes({
      zones: Array.isArray(zones) ? zones.filter(hasInternationalRates) : [],
    });
    const countries = countryOptions(codes, locale)
      .filter(({ code, name }) => code !== DOMESTIC_COUNTRY && code !== 'ZZ' && name !== code)
      .map(({ name }) => name);
    if (countries.length === 0) return [];
    lines.push(
      fill(shipping.internationalBase, { fee: baseFee }),
      fill(labels.shippingDestinations, {
        countries: new Intl.ListFormat(locale).format(countries),
      }),
    );
  } else {
    lines.push(fill(labels.shippingBaseFee, { fee: baseFee }));
  }

  if (freeShippingThreshold && (international || policy.baseFee.amount > 0)) {
    lines.push(fill(labels.shippingFreeOver, { amount: money(freeShippingThreshold) }));
  }

  const remoteAreas = policy.remoteAreas
    .filter(({ name, surcharge }) => name.trim() && isMarketMoney(surcharge, currency))
    .map(({ name, surcharge }) => fill(shipping.remoteArea, { name, fee: money(surcharge) }));
  if (remoteAreas.length > 0) {
    lines.push(fill(labels.shippingRemote, { areas: remoteAreas.join(', ') }));
  }
  return [...lines, labels.shippingCheckout];
}
