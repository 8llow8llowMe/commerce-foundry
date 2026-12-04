import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { SettlementView } from '@/components/settlement/SettlementView';
import { authCookies } from '@/lib/auth-cookies';
import { canManageSettlement } from '@/lib/auth/permissions';
import { operatorRoleOfToken } from '@/lib/auth/session-member';
import { parseSettlementQuery } from '@/lib/settlement/query';

export const metadata: Metadata = { title: '정산 조회' };

/**
 * 어드민 정산 조회(#221). 대사 불일치의 직접 해소 버튼을 거를 역할은 서버에서 access 쿠키의 `role` claim 만 읽어 넘긴다 —
 * 토큰은 브라우저로 보내지 않는다(#237). 역할을 모르면(null) 숨기지 않고 서버 403 에 맡긴다.
 */
export default async function SettlementsPage({ searchParams }: PageProps<'/settlements'>) {
  const { query, latestDate } = parseSettlementQuery(await searchParams, new Date());
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  return (
    <SettlementView query={query} latestDate={latestDate} canManage={canManageSettlement(role)} />
  );
}
