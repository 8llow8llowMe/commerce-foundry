import Link from 'next/link';
import { cookies } from 'next/headers';
import { Suspense } from 'react';
import { RefreshButton } from '@/components/product/RefreshButton';
import { authCookies } from '@/lib/auth-cookies';
import { loginHref } from '@/lib/auth/return-path';
import { operatorRoleOfToken } from '@/lib/auth/session-member';
import { startHomeMetrics, type HomeMetricRequest } from '@/lib/home/metrics';
import { serverFetch } from '@/lib/server-api';
import { HomeMetricList, HomeMetricLoadingRow, HomeMetricRow } from './HomeMetricList';

export async function HomeMetrics() {
  const store = await cookies();
  const role = operatorRoleOfToken(store.get(authCookies.accessName)?.value);
  const requests = startHomeMetrics(role, serverFetch);
  return (
    <div className="flex flex-col gap-3">
      <HomeMetricList>
        {requests.map(({ id, label, result }) => (
          <Suspense key={id} fallback={<HomeMetricLoadingRow label={label} />}>
            <ResolvedRow result={result} />
          </Suspense>
        ))}
      </HomeMetricList>
      <div className="flex flex-wrap items-center gap-3 empty:hidden">
        <Suspense fallback={null}>
          <MetricRetry requests={requests} />
        </Suspense>
        <Suspense fallback={null}>
          <MetricSignIn requests={requests} />
        </Suspense>
      </div>
    </div>
  );
}

async function ResolvedRow({ result }: Pick<HomeMetricRequest, 'result'>) {
  return <HomeMetricRow metric={await result} />;
}

// 첫 실패에 공통 동작을 표시하고, 실패가 없을 때는 모든 조회가 끝나면 숨긴다.
function hasMetricState(requests: HomeMetricRequest[], kind: 'error' | 'unauthorized') {
  return new Promise<boolean>((resolve, reject) => {
    let remaining = requests.length;
    if (remaining === 0) resolve(false);
    for (const { result } of requests) {
      void result.then(({ state }) => {
        remaining -= 1;
        if (state.kind === kind) resolve(true);
        else if (remaining === 0) resolve(false);
      }, reject);
    }
  });
}

async function MetricRetry({ requests }: { requests: HomeMetricRequest[] }) {
  if (!(await hasMetricState(requests, 'error'))) return null;
  return <RefreshButton>핵심 지표 다시 불러오기</RefreshButton>;
}

async function MetricSignIn({ requests }: { requests: HomeMetricRequest[] }) {
  if (!(await hasMetricState(requests, 'unauthorized'))) return null;
  return (
    <Link
      href={loginHref('/')}
      prefetch={false}
      className="inline-flex min-h-10 items-center text-sm text-fg underline underline-offset-4"
    >
      다시 로그인
    </Link>
  );
}
