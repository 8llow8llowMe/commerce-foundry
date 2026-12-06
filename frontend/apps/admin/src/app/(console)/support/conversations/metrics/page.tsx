import type { Metadata } from 'next';
import { ConversationDailyMetrics } from '@/components/support/ConversationDailyMetrics';
import { defaultMetricsPeriod } from '@/lib/support/daily-metrics';

export const metadata: Metadata = { title: '상담 일별 지표' };

export default function ConversationMetricsPage() {
  return <ConversationDailyMetrics initialPeriod={defaultMetricsPeriod(new Date())} />;
}
