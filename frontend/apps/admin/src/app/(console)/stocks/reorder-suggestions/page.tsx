import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { ReorderSuggestions } from '@/components/stock/ReorderSuggestions';
import { authCookies } from '@/lib/auth-cookies';
import { canManageInventory } from '@/lib/auth/permissions';
import { operatorRoleOfToken } from '@/lib/auth/session-member';
import { parseReorderQuery } from '@/lib/stock/reorder';

export const metadata: Metadata = { title: '재주문 추천' };

/**
 * 어드민 재주문 추천(#841). 조건은 주소가 정본이다 — 허용 값만 읽고 나머지는 "전체" 다.
 * 재주문 설정 저장 · 삭제 버튼을 거를 역할은 서버에서 access 쿠키의 `role` claim 만 읽어 넘긴다(#237). 역할을 모르면 숨기지 않는다.
 */
export default async function ReorderSuggestionsPage({
  searchParams,
}: PageProps<'/stocks/reorder-suggestions'>) {
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  return (
    <ReorderSuggestions
      query={parseReorderQuery(await searchParams)}
      canManage={canManageInventory(role) ?? true}
    />
  );
}
