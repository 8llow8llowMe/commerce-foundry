'use client';

import { Button } from '@cf/ui';
import { useId, useState } from 'react';
import Link from 'next/link';
import { AccessNotice } from '@/components/AccessNotice';
import { LOAD_FAILED } from '@/lib/api-errors';
import { formatDateTime } from '@/lib/display/text';
import { jobApiPath } from '@/lib/job/detail';
import { salesReportCsv } from '@/lib/sales-report/csv';
import { reportApiPath, SALES_REPORTS_HREF } from '@/lib/sales-report/query';
import {
  isReportDetail,
  readReportContent,
  readReportSummaryLines,
  type ReportDetail,
} from '@/lib/sales-report/report';
import { useReportRead } from '@/lib/sales-report/use-report-read';
import { SALES_GUIDE_TARGETS, SalesReportGuide } from './SalesReportGuide';
import { SalesReportResult } from './SalesReportResult';

export function SalesReportDetail({ reportId }: { reportId: string }) {
  const { state, reload } = useReportRead(reportApiPath(reportId));
  const report =
    state?.kind === 'ready' && isReportDetail(state.data) && state.data.reportId === reportId
      ? state.data
      : null;

  return (
    <div className="flex max-w-6xl flex-col gap-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <Link href={SALES_REPORTS_HREF} className="text-sm underline underline-offset-4">
            매출 리포트 목록
          </Link>
          <h1 className="mt-2 text-xl font-semibold">매출 리포트 상세</h1>
        </div>
        <Button variant="secondary" onClick={reload} disabled={!state}>
          새로 고침
        </Button>
      </div>
      {!state && (
        <p role="status" className="text-sm text-muted-fg">
          불러오는 중…
        </p>
      )}
      {state?.kind === 'denied' && <AccessNotice denied={state.denied} />}
      {state?.kind === 'notFound' && (
        <p role="status" className="text-sm">
          리포트를 찾을 수 없습니다.
        </p>
      )}
      {(state?.kind === 'failed' || (state?.kind === 'ready' && !report)) && (
        <div role="alert" className="flex flex-wrap items-center gap-3 text-sm">
          <p className="text-danger">{LOAD_FAILED}</p>
          <Button variant="secondary" onClick={reload}>
            다시 불러오기
          </Button>
        </div>
      )}
      {report && <StoredReport report={report} />}
    </div>
  );
}

function StoredReport({ report }: { report: ReportDetail }) {
  const content = readReportContent(report);
  const summaryLines = readReportSummaryLines(report);
  const summaryHeadingId = useId();
  const [downloadFailed, setDownloadFailed] = useState(false);

  const download = () => {
    if (!content) return;
    setDownloadFailed(false);
    const anchor = document.createElement('a');
    let url: string | undefined;
    try {
      const blob = new Blob([salesReportCsv(report, content)], { type: 'text/csv;charset=utf-8' });
      url = URL.createObjectURL(blob);
      anchor.href = url;
      anchor.download = `sales-report-${content.startDate}-${content.endDate}-${report.reportId}.csv`;
      document.body.append(anchor);
      anchor.click();
    } catch {
      setDownloadFailed(true);
    } finally {
      anchor.remove();
      const objectUrl = url;
      if (objectUrl) setTimeout(() => URL.revokeObjectURL(objectUrl), 1000);
    }
  };
  const rows = [
    { label: '기간 유형', value: report.periodType.name },
    { label: '기간 (시작일·종료일 포함)', value: `${report.startDate} ~ ${report.endDate}` },
    { label: '생성 방식', value: report.source.name },
    { label: '상태', value: '저장됨' },
    { label: '정의 버전', value: report.definitionVersion },
    {
      label: '생성 시각',
      value: <time dateTime={report.generatedAt}>{formatDateTime(report.generatedAt)}</time>,
    },
  ];

  return (
    <>
      <SalesReportGuide
        mode="detail"
        hasContent={content !== null}
        hasAmounts={Boolean(content?.currencies.length)}
      />
      <dl
        data-tour={SALES_GUIDE_TARGETS.metadata}
        className="grid gap-4 rounded-lg border border-border p-4 sm:grid-cols-2 lg:grid-cols-3"
      >
        {rows.map(({ label, value }) => (
          <div key={label}>
            <dt className="text-sm text-muted-fg">{label}</dt>
            <dd className="mt-1 text-sm font-medium">{value}</dd>
          </div>
        ))}
        {report.jobId && <ReportJobState jobId={report.jobId} />}
      </dl>
      {report.notices.length > 0 && (
        <section aria-label="리포트 안내" className="rounded-lg bg-muted p-4">
          <ul className="space-y-1 text-sm text-muted-fg">
            {report.notices.map((notice, index) => (
              <li key={index}>{notice}</li>
            ))}
          </ul>
        </section>
      )}
      {summaryLines && (
        <section
          aria-labelledby={summaryHeadingId}
          className="space-y-2 rounded-lg border border-border p-4"
        >
          <h2 id={summaryHeadingId} className="text-lg font-semibold">
            AI 요약
          </h2>
          <ul className="list-disc space-y-1 pl-5 text-sm">
            {summaryLines.map((line, index) => (
              <li key={index} className="wrap-anywhere whitespace-pre-wrap">
                {line}
              </li>
            ))}
          </ul>
        </section>
      )}
      {content ? (
        <>
          <div className="flex flex-wrap items-center gap-3">
            <Button variant="secondary" onClick={download} data-tour={SALES_GUIDE_TARGETS.csv}>
              매출 리포트 CSV 받기
            </Button>
            {downloadFailed && (
              <p role="alert" className="text-sm text-danger">
                리포트를 내려받지 못했습니다. 다시 시도해 주세요.
              </p>
            )}
          </div>
          <SalesReportResult content={content} />
        </>
      ) : (
        <p role="status" className="text-sm text-muted-fg">
          저장된 리포트 내용을 표시할 수 없습니다.
        </p>
      )}
    </>
  );
}

function ReportJobState({ jobId }: { jobId: string }) {
  const { state } = useReportRead(jobApiPath(jobId));
  const name = state?.kind === 'ready' ? jobStatusName(state.data, jobId) : null;

  return (
    <div>
      <dt className="text-sm text-muted-fg">생성 작업 상태</dt>
      <dd className="mt-1 flex flex-wrap items-center gap-2 text-sm">
        <span>{!state ? '확인 중…' : (name ?? '작업 상태를 확인할 수 없습니다.')}</span>
        <Link href={`/jobs/${encodeURIComponent(jobId)}`} className="underline underline-offset-4">
          작업 상세
        </Link>
      </dd>
    </div>
  );
}

function jobStatusName(value: unknown, jobId: string): string | null {
  if (
    typeof value !== 'object' ||
    value === null ||
    !('jobId' in value) ||
    value.jobId !== jobId ||
    !('status' in value) ||
    typeof value.status !== 'object' ||
    value.status === null ||
    !('name' in value.status) ||
    typeof value.status.name !== 'string'
  )
    return null;
  return value.status.name;
}
