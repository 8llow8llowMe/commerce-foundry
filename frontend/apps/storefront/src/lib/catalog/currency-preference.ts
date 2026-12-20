import type { Currency } from '@cf/api-client';
import { cookies } from 'next/headers';
import { secureCatalogCurrencyCookie, storeSelectableCurrencies } from '@/lib/env';

const COOKIE_NAME = 'cf_catalog_currency';
const COOKIE_MAX_AGE = 60 * 60 * 24 * 365;
export const DEFAULT_CATALOG_CURRENCY = 'default';

export type CatalogCurrencyPreference = {
  currencies: Currency[];
  currency: Currency | undefined;
};

export async function getCatalogCurrencyPreference(): Promise<CatalogCurrencyPreference> {
  const currencies = storeSelectableCurrencies();
  if (currencies.length === 0) return { currencies, currency: undefined };
  const stored = (await cookies()).get(COOKIE_NAME)?.value;
  return { currencies, currency: currencies.find((currency) => currency === stored) };
}

export async function setCatalogCurrency(formData: FormData): Promise<void> {
  'use server';

  const currencies = storeSelectableCurrencies();
  const [value, ...remaining] = formData.getAll('currency');
  if (currencies.length === 0 || remaining.length !== 0) return;

  const currency = currencies.find((candidate) => candidate === value);
  if (!currency && value !== DEFAULT_CATALOG_CURRENCY) return;

  (await cookies()).set(COOKIE_NAME, currency ?? '', {
    httpOnly: true,
    sameSite: 'lax',
    secure: secureCatalogCurrencyCookie,
    path: '/',
    maxAge: currency ? COOKIE_MAX_AGE : 0,
  });
}
