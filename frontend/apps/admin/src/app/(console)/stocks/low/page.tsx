import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { LowStockList } from '@/components/stock/LowStockList';
import { authCookies } from '@/lib/auth-cookies';
import { canManageInventory } from '@/lib/auth/permissions';
import { operatorRoleOfToken } from '@/lib/auth/session-member';
import { parseLowStockQuery } from '@/lib/stock/low';

export const metadata: Metadata = { title: '품절 임박 SKU' };

/**
 * 어드민 품절 임박 SKU(#225). 조건(page)은 주소가 정본이고 허용 값만 읽는다. 권한은 `/stocks` 의 INVENTORY_READ 를 따른다.
 * access 쿠키의 역할로 기준 저장 · 해제(`INVENTORY_MANAGE`)를 가른다(#229) — 역할을 모르면 열어 두고 서버 403 안내에 맡긴다.
 */
export default async function LowStockPage({ searchParams }: PageProps<'/stocks/low'>) {
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  return (
    <LowStockList
      query={parseLowStockQuery(await searchParams)}
      canManage={canManageInventory(role) ?? true}
    />
  );
}
