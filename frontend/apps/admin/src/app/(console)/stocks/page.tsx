import type { Metadata } from 'next';
import { ProductPicker } from '@/components/product/ProductPicker';

export const metadata: Metadata = { title: '재고' };

export default function StocksPage() {
  return (
    <ProductPicker
      title="재고"
      description="재고를 볼 상품을 고르세요."
      basePath="/stocks"
      // 옵션 · SKU 를 어드민 상품 상세에서 읽어 숨긴 상품도 고른다(#837)
    />
  );
}
