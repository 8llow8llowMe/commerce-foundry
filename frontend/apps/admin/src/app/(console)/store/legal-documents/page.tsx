import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { LegalDocumentScreen } from '@/components/legal/LegalDocumentScreen';
import { authCookies } from '@/lib/auth-cookies';
import { memberIdOfToken, operatorRoleOfToken } from '@/lib/auth/session-member';
import { legalDraftGenerationEnabled } from '@/lib/env';
import { parseLegalQuery } from '@/lib/legal/query';

export const metadata: Metadata = { title: '약관 · 개인정보처리방침' };

/**
 * 쇼핑몰 설정 > 약관 · 개인정보처리방침(#570). 편집할 문서(유형 · 언어)는 주소가 정본이다.
 * 문서를 바꾸면 화면 상태(입력 · 확인 단계)를 버리고 새로 읽는다.
 */
export default async function LegalDocumentsPage({
  searchParams,
}: PageProps<'/store/legal-documents'>) {
  const query = parseLegalQuery(await searchParams);
  const key = query.type + '-' + query.locale;
  if (!legalDraftGenerationEnabled) return <LegalDocumentScreen key={key} query={query} />;

  const token = (await cookies()).get(authCookies.accessName)?.value;
  const role = operatorRoleOfToken(token);
  const operatorId = memberIdOfToken(token);
  return (
    <LegalDocumentScreen
      key={key + '-' + (operatorId ?? 'unknown')}
      query={query}
      generationOperatorId={
        operatorId !== null && (role === 'ADMIN' || role === 'OWNER') ? operatorId : undefined
      }
    />
  );
}
