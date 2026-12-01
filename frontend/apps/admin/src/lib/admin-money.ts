import { formatMoney, type Money } from '@cf/api-client';

/** Format the recorded amount without rounding large USD values to the wrong cent. */
export function formatAdminMoney({ amount, currency }: Money): string {
  if (currency === 'USD' && Number.isSafeInteger(amount) && Math.abs(amount) >= 100 * 2 ** 46) {
    const cents = amount % 100;
    const wholeDollars = formatMoney({ amount: amount - cents, currency });
    return wholeDollars.replace(/\.00$/, `.${String(Math.abs(cents)).padStart(2, '0')}`);
  }
  return formatMoney({ amount, currency });
}
