import type { Metadata } from 'next';
import { cookies } from 'next/headers';
import { SalesReportList } from '@/components/sales-report/SalesReportList';
import { authCookies } from '@/lib/auth-cookies';
import { memberIdOfToken, operatorRoleOfToken } from '@/lib/auth/session-member';
import { parseReportQuery } from '@/lib/sales-report/query';
import { salesReportRequestOperator } from '@/lib/sales-report/request';

export const metadata: Metadata = { title: '매출 리포트' };

export default async function SalesReportsPage({ searchParams }: PageProps<'/reports/sales'>) {
  const token = (await cookies()).get(authCookies.accessName)?.value;
  const requestOperatorId = salesReportRequestOperator(
    operatorRoleOfToken(token),
    memberIdOfToken(token),
  );
  return (
    <SalesReportList
      query={parseReportQuery(await searchParams)}
      requestOperatorId={requestOperatorId}
    />
  );
}
