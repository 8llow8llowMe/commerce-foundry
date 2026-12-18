import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { ProductOptionsEditor } from '@/components/product/ProductOptionsEditor';
import { ProductEditGate } from '@/components/product/ProductEditGate';
import { authCookies } from '@/lib/auth-cookies';
import { canManageCatalog } from '@/lib/auth/permissions';
import { operatorRoleOfToken } from '@/lib/auth/session-member';

export const metadata: Metadata = { title: '상품 옵션 · SKU 수정' };

/**
 * 어드민 상품 옵션 · SKU 수정(#29 · BE #573 · #576 · #583 · #585) · 추가 통화 가격(#20 B2). 상세를 읽어 폼들에 넘긴다.
 * access 쿠키의 역할로 추가 통화 가격 편집을 거른다(#237 — 상품 쓰기 권한이 없으면 읽기 전용, 역할을 모르면 서버 403 에 맡긴다).
 */
export default async function Page({ params }: PageProps<'/products/[productId]/edit/options'>) {
  const { productId } = await params;
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  return (
    <ProductEditGate productId={productId}>
      {(product) => (
        <ProductOptionsEditor product={product} canManageCatalog={canManageCatalog(role)} />
      )}
    </ProductEditGate>
  );
}
