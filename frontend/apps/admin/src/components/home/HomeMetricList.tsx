import Link from 'next/link';
import { RefreshButton } from '@/components/product/RefreshButton';
import { formatAdminMoney } from '@/lib/admin-money';
import { loginHref } from '@/lib/auth/return-path';
import {
  dateRangeText,
  formatKstDateTime,
  type HomeMetric,
  type MetricState,
} from '@/lib/home/metrics';

const formatCount = new Intl.NumberFormat('ko-KR');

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
      return '이 기간에 기록된 페이지 조회가 없습니다. 수집 상태는 확인할 수 없습니다.';
    case 'noReport':
      return `저장된 ${id === 'dailySales' ? '일간' : '주간'} 리포트가 없습니다. 매출 리포트 화면에서 만들 수 있습니다.`;
    case 'unreadableReport':
      return '리포트 내용을 이 화면에서 읽을 수 없습니다. 상세 화면에서 확인해 주세요.';
  }
}

const numberText = 'text-lg font-semibold tabular-nums sm:text-right';
const statusClass = 'text-sm text-muted-fg sm:col-span-2';

function hasNumericValue(state: MetricState): boolean {
  return (
    state.kind === 'orders' ||
    state.kind === 'visits' ||
    (state.kind === 'sales' && state.currencies.some(({ amount }) => amount !== null))
  );
}

function Value({ metric }: { metric: HomeMetric }) {
  const { state } = metric;
  switch (state.kind) {
    case 'orders':
      return <dd className={numberText}>{`${formatCount.format(state.count)}건`}</dd>;
    case 'visits':
      return <dd className={numberText}>{`${formatCount.format(state.visits)}회`}</dd>;
    case 'sales':
      return hasNumericValue(state) ? (
        <dd className={numberText}>
          <ul className="flex flex-col">
            {state.currencies.map(({ currency, amount }) =>
              amount === null ? null : (
                <li key={currency}>{formatAdminMoney({ currency, amount })}</li>
              ),
            )}
          </ul>
        </dd>
      ) : (
        <dd className={statusClass}>저장 리포트에서 확인할 수 있는 순매출 기록이 없습니다.</dd>
      );
    default:
      return <dd className={statusClass}>{statusText(metric.id, state.kind)}</dd>;
  }
}

function ReportDates({
  state,
}: {
  state: Extract<MetricState, { kind: 'sales' | 'unreadableReport' }>;
}) {
  const { startDate, endDate, generatedAt, zone } = state.report;
  const calendar = zone === 'Asia/Seoul' ? '한국 시간' : (zone ?? '매장 시간대');
  return (
    <>
      <span>
        저장 리포트 기간 ({calendar}) · {dateRangeText(startDate, endDate)}
      </span>
      {state.kind === 'sales' && (
        <>
          {state.missingDates.length > 0 &&
            (state.currencies.length === 0 ||
              state.currencies.some(({ missingDates }) => missingDates === null)) && (
              <span>리포트에 기록이 없는 날짜 · {state.missingDates.join(', ')}</span>
            )}
          {state.currencies.length > 0 && (
            <ul>
              {state.currencies.map(({ currency, amount, lastRecordedDate, missingDates }) => (
                <li key={currency}>
                  {currency}{' '}
                  {amount === null
                    ? '이 기간에 일별 순매출 기록 없음'
                    : `일별 순매출 마지막 기록일 · ${lastRecordedDate ?? '확인 불가'}`}
                  {lastRecordedDate !== null && missingDates && missingDates.length > 0 && (
                    <div>일별 순매출 기록이 없는 날짜 · {missingDates.join(', ')}</div>
                  )}
                </li>
              ))}
            </ul>
          )}
        </>
      )}
      <span>
        리포트 생성 시각 (한국 시간) ·{' '}
        <time dateTime={generatedAt}>{formatKstDateTime(generatedAt)}</time>
      </span>
    </>
  );
}

function MetricBasis({ metric }: { metric: HomeMetric }) {
  const { basis, state } = metric;
  return (
    <>
      {'currentPeriod' in metric && (
        <span>
          {metric.id === 'dailySales' ? '오늘 (한국 시간)' : '이번 주 (한국 시간, 월요일~오늘)'} ·{' '}
          {dateRangeText(metric.currentPeriod.from, metric.currentPeriod.to)} · 진행 중
        </span>
      )}
      <span>
        {basis}
        {state.kind === 'visits' &&
          ` 페이지 조회는 ${formatCount.format(state.pageViews)}회입니다.`}
      </span>
      {(state.kind === 'sales' || state.kind === 'unreadableReport') && (
        <ReportDates state={state} />
      )}
    </>
  );
}

function MetricRow({ metric }: { metric: HomeMetric }) {
  const { label, href, linkLabel, state } = metric;
  const denied = state.kind === 'forbidden' || state.kind === 'unauthorized';
  const numeric = hasNumericValue(state);
  return (
    <div className="flex flex-col gap-1 px-4 py-3 sm:grid sm:grid-cols-[8rem_11rem_minmax(0,1fr)] sm:items-baseline sm:gap-x-4">
      <dt className="text-sm font-medium">{label}</dt>
      <Value metric={metric} />
      {(!denied || href) && (
        <dd
          className={`flex min-w-0 flex-col items-start text-xs text-muted-fg ${numeric ? '' : 'sm:col-span-2 sm:col-start-2'}`}
        >
          {!denied && <MetricBasis metric={metric} />}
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
