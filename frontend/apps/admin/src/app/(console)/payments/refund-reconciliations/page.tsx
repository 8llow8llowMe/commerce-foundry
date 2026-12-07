import type { Metadata } from 'next';
import { RefundReconciliationList } from '@/components/payment/RefundReconciliationList';
import {
  parseRefundReconciliationPage,
  parseRefundReconciliationView,
} from '@/lib/payment/refund-reconciliation';

export const metadata: Metadata = { title: '수동 환불 대사' };

/** 어드민 수동 환불 대사 목록(#30 · BE #910). 권한은 결제 확인과 같은 `SETTLEMENT_READ` 다(`/payments` 아래) */
export default async function RefundReconciliationsPage({
  searchParams,
}: PageProps<'/payments/refund-reconciliations'>) {
  const params = await searchParams;
  return (
    <RefundReconciliationList
      page={parseRefundReconciliationPage(params)}
      view={parseRefundReconciliationView(params)}
    />
  );
}
