import Link from 'next/link';
import { cookies } from 'next/headers';
import { authCookies } from '@/lib/auth-cookies';
import { permissionsOf } from '@/lib/auth/permissions';
import { loginHref } from '@/lib/auth/return-path';
import { operatorRoleOfToken } from '@/lib/auth/session-member';
import {
  DAILY_REPORT_STATUS,
  loadAssistantEvidence,
  type AssistantEvidence,
} from '@/lib/home/assistant-evidence';
import { serverFetch } from '@/lib/server-api';
import { HomeAssistantQuestionLookup } from './HomeAssistantQuestionLookup';
import { HomeAssistantReportStatus, type ReportStatusView } from './HomeAssistantReportStatus';

const linkClass = 'inline-flex min-h-10 items-center text-sm text-fg underline underline-offset-4';

function reportStatusView(evidence: AssistantEvidence): ReportStatusView {
  switch (evidence.kind) {
    case 'forbidden':
      return { message: '매출 리포트 조회 권한이 없습니다.' };
    case 'unauthorized':
      return {
        message: '매출 리포트를 보려면 다시 로그인해 주세요.',
        details: (
          <Link href={loginHref('/')} prefetch={false} className={linkClass}>
            다시 로그인
          </Link>
        ),
      };
    case 'error':
      return { message: '정기 매출 리포트 상태를 불러오지 못했습니다.', canRefresh: true };
    case 'observed':
      return {
        message: DAILY_REPORT_STATUS[evidence.status],
        canRefresh: true,
        details: (
          <>
            <p>
              <time dateTime={evidence.date}>{evidence.date}</time>
              <span className="ml-1 text-muted-fg">(매장 시간대)</span>
            </p>
            {evidence.href && (
              <Link href={evidence.href} prefetch={false} className={linkClass}>
                저장된 리포트 보기
              </Link>
            )}
          </>
        ),
      };
  }
}

async function readOperatorRole() {
  const store = await cookies();
  return operatorRoleOfToken(store.get(authCookies.accessName)?.value);
}

export async function HomeAssistantQuestionRecovery() {
  const role = await readOperatorRole();
  return permissionsOf(role)?.includes('REPORT_READ') ? <HomeAssistantQuestionLookup /> : null;
}

export function HomeOperationsAssistant() {
  const report = readOperatorRole()
    .then((role) => loadAssistantEvidence(role, serverFetch))
    .then(reportStatusView);
  return <HomeAssistantReportStatus report={report} />;
}
