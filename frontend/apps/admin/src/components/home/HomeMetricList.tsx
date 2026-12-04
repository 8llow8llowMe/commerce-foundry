import Link from 'next/link';
import { RefreshButton } from '@/components/product/RefreshButton';
import { formatAdminMoney } from '@/lib/admin-money';
import { loginHref } from '@/lib/auth/return-path';
import {
  formatKstDateTime,
  reportPeriodText,
  type HomeMetric,
  type MetricState,
} from '@/lib/home/metrics';

const formatCount = new Intl.NumberFormat('ko-KR');

const REPORT_PERIOD: Record<HomeMetric['id'], string> = {
  todayOrders: '',
  visits: '',
  dailySales: '일간',
  weeklySales: '주간',
};

type StatusKind = Exclude<MetricState['kind'], 'orders' | 'visits' | 'sales'>;

function statusText(id: HomeMetric['id'], kind: StatusKind): string {
  switch (kind) {
    case 'forbidden':
      return '조회 권한이 없습니다.';
    case 'unauthorized':
      return '로그인이 만료되었습니다. 다시 로그인해 주세요.';
    case 'error':
      return '불러오지 못했습니다. 아래 버튼으로 다시 불러와 주세요.';
    case 'noVisits':
      return '오늘 기록된 방문이 아직 없습니다. 방문 수집이 꺼져 있어도 이렇게 보입니다.';
    case 'noReport':
      return `저장된 ${REPORT_PERIOD[id]} 리포트가 없습니다. 매출 리포트 화면에서 만들 수 있습니다.`;
    case 'unreadableReport':
      return '리포트 내용을 이 화면에서 읽을 수 없습니다. 상세 화면에서 확인해 주세요.';
  }
}

const numberText = 'text-lg font-semibold tabular-nums sm:text-right';
const statusClass = 'text-sm text-muted-fg sm:col-span-2';

function Value({ metric }: { metric: HomeMetric }) {
  const { state } = metric;
  switch (state.kind) {
    case 'orders':
      return <dd className={numberText}>{`${formatCount.format(state.count)}건`}</dd>;
    case 'visits':
      return <dd className={numberText}>{`${formatCount.format(state.visits)}회`}</dd>;
    case 'sales':
      return state.amounts.length > 0 ? (
        <dd className={numberText}>
          <ul className="flex flex-col">
            {state.amounts.map((money) => (
              <li key={money.currency}>{formatAdminMoney(money)}</li>
            ))}
          </ul>
        </dd>
      ) : (
        <dd className={statusClass}>이 기간 리포트에 기록된 매출이 없습니다.</dd>
      );
    default:
      return <dd className={statusClass}>{statusText(metric.id, state.kind)}</dd>;
  }
}

function basisText({ basis, state }: HomeMetric): string {
  switch (state.kind) {
    case 'visits':
      return `${basis} 페이지 조회는 ${formatCount.format(state.pageViews)}회입니다.`;
    case 'sales':
    case 'unreadableReport':
      return `${basis} · ${reportPeriodText(state.report)} · ${formatKstDateTime(state.report.generatedAt)} 생성`;
    default:
      return basis;
  }
}

function MetricRow({ metric }: { metric: HomeMetric }) {
  const { label, href, linkLabel, state } = metric;
  const denied = state.kind === 'forbidden' || state.kind === 'unauthorized';
  const numeric =
    state.kind === 'orders' ||
    state.kind === 'visits' ||
    (state.kind === 'sales' && state.amounts.length > 0);
  return (
    <div className="flex flex-col gap-1 px-4 py-3 sm:grid sm:grid-cols-[8rem_11rem_minmax(0,1fr)] sm:items-baseline sm:gap-x-4">
      <dt className="text-sm font-medium">{label}</dt>
      <Value metric={metric} />
      {(!denied || href) && (
        <dd
          className={`flex min-w-0 flex-col items-start text-xs text-muted-fg ${numeric ? '' : 'sm:col-span-2 sm:col-start-2'}`}
        >
          {!denied && <span>{basisText(metric)}</span>}
          {href && (
            <Link
              href={href}
              prefetch={false}
              aria-label={`${label} ${linkLabel}`}
              className="inline-flex min-h-10 items-center text-sm text-fg underline underline-offset-4"
            >
              {linkLabel}
            </Link>
          )}
        </dd>
      )}
    </div>
  );
}

export function HomeMetricList({ metrics }: { metrics: readonly HomeMetric[] }) {
  const needsSignIn = metrics.some(({ state }) => state.kind === 'unauthorized');
  const needsRetry = metrics.some(({ state }) => state.kind === 'error');
  return (
    <div className="flex flex-col gap-3">
      <dl className="divide-y divide-border rounded-md border border-border bg-bg">
        {metrics.map((metric) => (
          <MetricRow key={metric.id} metric={metric} />
        ))}
      </dl>
      {(needsRetry || needsSignIn) && (
        <div className="flex flex-wrap items-center gap-3">
          {needsRetry && <RefreshButton>핵심 지표 다시 불러오기</RefreshButton>}
          {needsSignIn && (
            <Link
              href={loginHref('/')}
              prefetch={false}
              className="inline-flex min-h-10 items-center text-sm text-fg underline underline-offset-4"
            >
              다시 로그인
            </Link>
          )}
        </div>
      )}
    </div>
  );
}
