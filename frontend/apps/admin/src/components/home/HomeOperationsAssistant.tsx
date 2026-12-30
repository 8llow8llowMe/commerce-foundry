import Link from 'next/link';
import { cookies } from 'next/headers';
import { authCookies } from '@/lib/auth-cookies';
import { assistantQuestionOperator } from '@/lib/assistant/question-intake';
import { canAccessPath, permissionsOf } from '@/lib/auth/permissions';
import { loginHref } from '@/lib/auth/return-path';
import { memberIdOfToken, operatorRoleOfToken } from '@/lib/auth/session-member';
import {
  DAILY_REPORT_STATUS,
  loadAssistantEvidence,
  type AssistantEvidence,
} from '@/lib/home/assistant-evidence';
import { SALES_REPORTS_HREF } from '@/lib/sales-report/query';
import { serverFetch } from '@/lib/server-api';
import { HomeAssistantQuestionIntake } from './HomeAssistantQuestionIntake';
import { HomeAssistantQuestionLookup } from './HomeAssistantQuestionLookup';
import { HomeSalesInquiry } from './HomeSalesInquiry';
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

/** 작업자 ID는 BFF 세션 가드가 제출 시점의 쿠키와 대조한다(다른 탭에서 계정이 바뀐 뒤 제출 차단). */
export async function HomeAssistantQuestionEntry() {
  const store = await cookies();
  const token = store.get(authCookies.accessName)?.value;
  const role = operatorRoleOfToken(token);
  if (role !== null && !permissionsOf(role)?.includes('REPORT_READ')) {
    return <p className="mt-1 text-muted-fg">질문하려면 매출 리포트 조회 권한이 필요합니다.</p>;
  }
  const operatorId = assistantQuestionOperator(role, memberIdOfToken(token));
  if (operatorId === null) {
    // 역할이나 회원 ID를 읽지 못했다. 세션이 끝났거나 바뀐 것으로 보고 다시 로그인을 안내한다.
    return (
      <div className="mt-1 flex flex-col items-start gap-1">
        <p className="text-muted-fg">운영 비서에게 질문하려면 다시 로그인해 주세요.</p>
        <Link href={loginHref('/')} prefetch={false} className={linkClass}>
          다시 로그인
        </Link>
      </div>
    );
  }
  return (
    <HomeAssistantQuestionIntake
      operatorId={operatorId}
      canOpenReports={canAccessPath(permissionsOf(role), SALES_REPORTS_HREF, role)}
    />
  );
}

/** 역할과 회원 ID가 확인된 경우에만 구역을 둔다. 권한 · 로그인 안내는 위의 정해진 질문 접수가 이미 한다. */
export async function HomeSalesInquirySection() {
  const store = await cookies();
  const token = store.get(authCookies.accessName)?.value;
  const operatorId = assistantQuestionOperator(operatorRoleOfToken(token), memberIdOfToken(token));
  if (operatorId === null) return null;
  return (
    <section
      aria-labelledby="home-sales-inquiry-title"
      className="rounded-md border border-border bg-bg p-4 text-sm"
    >
      <h3 id="home-sales-inquiry-title" className="font-medium">
        매출을 문장으로 묻기
      </h3>
      {/* 새로고침 없이 계정이 바뀌면 앞 계정의 문장과 보관한 시도를 버린다. */}
      <HomeSalesInquiry key={operatorId} operatorId={operatorId} />
    </section>
  );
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
