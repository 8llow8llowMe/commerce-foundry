'use client';

import { apiFetch, formatMoney } from '@cf/api-client';
import { Button, cx } from '@cf/ui';
import Link from 'next/link';
import { useCallback, useEffect, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { CatalogContextHelp } from '@/components/catalog-context-help/CatalogContextHelp';
import { LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import { loadProductDetail } from '@/lib/product/detail';
import { skuLabel } from '@/lib/stock/adjustment';
import type { ProductForStock } from '@/lib/stock/types';
import { SkuCostPanel } from './SkuCostPanel';

type Status =
  | { kind: 'loading' }
  | { kind: 'denied'; denied: AccessDenied }
  | { kind: 'notFound' }
  | { kind: 'loadFailed' }
  | { kind: 'ready'; product: ProductForStock };

/**
 * 상품 하나의 SKU 원가(#395). 옵션 · SKU 는 재고(#188)와 같이 어드민 상품 상세에서 읽는다(숨긴 상품 · 판매 종료 SKU 포함, #837).
 * 원가는 SKU 하나씩 패널에서 연다 — 현재 원가 API 가 SKU 단건이라 표에 다 펼치면 SKU 수만큼 부른다.
 */
export function ProductSkuCosts({ productId }: { productId: string }) {
  const [status, setStatus] = useState<Status>({ kind: 'loading' });
  const [selected, setSelected] = useState<string | null>(null);

  const denied = useCallback(
    (kind: AccessDenied) => setStatus({ kind: 'denied', denied: kind }),
    [],
  );

  // 상태는 응답 콜백에서만 바꾼다 — 마운트 effect 가 부른다
  const load = useCallback(
    () =>
      loadProductDetail(productId, apiFetch).then((loaded) => {
        if (loaded.kind === 'denied') setStatus({ kind: 'denied', denied: loaded.denied });
        else if (loaded.kind === 'notFound') setStatus({ kind: 'notFound' });
        else if (loaded.kind === 'failed') setStatus({ kind: 'loadFailed' });
        else {
          const product: ProductForStock = loaded.product;
          setStatus({ kind: 'ready', product });
        }
      }),
    [productId],
  );

  useEffect(() => {
    void load();
  }, [load]);

  return (
    <div className="flex max-w-4xl flex-col gap-6">
      <div className="flex flex-col gap-1">
        <Link href="/sku-costs" className="text-sm text-muted-fg underline underline-offset-4">
          상품 목록
        </Link>
        <h1 className="text-xl font-semibold">
          {status.kind === 'ready' ? `${status.product.name} 원가` : '원가'}
        </h1>
      </div>

      {status.kind === 'loading' && <p className="text-sm text-muted-fg">불러오는 중…</p>}
      {status.kind === 'denied' && <AccessNotice denied={status.denied} />}
      {status.kind === 'notFound' && (
        <p className="text-sm text-muted-fg">
          상품을 찾을 수 없습니다. 삭제된 상품이거나 주소가 바뀌었을 수 있습니다. 상품 목록에서 다시
          골라 주세요.
        </p>
      )}
      {status.kind === 'loadFailed' && (
        <div role="alert" className="flex items-center gap-4">
          <p className="text-sm text-danger">{LOAD_FAILED}</p>
          <Button
            variant="secondary"
            onClick={() => {
              setStatus({ kind: 'loading' });
              void load();
            }}
          >
            다시 불러오기
          </Button>
        </div>
      )}

      {status.kind === 'ready' && (
        <>
          <CatalogContextHelp screen="costDetail" />
          <div className="relative overflow-x-auto">
            <table className="w-full min-w-[34rem] text-left text-sm">
              <thead className="text-muted-fg">
                <tr>
                  <th className="py-2 pr-4 pl-3 font-medium">옵션</th>
                  <th className="py-2 pr-4 font-medium">판매 상태</th>
                  <th className="py-2 pr-4 font-medium">옵션 추가금</th>
                  <th className="py-2 pr-3 text-right font-medium">
                    <span className="sr-only">동작</span>
                  </th>
                </tr>
              </thead>
              <tbody>
                {status.product.skus.map((sku) => {
                  const label = skuLabel(status.product, sku.optionValueIds);
                  return (
                    <tr
                      key={sku.skuId}
                      // 고른 줄은 배경을 바꾸지 않고 왼쪽 막대로 표시한다 — 줄 배경이 보조 버튼 색과 같아 버튼이 사라져 보였다(#395 시연)
                      className={cx(
                        'border-l-4 odd:bg-muted/50',
                        selected === sku.skuId ? 'border-primary' : 'border-transparent',
                      )}
                    >
                      <td className="py-2 pr-4 pl-3 font-medium">{label}</td>
                      <td className="py-2 pr-4 whitespace-nowrap">{sku.saleStatus.name}</td>
                      <td className="py-2 pr-4 whitespace-nowrap">
                        {formatMoney(sku.additionalPrice)}
                      </td>
                      <td className="py-2 pr-3 text-right whitespace-nowrap">
                        <Button
                          variant={selected === sku.skuId ? 'primary' : 'secondary'}
                          className="h-8 px-3"
                          aria-label={`${label} 원가`}
                          aria-pressed={selected === sku.skuId}
                          onClick={() => setSelected(sku.skuId)}
                        >
                          {selected === sku.skuId ? '보는 중' : '원가 보기'}
                        </Button>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>

          {selected &&
            (() => {
              const sku = status.product.skus.find((item) => item.skuId === selected);
              if (!sku) return null;
              return (
                <SkuCostPanel
                  key={sku.skuId}
                  skuId={sku.skuId}
                  label={skuLabel(status.product, sku.optionValueIds)}
                  onDenied={denied}
                />
              );
            })()}
        </>
      )}
    </div>
  );
}
