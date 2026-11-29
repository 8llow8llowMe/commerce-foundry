import type { Metadata } from 'next';
import { VisitAnalytics } from '@/components/analytics/VisitAnalytics';
import { parsePeriodQuery, seoulToday } from '@/lib/analytics/period';

export const metadata: Metadata = { title: '방문 분석' };

/**
 * 어드민 방문 분석(#227 · BE #226). 기간은 주소(`?from=&to=`)가 정본이고, 없으면 이번 달이다.
 * "오늘" 은 서버가 한국 날짜로 정해 넘긴다 — 브라우저 시간대에 기대지 않는다.
 */
export default async function AnalyticsPage({ searchParams }: PageProps<'/analytics'>) {
  const today = seoulToday(new Date());
  const { period, adjusted } = parsePeriodQuery(await searchParams, today);
  return <VisitAnalytics period={period} today={today} adjusted={adjusted} />;
}
