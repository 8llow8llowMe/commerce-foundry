import type { Metadata } from 'next';
import { ContributionMarginReportDetail } from '@/components/contribution-margin/ContributionMarginReportDetail';
import { isContributionMarginReportId } from '@/lib/contribution-margin/query';

export const metadata: Metadata = { title: '공헌이익 리포트 상세' };

export default async function ContributionMarginReportPage({
  params,
}: PageProps<'/reports/contribution-margins/[reportId]'>) {
  const { reportId } = await params;
  if (!isContributionMarginReportId(reportId)) {
    return (
      <p role="status" className="text-sm text-muted-fg">
        리포트를 찾을 수 없습니다.
      </p>
    );
  }
  return <ContributionMarginReportDetail key={reportId} reportId={reportId} />;
}
