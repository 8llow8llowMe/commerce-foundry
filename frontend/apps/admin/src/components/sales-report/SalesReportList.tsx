'use client';

import { Button, cx } from '@cf/ui';
import Link from 'next/link';
import { AccessNotice } from '@/components/AccessNotice';
import { LOAD_FAILED } from '@/lib/api-errors';
import { formatDateTime } from '@/lib/display/text';
import {
  PERIOD_LABELS,
  reportHref,
  reportsApiPath,
  reportsHref,
  type PeriodType,
  type ReportQuery,
} from '@/lib/sales-report/query';
import { isReportsPage, type ReportsPage } from '@/lib/sales-report/report';
import { useReportRead } from '@/lib/sales-report/use-report-read';
import { SALES_GUIDE_TARGETS, SalesReportGuide } from './SalesReportGuide';
import { SalesReportRequest } from './SalesReportRequest';

const PERIODS: { type: PeriodType | null; label: string }[] = [
  { type: null, label: '전체' },
  { type: 'DAILY', label: PERIOD_LABELS.DAILY },
  { type: 'WEEKLY', label: PERIOD_LABELS.WEEKLY },
  { type: 'MONTHLY', label: PERIOD_LABELS.MONTHLY },
];

export function SalesReportList({
  query,
  requestOperatorId,
}: {
  query: ReportQuery;
  requestOperatorId?: string | null;
}) {
  const { state, reload } = useReportRead(reportsApiPath(query));
  const page = state?.kind === 'ready' && isReportsPage(state.data) ? state.data : null;

  return (
    <div className="flex max-w-6xl flex-col gap-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <h1 className="text-xl font-semibold">매출 리포트</h1>
        <Button variant="secondary" onClick={reload} disabled={!state}>
          새로 고침
        </Button>
      </div>
      {state?.kind !== 'denied' && (
        <SalesReportGuide
          key={reportsApiPath(query)}
          mode="list"
          canRequest={Boolean(requestOperatorId)}
        />
      )}
      {requestOperatorId && (
        <SalesReportRequest
          key={requestOperatorId}
          operatorId={requestOperatorId}
          initialPeriod={query.periodType ?? 'DAILY'}
          onUnauthorized={reload}
        />
      )}
      <nav
        id="saved-sales-reports"
        aria-label="기간 유형"
        data-tour={page ? SALES_GUIDE_TARGETS.period : undefined}
        className="flex flex-wrap gap-2"
      >
        {PERIODS.map(({ type, label }) => (
          <Link
            key={label}
            href={reportsHref({ periodType: type, page: 0 })}
            aria-current={query.periodType === type ? 'page' : undefined}
            className={cx(
              'rounded-md border border-border px-3 py-2 text-sm',
              query.periodType === type && 'bg-muted font-semibold',
            )}
          >
            {label}
          </Link>
        ))}
      </nav>
      {!state && (
        <p role="status" className="text-sm text-muted-fg">
          불러오는 중…
        </p>
      )}
      {state?.kind === 'denied' && <AccessNotice denied={state.denied} />}
      {page ? (
        <ReportRows page={page} query={query} />
      ) : state && state.kind !== 'denied' ? (
        <div role="alert" className="flex flex-wrap items-center gap-3 text-sm">
          <p className="text-danger">{LOAD_FAILED}</p>
          <Button variant="secondary" onClick={reload}>
            다시 불러오기
          </Button>
        </div>
      ) : null}
    </div>
  );
}

function ReportRows({ page, query }: { page: ReportsPage; query: ReportQuery }) {
  if (!page.contents.length) {
    return (
      <p role="status" className="text-sm text-muted-fg">
        {page.totalElements > 0
          ? '이 페이지에는 리포트가 없습니다.'
          : query.periodType
            ? '선택한 기간 유형의 리포트가 없습니다.'
            : '저장된 리포트가 없습니다.'}
        {query.page > 0 && (
          <>
            {' '}
            <Link href={reportsHref({ ...query, page: 0 })} className="text-fg underline">
              첫 페이지로
            </Link>
          </>
        )}
      </p>
    );
  }
  return (
    <>
      <div data-tour={SALES_GUIDE_TARGETS.rows} className="relative overflow-x-auto">
        <table className="w-full min-w-[43rem] text-left text-sm">
          <caption className="sr-only">저장된 매출 리포트</caption>
          <thead className="text-muted-fg">
            <tr>
              {['기간 (시작일·종료일 포함)', '생성 방식', '상태', '정의 버전', '생성 시각'].map(
                (label) => (
                  <th key={label} scope="col" className="px-3 py-2 font-medium">
                    {label}
                  </th>
                ),
              )}
            </tr>
          </thead>
          <tbody>
            {page.contents.map((report) => (
              <tr key={report.reportId} className="border-t border-border">
                <th scope="row" className="px-3 py-3 font-medium">
                  <Link href={reportHref(report.reportId)} className="underline underline-offset-4">
                    {report.periodType.name} {report.startDate} ~ {report.endDate}
                  </Link>
                </th>
                <td className="px-3 py-3">{report.source.name}</td>
                <td className="px-3 py-3">저장됨</td>
                <td className="px-3 py-3">{report.definitionVersion}</td>
                <td className="px-3 py-3">
                  <time dateTime={report.generatedAt}>{formatDateTime(report.generatedAt)}</time>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {page.totalPages > 1 && (
        <nav aria-label="리포트 목록 페이지" className="flex items-center gap-3 text-sm">
          {page.page > 0 && (
            <Link href={reportsHref({ ...query, page: page.page - 1 })} className="underline">
              이전
            </Link>
          )}
          <span>
            {page.page + 1} / {page.totalPages}
          </span>
          {page.page + 1 < page.totalPages && (
            <Link href={reportsHref({ ...query, page: page.page + 1 })} className="underline">
              다음
            </Link>
          )}
        </nav>
      )}
    </>
  );
}
