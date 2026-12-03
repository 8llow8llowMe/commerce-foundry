import Link from 'next/link';
import type { JobItem } from '@/lib/job/types';
import { isReportId, reportHref, SALES_REPORTS_HREF } from '@/lib/sales-report/query';

type Props = {
  jobId: string;
  job: Pick<JobItem, 'jobId' | 'type' | 'status' | 'salesReportId'>;
};

export function SalesReportJobResult({ jobId, job }: Props) {
  if (
    job.jobId !== jobId ||
    !isReportId(jobId) ||
    job.type !== 'SALES_REPORT' ||
    job.status.code !== 'SUCCEEDED'
  ) {
    return null;
  }

  return (
    <div className="flex flex-wrap gap-4 text-sm">
      {isReportId(job.salesReportId) && (
        <Link href={reportHref(job.salesReportId)} className="underline underline-offset-4">
          저장된 리포트 열기
        </Link>
      )}
      <Link href={SALES_REPORTS_HREF} className="underline underline-offset-4">
        저장된 리포트 목록
      </Link>
    </div>
  );
}
