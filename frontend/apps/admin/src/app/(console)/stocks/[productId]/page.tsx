import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { ProductStocks } from '@/components/stock/ProductStocks';
import { authCookies } from '@/lib/auth-cookies';
import { canManageInventory } from '@/lib/auth/permissions';
import { operatorRoleOfToken } from '@/lib/auth/session-member';

export const metadata: Metadata = { title: '재고' };

/**
 * 상품 하나의 SKU 별 재고(#188). 상품 id 는 숫자 문자열이다 — 형식이 틀리면 상품 API 가 404 · 400 으로 답한다.
 * access 쿠키의 역할로 품절 임박 기준 저장 · 해제(`INVENTORY_MANAGE`, #229)를 가른다 — 역할을 모르면 열어 두고 서버 403 안내에 맡긴다.
 */
export default async function ProductStocksPage({ params }: PageProps<'/stocks/[productId]'>) {
  const { productId } = await params;
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  return <ProductStocks productId={productId} canManage={canManageInventory(role) ?? true} />;
}
