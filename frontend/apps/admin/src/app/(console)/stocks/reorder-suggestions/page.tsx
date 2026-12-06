import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { ReorderSuggestions } from '@/components/stock/ReorderSuggestions';
import { authCookies } from '@/lib/auth-cookies';
import { canManageInventory } from '@/lib/auth/permissions';
import { memberIdOfToken, operatorRoleOfToken } from '@/lib/auth/session-member';
import { parseReorderQuery } from '@/lib/stock/reorder';
import { reorderExplanationOperator } from '@/lib/stock/reorder-explanation';

export const metadata: Metadata = { title: '재주문 추천' };

/**
 * 어드민 재주문 추천(#841). 조건은 주소가 정본이다 — 허용 값만 읽고 나머지는 "전체" 다.
 * access 쿠키의 역할로 재주문 설정 버튼을 거르고(#237), 운영자나 역할이 바뀌면 목록을 다시 읽는다.
 */
export default async function ReorderSuggestionsPage({
  searchParams,
}: PageProps<'/stocks/reorder-suggestions'>) {
  const store = await cookies();
  const token = store.get(authCookies.accessName)?.value;
  const operatorId = memberIdOfToken(token);
  const role = operatorRoleOfToken(token);
  return (
    <ReorderSuggestions
      key={`${operatorId ?? ''}:${role ?? ''}`}
      query={parseReorderQuery(await searchParams)}
      canManage={canManageInventory(role) ?? true}
      explanationOperatorId={reorderExplanationOperator(role, operatorId)}
    />
  );
}
