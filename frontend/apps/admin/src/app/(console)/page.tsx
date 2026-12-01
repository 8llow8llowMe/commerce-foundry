import { checkGateway } from '@cf/api-client/server';
import { brand } from '@cf/brand';
import { Suspense } from 'react';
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
      <p className="text-sm">
        게이트웨이:{' '}
        <span className={gateway === 'UP' ? 'font-medium text-primary' : 'font-medium text-danger'}>
          {gateway}
        </span>
      </p>
    </div>
  );
}
