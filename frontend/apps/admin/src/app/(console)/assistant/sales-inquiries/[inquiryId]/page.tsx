import type { Metadata } from 'next';
import { SalesInquiryResult } from '@/components/assistant/SalesInquiryResult';
import { isReportId as isInquiryId } from '@/lib/sales-report/query';

export const metadata: Metadata = { title: '매출 질문 결과' };

export default async function SalesInquiryPage({
  params,
}: PageProps<'/assistant/sales-inquiries/[inquiryId]'>) {
  const { inquiryId } = await params;
  return (
    <div className="flex max-w-3xl flex-col gap-4">
      <h1 className="text-xl font-semibold">매출 질문 결과</h1>
      {isInquiryId(inquiryId) ? (
        <SalesInquiryResult key={inquiryId} inquiryId={inquiryId} />
      ) : (
        <p role="status" className="text-sm">
          질문 결과를 찾을 수 없습니다.
        </p>
      )}
    </div>
  );
}
