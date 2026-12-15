import Link from 'next/link';
import {
  CONTRIBUTION_MARGIN_JOB_TYPE,
  contributionMarginReportHref,
  isContributionMarginReportId,
} from '@/lib/contribution-margin/query';
import type { JobItem } from '@/lib/job/types';

type Props = {
  jobId: string;
  job: Pick<JobItem, 'jobId' | 'type' | 'status'>;
};

/** 성공한 공헌이익 리포트 작업에서 리포트 상세로 간다. 리포트 ID 는 작업 ID 와 같아 따로 읽지 않는다 */
export function ContributionMarginJobResult({ jobId, job }: Props) {
  if (
    job.jobId !== jobId ||
    !isContributionMarginReportId(jobId) ||
    job.type !== CONTRIBUTION_MARGIN_JOB_TYPE ||
    job.status.code !== 'SUCCEEDED'
  ) {
    return null;
  }

  return (
    <div className="text-sm">
      <Link href={contributionMarginReportHref(jobId)} className="underline underline-offset-4">
        공헌이익 리포트 보기
      </Link>
    </div>
  );
}
