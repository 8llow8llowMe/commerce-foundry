import type { Metadata } from 'next';
import { ProductContentBlocksEditForm } from '@/components/product/ProductContentBlocksEditForm';
import { ProductEditGate } from '@/components/product/ProductEditGate';

export const metadata: Metadata = { title: '상품 상세 콘텐츠 수정' };

/** 어드민 상품 상세 콘텐츠 블록 수정(#826 · BE #810). 상세를 읽어 폼에 `version` 과 함께 넘긴다. */
export default async function Page({
  params,
}: PageProps<'/products/[productId]/edit/content-blocks'>) {
  const { productId } = await params;
  return (
    <ProductEditGate productId={productId}>
      {(product) => <ProductContentBlocksEditForm product={product} />}
    </ProductEditGate>
  );
}
