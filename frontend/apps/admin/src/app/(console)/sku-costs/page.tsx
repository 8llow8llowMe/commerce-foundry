import type { Metadata } from 'next';
import { CatalogContextHelp } from '@/components/catalog-context-help/CatalogContextHelp';
import { ProductPicker } from '@/components/product/ProductPicker';

export const metadata: Metadata = { title: '원가' };

export default function SkuCostsPage() {
  return (
    <ProductPicker
      title="원가"
      description="SKU 원가를 볼 상품을 고르세요."
      basePath="/sku-costs"
      help={<CatalogContextHelp screen="costList" />}
      // 재고와 같다 — 옵션 · SKU 를 어드민 상품 상세에서 읽어 숨긴 상품도 고른다(#837)
    />
  );
}
