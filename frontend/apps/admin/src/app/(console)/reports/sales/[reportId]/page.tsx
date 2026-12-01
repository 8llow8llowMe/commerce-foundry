import type { Metadata } from 'next';
import { SalesReportDetail } from '@/components/sales-report/SalesReportDetail';
import { isReportId } from '@/lib/sales-report/query';

export const metadata: Metadata = { title: '매출 리포트 상세' };

export default async function SalesReportPage({ params }: PageProps<'/reports/sales/[reportId]'>) {
  const { reportId } = await params;
  if (!isReportId(reportId)) {
    return (
      <p role="status" className="text-sm text-muted-fg">
        리포트를 찾을 수 없습니다.
      </p>
    );
  }
  return <SalesReportDetail key={reportId} reportId={reportId} />;
}
