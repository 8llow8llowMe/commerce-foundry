import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { KnowledgeList } from '@/components/knowledge/KnowledgeList';
import { authCookies } from '@/lib/auth-cookies';
import { operatorRoleOfToken } from '@/lib/auth/session-member';
import { parseKnowledgeQuery } from '@/lib/knowledge/query';

export const metadata: Metadata = { title: '지식 관리' };

/** 상담 지식 목록(#473). 조건은 주소가 정본이다 — 허용 값만 읽고 나머지는 "전체" 다 */
export default async function KnowledgePage({ searchParams }: PageProps<'/support/knowledge'>) {
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  // 지식 초안(CS_MANAGE)과 승인·게시(SETTINGS_MANAGE)는 서버에서 권한이 다르다.
  const guideAccess =
    role === 'ADMIN' || role === 'OWNER' ? 'publish' : role === 'MANAGER' ? 'draft' : 'read';
  return (
    <KnowledgeList query={parseKnowledgeQuery(await searchParams)} guideAccess={guideAccess} />
  );
}
