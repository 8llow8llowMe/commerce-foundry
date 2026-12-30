import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { FindingList } from '@/components/assistant/findings/FindingList';
import { authCookies } from '@/lib/auth-cookies';
import { parseFindingQuery } from '@/lib/assistant/findings/query';
import { assistantQuestionOperator } from '@/lib/assistant/question-intake';
import { permissionsOf } from '@/lib/auth/permissions';
import { memberIdOfToken, operatorRoleOfToken } from '@/lib/auth/session-member';

export const metadata: Metadata = { title: '탐지 결과' };

/**
 * 운영 비서 탐지 결과 목록(#224). 조건은 주소가 정본이다 — 허용 값만 읽고 나머지는 기본값(확인 필요 · 전체)이다.
 * 원천 링크를 거를 역할은 서버에서 access 쿠키의 `role` claim 만 읽어 넘긴다(#237). 역할을 모르면 거르지 않는다.
 * AI 설명은 `REPORT_READ` 역할과 회원 ID를 확인했을 때만 둔다 — 접수할 때 BFF 가 그 ID를 지금 쿠키와 대조한다.
 */
export default async function AssistantFindingsPage({
  searchParams,
}: PageProps<'/assistant/findings'>) {
  const store = await cookies();
  const token = store.get(authCookies.accessName)?.value;
  const role = operatorRoleOfToken(token);
  return (
    <FindingList
      query={parseFindingQuery(await searchParams)}
      permissions={permissionsOf(role)}
      role={role}
      explanationOperatorId={assistantQuestionOperator(role, memberIdOfToken(token))}
    />
  );
}
