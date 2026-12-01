import Link from 'next/link';
import type { JobItem } from '@/lib/job/types';
import {
  isReportId,
  reportHref,
  reportsApiPath,
  SALES_REPORTS_HREF,
} from '@/lib/sales-report/query';
import { isReportsPage } from '@/lib/sales-report/report';
import { useReportRead } from '@/lib/sales-report/use-report-read';

export function SalesReportJobResult({ job }: { job: Pick<JobItem, 'jobId' | 'type' | 'status'> }) {
  if (job.type !== 'SALES_REPORT' || job.status.code !== 'SUCCEEDED' || !isReportId(job.jobId)) {
    return null;
  }
  return <RecentReport jobId={job.jobId} />;
}

function RecentReport({ jobId }: { jobId: string }) {
  const { state } = useReportRead(reportsApiPath({ periodType: null, page: 0 }));
  const matches =
    state?.kind === 'ready' && isReportsPage(state.data)
      ? state.data.contents.filter((item) => item.jobId === jobId)
      : [];
  const match = matches.length === 1 ? matches[0] : undefined;

  return (
    <div className="flex flex-wrap gap-4 text-sm">
      {match && (
        <Link href={reportHref(match.reportId)} className="underline underline-offset-4">
          저장된 리포트 열기
        </Link>
      )}
      <Link href={SALES_REPORTS_HREF} className="underline underline-offset-4">
        저장된 리포트 목록
      </Link>
    </div>
  );
}
