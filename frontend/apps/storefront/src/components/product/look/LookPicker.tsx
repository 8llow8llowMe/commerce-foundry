'use client';

import { Button, cx } from '@cf/ui';
import { Link } from '@/components/i18n/Link';
import { useEffect, useId, useRef, useState } from 'react';
import { useDictionary, useFormatMoney } from '@/components/i18n/LocaleProvider';
import { ProductPrice } from '@/components/product/ProductPrice';
import { OptionGroupsField } from '@/components/product/detail/OptionGroupsField';
import {
  lookCartLines,
  lookPickable,
  type LookPick,
  type LookProduct,
} from '@/lib/catalog/look-cart';
import { displayPrice, resolveSku, selectOption } from '@/lib/catalog/option-selection';
import { CartActionNotice } from '@/components/cart/CartActionNotice';
import { useCartAction } from '@/lib/cart/use-cart-action';
import { fill } from '@/lib/i18n/format';

/**
 * Shop the Look 구성품 목록 — 메인 04 영역과 상품 상세가 함께 쓴다.
 * 상품마다 함께 담기 여부와 옵션을 고르고, lookCartLines 로 담을 SKU 를 정한다.
 * 고른 SKU 를 한 줄씩 차례로 장바구니에 담는다(#26). 중간에 실패하면 담긴 수와 이유를 함께 알린다.
 * 합계는 보이지 않는다(금액은 서버 값만 — 장바구니가 계산한다).
 *
 * floatingAction 이면 모바일에서 목록이 화면에 있는 동안 담기 버튼을 하단에 고정한다(메인 04, #59).
 * 상품 상세는 구매 패널이 이미 하단 바를 쓰므로 끈다.
 */
export function LookPicker({
  products,
  currentProductId,
  floatingAction = false,
  browseOnly = false,
}: {
  products: LookProduct[];
  /** 상품 상세에서 지금 보는 상품 */
  currentProductId?: string;
  floatingAction?: boolean;
  browseOnly?: boolean;
}) {
  const rootRef = useRef<HTMLDivElement>(null);
  const [inView, setInView] = useState(false);
  useEffect(() => {
    const root = rootRef.current;
    if (!floatingAction || !root) return;
    const observer = new IntersectionObserver(([entry]) =>
      setInView(entry?.isIntersecting ?? false),
    );
    observer.observe(root);
    return () => observer.disconnect();
  }, [floatingAction]);

  const baseId = useId();
  const noticeId = useId();
  const dict = useDictionary();
  const t = dict.look;
  const cart = useCartAction();
  const formatMoney = useFormatMoney();
  const [picks, setPicks] = useState<LookPick[]>(() =>
    products.map((product) => ({ product, included: lookPickable(product), selection: {} })),
  );

  const update = (productId: string, change: (pick: LookPick) => LookPick) => {
    cart.clear();
    setPicks((current) =>
      current.map((pick) => (pick.product.productId === productId ? change(pick) : pick)),
    );
  };

  const { lines, incomplete } = lookCartLines(picks);
  const notice =
    incomplete.length > 0
      ? fill(t.selectOptions, { names: incomplete.join(', ') })
      : lines.length === 0
        ? t.pickItems
        : t.ready;
  const canAdd = !browseOnly && incomplete.length === 0 && lines.length > 0;
  const addAll = () => {
    if (!canAdd) return;
    void cart.add(lines.map((line) => ({ ...line, customOptions: [], maxQuantity: null })));
  };

  return (
    <div ref={rootRef} className="flex flex-col gap-6">
      <ul className="flex flex-col gap-6">
        {picks.map(({ product, included, selection }, index) => {
          const pickable = lookPickable(product);
          const sku =
            pickable && included ? resolveSku(product.optionGroups, product.skus, selection) : null;
          const price = pickable ? displayPrice(product, sku) : null;
          const checkboxId = `${baseId}-${index}`;
          const current = product.productId === currentProductId;
          return (
            <li key={product.productId} className="flex gap-4">
              <input
                id={checkboxId}
                type="checkbox"
                checked={included}
                disabled={browseOnly || !pickable}
                onChange={(event) =>
                  update(product.productId, (pick) => ({
                    ...pick,
                    included: event.target.checked,
                  }))
                }
                className="mt-1 size-4 shrink-0 accent-fg"
              />
              <div className="aspect-[3/4] w-13 shrink-0 self-start bg-muted lg:w-16">
                {product.thumbnail && (
                  // eslint-disable-next-line @next/next/no-img-element
                  <img
                    src={product.thumbnail.url}
                    alt=""
                    loading="lazy"
                    decoding="async"
                    className="size-full object-cover"
                  />
                )}
              </div>
              <div className="flex min-w-0 flex-1 flex-col gap-3 text-sm">
                {/* 칸이 좁으면 가격을 다음 줄로 내려 상품 이름이 가려지지 않게 한다. */}
                <div
                  className={cx(
                    'flex items-baseline justify-between gap-x-4',
                    price !== null && 'flex-wrap gap-y-1',
                  )}
                >
                  <label
                    htmlFor={checkboxId}
                    className={cx(
                      'min-w-0 truncate text-base font-medium',
                      price !== null && 'flex-1 basis-24',
                    )}
                  >
                    {product.name}
                    {current && (
                      <span className="text-xs font-normal text-muted-fg"> · {t.current}</span>
                    )}
                  </label>
                  {price ? (
                    <ProductPrice
                      price={price}
                      className="ml-auto max-w-full shrink-0 justify-end gap-x-2 text-muted-fg"
                    />
                  ) : (
                    <span className="shrink-0 text-muted-fg">
                      {formatMoney(product.salePrice)}
                      {product.saleStatus.code !== 'ON_SALE' && ` · ${product.saleStatus.name}`}
                    </span>
                  )}
                </div>

                {!browseOnly && product.customOrder && product.saleStatus.code === 'ON_SALE' ? (
                  <p className="text-xs text-muted-fg">
                    {t.customOrder}{' '}
                    {!current && (
                      <Link
                        href={`/products/${product.productId}`}
                        className="underline underline-offset-4"
                      >
                        {t.orderFromProduct}
                      </Link>
                    )}
                  </p>
                ) : (
                  pickable &&
                  included && (
                    <OptionGroupsField
                      groups={product.optionGroups}
                      skus={product.skus}
                      selection={selection}
                      namePrefix={`${checkboxId}-`}
                      size="sm"
                      onSelect={(groupId, valueId) =>
                        update(product.productId, (pick) => ({
                          ...pick,
                          selection: selectOption(product.skus, pick.selection, groupId, valueId),
                        }))
                      }
                    />
                  )
                )}

                {!current && (
                  <Link
                    href={`/products/${product.productId}`}
                    className="self-start text-xs text-muted-fg underline-offset-4 hover:text-fg hover:underline"
                  >
                    {t.viewProduct} <span aria-hidden>→</span>
                  </Link>
                )}
              </div>
            </li>
          );
        })}
      </ul>

      <div
        className={cx(
          'flex flex-col gap-3',
          floatingAction &&
            'fixed inset-x-0 bottom-0 z-30 bg-bg px-4 py-3 transition lg:static lg:bg-transparent lg:p-0',
          floatingAction &&
            !inView &&
            'pointer-events-none translate-y-full opacity-0 lg:pointer-events-auto lg:translate-y-0 lg:opacity-100',
        )}
      >
        <Button
          disabled={!canAdd || cart.pending || cart.coolingDown}
          onClick={addAll}
          variant="secondary"
          className="h-12 w-full"
          aria-describedby={browseOnly ? undefined : noticeId}
        >
          {cart.pending ? dict.product.purchase.adding : t.addAll}
          {!browseOnly && !cart.pending && lines.length > 0 && ` (${lines.length})`}
        </Button>
        {!browseOnly && <CartActionNotice id={noticeId} result={cart.result} notice={notice} />}
      </div>
    </div>
  );
}
