import type { Currency } from '@cf/api-client';
import { normalizeSummary } from '@/lib/analytics/breakdowns';
import {
  addDays,
  ANALYTICS_HREF,
  analyticsHref,
  seoulToday,
  type Period,
} from '@/lib/analytics/period';
import { accessDeniedOf } from '@/lib/api-errors';
import { canAccessPath, permissionsOf, type OperatorRole } from '@/lib/auth/permissions';
import { ordersApiPath, ordersHref, type OrderQuery } from '@/lib/order/query';
import {
  reportApiPath,
  reportHref,
  reportsApiPath,
  reportsHref,
  SALES_REPORTS_HREF,
  type PeriodType,
} from '@/lib/sales-report/query';
import {
  isReportDetail,
  isReportsPage,
  readReportContent,
  type ReportContent,
} from '@/lib/sales-report/report';
import {
  homeRequestInit,
  pageSizePath,
  sizeOnePath,
  totalElementsOf,
  type HomeLoad,
} from './request';

/**
 * 홈 핵심 지표(#225). 주문과 방문은 해당 기간의 현재 집계, 매출은 **저장된** 일간 · 주간 리포트의 값이다.
 * 금액은 서버가 리포트에 적은 통화별 순매출을 그대로 옮긴다 — 통화를 더하거나 바꾸지 않는다.
 */

export type ReportMeta = {
  reportId: string;
  startDate: string;
  endDate: string;
  generatedAt: string;
  zone: string | null;
};

type SalesCurrency = {
  currency: Currency;
  amount: number | null;
  lastRecordedDate: string | null;
  /** null이면 통화별 날짜를 확인할 수 없다. */
  missingDates: string[] | null;
};

export type MetricState =
  | { kind: 'orders'; count: number }
  | { kind: 'visits'; visits: number; pageViews: number }
  | { kind: 'sales'; report: ReportMeta; currencies: SalesCurrency[]; missingDates: string[] }
  /** 리포트는 있지만 저장 당시 형식을 읽을 수 없다 — 상세 화면으로 보낸다 */
  | { kind: 'unreadableReport'; report: ReportMeta }
  /** 조회한 기간에 기록된 화면 조회가 없다. 수집 설정은 응답에서 알 수 없다. */
  | { kind: 'noVisits' }
  /** 그 주기로 저장된 리포트가 없다 */
  | { kind: 'noReport' }
  | { kind: 'forbidden' | 'unauthorized' | 'error' };

export type HomeMetric = {
  label: string;
  /** 숫자가 무엇을 센 값인지 */
  basis: string;
  href: string | null;
  linkLabel: string;
  state: MetricState;
} & (
  | { id: 'todayOrders' | 'weeklyOrders' | 'visits' | 'weeklyVisits' }
  | { id: 'dailySales' | 'weeklySales'; currentPeriod: Period }
);

export type HomeMetricRequest = Pick<HomeMetric, 'id' | 'label'> & { result: Promise<HomeMetric> };

export const TODAY_BASIS =
  '오늘 0시(한국 시간)부터 지금까지 들어온 주문, 주문 상태와 관계없이 셉니다.';
export const WEEKLY_ORDER_BASIS =
  '이번 주 월요일 0시(한국 시간)부터 지금까지 들어온 모든 상태의 주문을 셉니다.';
export const VISIT_BASIS =
  '오늘 0시(한국 시간)부터, 탭을 연 뒤 처음 본 화면 수입니다. 고유 방문자 수가 아닙니다.';
export const WEEKLY_VISIT_BASIS =
  '이번 주 월요일 0시(한국 시간)부터 오늘까지, 탭을 연 뒤 처음 본 화면 수입니다.';

const SALES = {
  DAILY: {
    id: 'dailySales',
    latestLabel: '어제 매출',
    olderLabel: '최근 일간 매출',
    basis: '저장된 일간 리포트의 순매출',
  },
  WEEKLY: {
    id: 'weeklySales',
    latestLabel: '지난주 매출',
    olderLabel: '최근 주간 매출',
    basis: '저장된 주간 리포트의 순매출',
  },
} as const;

type SalesPeriod = keyof typeof SALES & PeriodType;

function deniedOrError(cause: unknown): MetricState {
  return { kind: accessDeniedOf(cause) ?? 'error' };
}

async function loadOrderCount(query: OrderQuery, load: HomeLoad): Promise<MetricState> {
  try {
    const count = totalElementsOf(await load(sizeOnePath(ordersApiPath(query)), homeRequestInit()));
    return count === null ? { kind: 'error' } : { kind: 'orders', count };
  } catch (cause) {
    return deniedOrError(cause);
  }
}

async function loadVisits(period: Period, load: HomeLoad): Promise<MetricState> {
  const params = new URLSearchParams(period);
  try {
    const summary = normalizeSummary(
      await load(`/api/v1/admin/analytics/summary?${params}`, homeRequestInit()),
    );
    if (summary === null || summary.visits > summary.pageViews) return { kind: 'error' };
    if (summary.pageViews === 0) return { kind: 'noVisits' };
    return { kind: 'visits', visits: summary.visits, pageViews: summary.pageViews };
  } catch (cause) {
    return deniedOrError(cause);
  }
}

/** 기간이 가장 늦은 리포트를 고를 때 읽는 목록 줄 수 */
export const SALES_CANDIDATE_SIZE = 10;

function salesCurrencies(content: ReportContent): SalesCurrency[] {
  const { definitionVersion, startDate, endDate, dailyNetSalesDates, missingDates } = content;
  return content.currencies.map(({ currency, totals, shippingScopes, dailyNetSales }) => {
    if (dailyNetSales !== null && dailyNetSalesDates !== null) {
      const recorded = new Set(dailyNetSales.map(({ date }) => date));
      const lastRecordedDate = dailyNetSales.at(-1)?.date ?? null;
      return {
        currency,
        amount: lastRecordedDate === null ? null : totals.netAmount,
        lastRecordedDate,
        missingDates: dailyNetSalesDates.filter((date) => !recorded.has(date)),
      };
    }

    // 배송 범위 합계는 직전 기간이나 결제수단 행과 달리 이번 기간의 일별 요약에서만 온다.
    const hasSummary = shippingScopes.length > 0;
    const singleDay =
      definitionVersion === 'v1' &&
      content.periodType === 'DAILY' &&
      startDate === endDate &&
      hasSummary &&
      !missingDates.includes(startDate);
    return {
      currency,
      amount: hasSummary ? totals.netAmount : null,
      lastRecordedDate: singleDay ? startDate : null,
      missingDates: singleDay ? [] : null,
    };
  });
}

/**
 * 그 주기의 목록(서버 정렬: 만든 순서 최신순) 앞 {@link SALES_CANDIDATE_SIZE}줄에서 끝 날짜가 가장 늦은 리포트를 상세로 읽는다.
 * 지난 기간을 다시 만들면 그 리포트가 첫 줄이 되므로 첫 줄만 쓰지 않는다. 끝 날짜가 같으면 앞 줄(나중에 만든 것)이다.
 * 앞 줄 수보다 많이 다시 만들었으면 최신 기간을 놓칠 수 있다 — 그때 라벨은 "최근" 이 된다.
 */
async function loadSales(periodType: SalesPeriod, load: HomeLoad): Promise<MetricState> {
  try {
    const page = await load(
      pageSizePath(reportsApiPath({ periodType, page: 0 }), SALES_CANDIDATE_SIZE),
      homeRequestInit(),
    );
    if (!isReportsPage(page)) return { kind: 'error' };
    // 날짜는 검증된 YYYY-MM-DD 문자열이라 사전 순서가 날짜 순서다
    const latest = page.contents.reduce<(typeof page.contents)[number] | undefined>(
      (best, item) => (best === undefined || item.endDate > best.endDate ? item : best),
      undefined,
    );
    if (latest === undefined) return { kind: 'noReport' };
    if (latest.periodType.code !== periodType) return { kind: 'error' };

    const detail = await load(reportApiPath(latest.reportId), homeRequestInit());
    if (
      !isReportDetail(detail) ||
      detail.reportId !== latest.reportId ||
      detail.periodType.code !== latest.periodType.code ||
      detail.startDate !== latest.startDate ||
      detail.endDate !== latest.endDate
    )
      return { kind: 'error' };
    const content = readReportContent(detail);
    const report: ReportMeta = {
      reportId: detail.reportId,
      startDate: detail.startDate,
      endDate: detail.endDate,
      generatedAt: detail.generatedAt,
      zone: content?.zone ?? null,
    };
    if (content === null) return { kind: 'unreadableReport', report };
    return {
      kind: 'sales',
      report,
      currencies: salesCurrencies(content),
      missingDates: [...new Set(content.missingDates)]
        .filter((date) => date >= report.startDate && date <= report.endDate)
        .sort(),
    };
  } catch (cause) {
    return deniedOrError(cause);
  }
}

/** 저장된 기간이 한국 달력의 직전 기간과 일치할 때 "어제" · "지난주"로 부른다. */
function salesLabel(periodType: SalesPeriod, state: MetricState, currentPeriod: Period): string {
  const { latestLabel, olderLabel } = SALES[periodType];
  if (state.kind !== 'sales' && state.kind !== 'unreadableReport') return olderLabel;
  const { startDate, endDate, zone } = state.report;
  if (zone !== 'Asia/Seoul') return olderLabel;
  const previousEnd = addDays(currentPeriod.from, -1);
  const previousStart = periodType === 'DAILY' ? previousEnd : addDays(currentPeriod.from, -7);
  return startDate === previousStart && endDate === previousEnd ? latestLabel : olderLabel;
}

function salesMetric(
  periodType: SalesPeriod,
  state: MetricState,
  currentPeriod: Period,
): HomeMetric {
  const { id, basis } = SALES[periodType];
  const base = { id, label: salesLabel(periodType, state, currentPeriod), basis, currentPeriod };
  switch (state.kind) {
    case 'sales':
    case 'unreadableReport':
      return {
        ...base,
        href: reportHref(state.report.reportId),
        linkLabel: '리포트 상세 보기',
        state,
      };
    case 'forbidden':
    case 'unauthorized':
      return { ...base, href: null, linkLabel: '', state };
    default:
      return {
        ...base,
        href: reportsHref({ periodType, page: 0 }),
        linkLabel: '매출 리포트 목록 보기',
        state,
      };
  }
}

type CountMetric = Extract<
  HomeMetric,
  { id: 'todayOrders' | 'weeklyOrders' | 'visits' | 'weeklyVisits' }
>;

function countRequest(
  metric: Omit<CountMetric, 'state'>,
  load: MetricState | Promise<MetricState>,
): HomeMetricRequest {
  return {
    id: metric.id,
    label: metric.label,
    result: Promise.resolve(load).then((state) => ({
      ...metric,
      href: state.kind === 'forbidden' || state.kind === 'unauthorized' ? null : metric.href,
      state,
    })),
  };
}

function salesRequest(
  periodType: SalesPeriod,
  currentPeriod: Period,
  load: MetricState | Promise<MetricState>,
): HomeMetricRequest {
  const { id, olderLabel } = SALES[periodType];
  return {
    id,
    label: olderLabel,
    result: Promise.resolve(load).then((state) => salesMetric(periodType, state, currentPeriod)),
  };
}

/**
 * 허용된 지표를 병렬로 시작하고 각 결과를 별도로 렌더링할 수 있게 반환한다.
 * "오늘"은 서버 시각의 한국 날짜다 — 모든 지표가 같은 날짜를 사용한다.
 */
export function startHomeMetrics(
  role: OperatorRole | null,
  load: HomeLoad,
  now: Date = new Date(),
): HomeMetricRequest[] {
  const permissions = permissionsOf(role);
  const allowed = (pathname: string) => canAccessPath(permissions, pathname, role);
  const forbidden: MetricState = { kind: 'forbidden' };
  const today = seoulToday(now);
  const todayQuery: OrderQuery = { status: null, from: today, to: today, page: 0 };
  const todayPeriod = { from: today, to: today };
  // 이미 한국 날짜로 고정했으므로 UTC 달력 연산으로 월요일을 구한다.
  const dayOfWeek = new Date(`${today}T00:00:00Z`).getUTCDay();
  const week = { from: addDays(today, -((dayOfWeek + 6) % 7)), to: today };
  const weekQuery: OrderQuery = { ...todayQuery, ...week };
  const canReadOrders = allowed('/orders');
  const todayOrders = canReadOrders ? loadOrderCount(todayQuery, load) : forbidden;
  // 월요일에는 조회 기간이 같으므로 주문 목록의 건수 응답을 공유한다.
  const thisWeekOrders =
    canReadOrders && week.from !== today ? loadOrderCount(weekQuery, load) : todayOrders;

  const canReadVisits = allowed(ANALYTICS_HREF);
  const todayVisits = canReadVisits ? loadVisits(todayPeriod, load) : forbidden;
  // 월요일에는 두 기간이 같아 성공이나 실패를 같은 조회에서 받는다.
  const thisWeekVisits =
    canReadVisits && week.from !== today ? loadVisits(week, load) : todayVisits;

  const canReadSales = allowed(SALES_REPORTS_HREF);
  return [
    countRequest(
      {
        id: 'todayOrders',
        label: '오늘 주문',
        basis: TODAY_BASIS,
        href: ordersHref(todayQuery),
        linkLabel: '오늘 주문 목록 보기',
      },
      todayOrders,
    ),
    countRequest(
      {
        id: 'weeklyOrders',
        label: '이번 주 주문',
        basis: WEEKLY_ORDER_BASIS,
        href: ordersHref(weekQuery),
        linkLabel: '목록 보기',
      },
      thisWeekOrders,
    ),
    countRequest(
      {
        id: 'visits',
        label: '오늘 방문(유입)',
        basis: VISIT_BASIS,
        href: analyticsHref(todayPeriod),
        linkLabel: '방문 분석 보기',
      },
      todayVisits,
    ),
    countRequest(
      {
        id: 'weeklyVisits',
        label: '이번 주 방문(유입)',
        basis: WEEKLY_VISIT_BASIS,
        href: analyticsHref(week),
        linkLabel: '방문 분석 보기',
      },
      thisWeekVisits,
    ),
    salesRequest('DAILY', todayPeriod, canReadSales ? loadSales('DAILY', load) : forbidden),
    salesRequest('WEEKLY', week, canReadSales ? loadSales('WEEKLY', load) : forbidden),
  ];
}

const kstDateTime = new Intl.DateTimeFormat('ko-KR', {
  dateStyle: 'medium',
  timeStyle: 'short',
  timeZone: 'Asia/Seoul',
});

/** 리포트 생성 시각(ISO) → 한국 시각. 읽을 수 없으면 원문 */
export function formatKstDateTime(iso: string): string {
  const date = new Date(iso);
  return Number.isNaN(date.getTime()) ? iso : kstDateTime.format(date);
}

/** 달력 날짜 범위. 하루면 날짜 하나 */
export function dateRangeText(startDate: string, endDate: string): string {
  return startDate === endDate ? startDate : `${startDate} ~ ${endDate}`;
}
