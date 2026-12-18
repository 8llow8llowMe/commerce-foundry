'use client';

import { useEffect } from 'react';
import type { CurrencyPrices } from '@/lib/product/currency-prices';
import type { AdminProductDetail } from '@/lib/product/detail';

/** 옵션 · SKU 화면(`ProductOptionsEditor`)의 폼 이름 */
export type PanelName = 'names' | 'skus' | 'currency' | 'add' | 'retire';

/** 한 화면의 폼들이 나눠 쓰는 것. 저장 · 다시 읽기가 끝나면 모든 폼이 새 상품으로 다시 그려진다 */
export type PanelProps = {
  product: AdminProductDetail;
  /** 다른 폼을 고치는 중 — 이 폼은 잠근다(저장하면 버전이 바뀌어 다른 폼의 입력이 사라지므로 한 번에 한 폼만) */
  locked: boolean;
  onDirty: (dirty: boolean) => void;
  onSaved: (saved: AdminProductDetail, message: string) => void;
  onReloaded: (latest: AdminProductDetail) => void;
  /**
   * 마지막으로 읽은 추가 통화 가격(#20 B2). 읽지 못했거나 기능이 꺼졌으면 null — SKU 저장 · 옵션 은퇴의
   * `SKU_ADMIN_004` 에 "추가 통화 가격을 먼저 고친다" 안내를 붙일지 가른다(`skuPriceHintsOf`).
   */
  currencyPrices?: Pick<CurrencyPrices, 'currencyPrices'> | null;
};

export const LOCKED_NOTICE =
  '다른 폼을 고치는 중입니다. 그 폼을 저장하거나 되돌린 뒤 고칠 수 있습니다.';

/** 폼의 "고치는 중" 을 부모에 알린다 */
export function useReportDirty(dirty: boolean, onDirty: (dirty: boolean) => void) {
  useEffect(() => {
    onDirty(dirty);
  }, [dirty, onDirty]);
}
