import type { Metadata } from 'next';
import { SettlementView } from '@/components/settlement/SettlementView';
import { parseSettlementQuery } from '@/lib/settlement/query';

export const metadata: Metadata = { title: '정산 조회' };

export default async function SettlementsPage({ searchParams }: PageProps<'/settlements'>) {
  const { query, latestDate } = parseSettlementQuery(await searchParams, new Date());
  return <SettlementView query={query} latestDate={latestDate} />;
}
