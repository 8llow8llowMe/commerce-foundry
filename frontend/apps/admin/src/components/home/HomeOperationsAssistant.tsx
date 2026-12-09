import Link from 'next/link';
import { cookies } from 'next/headers';
import { RefreshButton } from '@/components/product/RefreshButton';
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

const linkClass = 'inline-flex min-h-10 items-center text-sm text-fg underline underline-offset-4';

function ReportEvidence({ evidence }: { evidence: AssistantEvidence }) {
  switch (evidence.kind) {
    case 'forbidden':
      return <p className="text-muted-fg">매출 리포트 조회 권한이 없습니다.</p>;
    case 'unauthorized':
      return (
        <>
          <p className="text-muted-fg">매출 리포트를 보려면 다시 로그인해 주세요.</p>
          <Link href={loginHref('/')} prefetch={false} className={linkClass}>
            다시 로그인
          </Link>
        </>
      );
    case 'error':
      return <p className="text-muted-fg">정기 매출 리포트 상태를 불러오지 못했습니다.</p>;
    case 'observed':
      return (
        <>
          <p>
            <time dateTime={evidence.date}>{evidence.date}</time>
            <span className="ml-1 text-muted-fg">(매장 시간대)</span>
          </p>
          <p>{DAILY_REPORT_STATUS[evidence.status]}</p>
          {evidence.href && (
            <Link href={evidence.href} prefetch={false} className={linkClass}>
              저장된 리포트 보기
            </Link>
          )}
        </>
      );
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

export async function HomeOperationsAssistant() {
  const role = await readOperatorRole();
  const evidence = await loadAssistantEvidence(role, serverFetch);

  return (
    <div className="flex flex-col items-start gap-2 rounded-md border border-border bg-bg p-4 text-sm">
      <h3 className="font-medium">최근 완료 일자의 정기 매출 리포트</h3>
      <div role="status" className="flex flex-col items-start gap-1">
        <ReportEvidence evidence={evidence} />
      </div>
      {(evidence.kind === 'observed' || evidence.kind === 'error') && (
        <RefreshButton>리포트 상태 다시 불러오기</RefreshButton>
      )}
    </div>
  );
}
