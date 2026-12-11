import { cx } from '@cf/ui';
import { useDictionary, useFormatMoney } from '@/components/i18n/LocaleProvider';
import type { DisplayPrice } from '@/lib/catalog/option-selection';

export function ProductPrice({ price, className }: { price: DisplayPrice; className: string }) {
  const labels = useDictionary().price;
  const formatMoney = useFormatMoney();

  return (
    <p className={cx('flex flex-wrap items-baseline', className)}>
      {price.discountRate !== null && (
        <span className="font-medium">
          <span className="sr-only">{labels.discountRate} </span>
          {price.discountRate}%
        </span>
      )}
      <span>
        {formatMoney(price.salePrice)}
        {price.from && (
          <>
            <span aria-hidden>~</span>
            <span className="sr-only"> {labels.from}</span>
          </>
        )}
      </span>
      {price.listPrice && (
        <del className="text-sm text-muted-fg">
          <span className="sr-only">{labels.listPrice} </span>
          {formatMoney(price.listPrice)}
        </del>
      )}
    </p>
  );
}
