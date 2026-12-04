import type { Metadata } from 'next';
import { LowStockList } from '@/components/stock/LowStockList';
import { parseLowStockQuery } from '@/lib/stock/low';

export const metadata: Metadata = { title: '품절 임박 SKU' };

/** 어드민 품절 임박 SKU(#225). 조건(page)은 주소가 정본이고 허용 값만 읽는다. 권한은 `/stocks` 의 INVENTORY_READ 를 따른다. */
export default async function LowStockPage({ searchParams }: PageProps<'/stocks/low'>) {
  return <LowStockList query={parseLowStockQuery(await searchParams)} />;
}
