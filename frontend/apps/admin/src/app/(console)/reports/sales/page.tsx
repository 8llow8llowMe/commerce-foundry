import type { Metadata } from 'next';
import { SalesReportList } from '@/components/sales-report/SalesReportList';
import { parseReportQuery } from '@/lib/sales-report/query';

export const metadata: Metadata = { title: '매출 리포트' };

export default async function SalesReportsPage({ searchParams }: PageProps<'/reports/sales'>) {
  return <SalesReportList query={parseReportQuery(await searchParams)} />;
}
