import { checkGateway } from '@cf/api-client/server';
import { brand } from '@cf/brand';
import { Suspense } from 'react';
import { HomeAlerts } from '@/components/home/HomeAlerts';
import { HomeMetrics } from '@/components/home/HomeMetrics';
import {
  HomeAssistantQuestionRecovery,
  HomeOperationsAssistant,
} from '@/components/home/HomeOperationsAssistant';
import { HomeTasks } from '@/components/home/HomeTasks';
import { StartChecklist } from '@/components/onboarding/StartChecklist';
import { gatewayUrl } from '@/lib/env';

export const dynamic = 'force-dynamic';

export default async function AdminHomePage() {
  const gateway = await checkGateway(gatewayUrl);

  return (
    <div className="flex max-w-3xl flex-col gap-6">
      <h1 className="text-xl font-semibold">{brand.name} 어드민</h1>
      <StartChecklist />
      <section aria-labelledby="home-tasks-title" className="flex flex-col gap-3">
        <div>
          <h2 id="home-tasks-title" className="text-lg font-semibold">
            오늘 할 일
          </h2>
          <p className="mt-1 text-sm text-muted-fg">
            현재 처리 상태를 기준으로 남은 업무를 보여 줍니다.
          </p>
        </div>
        <Suspense
          fallback={
            <p role="status" className="text-sm text-muted-fg">
              업무 건수를 불러오는 중입니다.
            </p>
          }
        >
          <HomeTasks />
        </Suspense>
      </section>
      <section aria-labelledby="home-metrics-title" className="flex flex-col gap-3">
        <div>
          <h2 id="home-metrics-title" className="text-lg font-semibold">
            핵심 지표
          </h2>
          <p className="mt-1 text-sm text-muted-fg">
            주문과 방문은 오늘과 이번 주의 집계입니다. 매출은 종료된 기간의 저장 리포트를 보여
            줍니다.
          </p>
        </div>
        <Suspense
          fallback={
            <p role="status" className="text-sm text-muted-fg">
              핵심 지표를 불러오는 중입니다.
            </p>
          }
        >
          <HomeMetrics />
        </Suspense>
      </section>
      <section aria-labelledby="home-assistant-title" className="flex flex-col gap-3">
        <h2 id="home-assistant-title" className="text-lg font-semibold">
          AI 운영 비서
        </h2>
        <section
          aria-labelledby="home-assistant-intake-title"
          className="rounded-md border border-border bg-bg p-4 text-sm"
        >
          <h3 id="home-assistant-intake-title" className="font-medium">
            새 질문 접수
          </h3>
          <p className="mt-1 text-muted-fg">현재 새 질문을 입력하거나 제출할 수 없습니다.</p>
        </section>
        <Suspense>
          <HomeAssistantQuestionRecovery />
        </Suspense>
        <section
          aria-labelledby="home-assistant-report-title"
          className="flex flex-col items-start gap-2 rounded-md border border-border bg-bg p-4 text-sm"
        >
          <h3 id="home-assistant-report-title" className="font-medium">
            최근 완료 일자의 정기 매출 리포트
          </h3>
          <HomeOperationsAssistant />
        </section>
      </section>
      <section aria-labelledby="home-alerts-title" className="flex flex-col gap-3">
        <h2 id="home-alerts-title" className="text-lg font-semibold">
          최근 알림
        </h2>
        <Suspense
          fallback={
            <p role="status" className="text-sm text-muted-fg">
              최근 알림을 불러오는 중입니다.
            </p>
          }
        >
          <HomeAlerts />
        </Suspense>
      </section>
      <p className="text-sm">
        게이트웨이:{' '}
        <span className={gateway === 'UP' ? 'font-medium text-primary' : 'font-medium text-danger'}>
          {gateway}
        </span>
      </p>
    </div>
  );
}
