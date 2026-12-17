import type { Metadata } from 'next';
import { SupportQualityScreen } from '@/components/support/SupportQualityScreen';
import { defaultQualityPeriod } from '@/lib/support/ai-feedback';

export const metadata: Metadata = { title: 'AI 답변 품질' };

export default function SupportQualityPage() {
  return <SupportQualityScreen initialPeriod={defaultQualityPeriod(new Date())} />;
}
