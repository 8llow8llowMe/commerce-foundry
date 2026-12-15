import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { JobDetailView } from '@/components/job/JobDetailView';
import { authCookies } from '@/lib/auth-cookies';
import { canAccessPath, permissionsOf } from '@/lib/auth/permissions';
import { operatorRoleOfToken } from '@/lib/auth/session-member';
import { getPreflightAccess } from '@/lib/cafe24-preflight/actor';
import { CONTRIBUTION_MARGINS_HREF } from '@/lib/contribution-margin/query';

export const metadata: Metadata = { title: '백그라운드 작업' };

/**
 * 작업 상세(#272). 기능 API 가 `202 + jobId` 로 답하면 이 화면으로 와서 진행 상황을 본다.
 * `key` — 다른 작업으로 옮겨 가면 주기 갱신 · 취소 상태를 새로 시작한다.
 * 공헌이익 리포트 링크는 그 화면에 들어갈 수 있는 역할에만 보인다. 역할은 서버에서 access 쿠키의 `role` claim 만 읽는다(#237) —
 * 역할을 모르면 막지 않고 서버 403 안내에 맡긴다(`canAccessPath`).
 */
export default async function JobPage({ params }: PageProps<'/jobs/[jobId]'>) {
  const { jobId } = await params;
  const { reader, registrar } = await getPreflightAccess();
  const role = operatorRoleOfToken((await cookies()).get(authCookies.accessName)?.value);
  return (
    <JobDetailView
      key={jobId}
      jobId={jobId}
      preflightReader={reader}
      canRegister={Boolean(registrar)}
      canViewContributionMargin={canAccessPath(
        permissionsOf(role),
        CONTRIBUTION_MARGINS_HREF,
        role,
      )}
    />
  );
}
