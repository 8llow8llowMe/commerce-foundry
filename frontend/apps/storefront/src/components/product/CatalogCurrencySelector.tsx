import { Button, cx } from '@cf/ui';
import {
  DEFAULT_CATALOG_CURRENCY,
  setCatalogCurrency,
  type CatalogCurrencyPreference,
} from '@/lib/catalog/currency-preference';
import type { Dictionary } from '@/lib/i18n/dictionaries/ko';

export function CatalogCurrencySelector({
  preference,
  labels,
  className,
}: {
  preference: CatalogCurrencyPreference;
  labels: Dictionary['catalogCurrency'];
  className?: string;
}) {
  const { currencies, currency } = preference;
  if (currencies.length === 0) return null;
  const selected = currency ?? DEFAULT_CATALOG_CURRENCY;

  return (
    <div className={cx('flex flex-col gap-2', className)}>
      <form action={setCatalogCurrency} className="flex flex-wrap items-end gap-2">
        <label className="flex flex-col gap-1 text-sm">
          {labels.label}
          <select
            key={selected}
            name="currency"
            defaultValue={selected}
            className="h-11 rounded-md border border-border bg-bg px-3 text-fg"
          >
            <option value={DEFAULT_CATALOG_CURRENCY}>{labels.default}</option>
            {currencies.map((option) => (
              <option key={option} value={option}>
                {option}
              </option>
            ))}
          </select>
        </label>
        <Button type="submit" variant="secondary" className="h-11">
          {labels.apply}
        </Button>
      </form>
      {currency && <p className="text-sm text-muted-fg">{labels.browseOnly}</p>}
    </div>
  );
}
