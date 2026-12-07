import { cx } from '@cf/ui';
import Link from 'next/link';
import { claimHref } from '@/lib/claim/query';
import { orderHref } from '@/lib/order/query';
import {
  isPermanentDivergence,
  isUrgentReason,
  type RefundReconciliationItem,
} from '@/lib/payment/refund-reconciliation';

const dateTime = new Intl.DateTimeFormat('ko-KR', {
  dateStyle: 'short',
  timeStyle: 'short',
  timeZone: 'Asia/Seoul',
});

const formatTime = (value: string) => dateTime.format(new Date(value));

/** 클레임 상세로 걸어도 되는가 — 서버가 결제 · 주문 연결을 확인한 건만 */
export const isClaimLinked = (item: RefundReconciliationItem): boolean =>
  item.orderId !== null && item.reason.code !== 'CORRELATION_ERROR';

/**
 * 수동 환불 대사 표 — 사유(+ 서버 설명) · 클레임(상세 링크) · 주문(상세 링크, 연결 못 하면 없음) · 결제 · 처음 · 마지막 확인 시각.
 * 서버 순서(클레임 아이디 내림차순)를 그대로 둔다 — 페이지를 넘겨도 같은 건이 같은 자리에 있게.
 * 저절로 맞춰지지 않는 사유(`isUrgentReason`)만 줄 왼쪽 선과 "영구 불일치" 또는 "먼저 확인"으로 가른다. 나머지 사유는 같은 무게로 보인다.
 * 연결 확인 필요(`CORRELATION_ERROR`)는 클레임이 없거나 다른 결제에 묶인 건이라(서버가 주문을 null 로 둔다)
 * 클레임 상세로 걸지 않는다 — 없는 화면이나 다른 결제의 클레임으로 보내지 않게.
 */
export function RefundReconciliationTable({ items }: { items: RefundReconciliationItem[] }) {
  return (
    <div className="relative overflow-x-auto">
      <table className="w-full min-w-[52rem] text-left text-sm">
        <caption className="sr-only">수동 환불 대사 목록</caption>
        <thead className="text-muted-fg">
          <tr>
            <th scope="col" className="py-2 pr-4 pl-3 font-medium">
              사유
            </th>
            <th scope="col" className="py-2 pr-4 font-medium">
              클레임
            </th>
            <th scope="col" className="py-2 pr-4 font-medium">
              주문
            </th>
            <th scope="col" className="py-2 pr-4 font-medium">
              결제
            </th>
            <th scope="col" className="py-2 font-medium">
              처음 · 마지막 확인
            </th>
          </tr>
        </thead>
        <tbody>
          {items.map((item) => {
            const urgent = isUrgentReason(item.reason);
            const linkedOrderId = isClaimLinked(item) ? item.orderId : null;
            return (
              <tr
                key={`${item.claimId}-${item.paymentId}`}
                className={cx(
                  'border-t border-border align-top',
                  // 사유별 우선 표시가 색에만 의존하지 않게 배지를 함께 둔다.
                  urgent ? 'border-l-2 border-l-danger' : 'border-l-2 border-l-transparent',
                )}
              >
                <td className="max-w-[22rem] py-3 pr-4 pl-3">
                  <span className={cx('font-medium', urgent && 'text-danger')}>
                    {item.reason.name}
                  </span>
                  {urgent && (
                    <span className="ml-2 text-xs text-danger">
                      {isPermanentDivergence(item.reason) ? '영구 불일치' : '먼저 확인'}
                    </span>
                  )}
                  <span className="mt-0.5 block text-xs text-muted-fg">
                    {item.reason.description}
                  </span>
                </td>
                <th scope="row" className="py-3 pr-4 font-normal whitespace-nowrap">
                  {linkedOrderId !== null ? (
                    <Link
                      href={claimHref(item.claimId)}
                      className="underline underline-offset-4 hover:opacity-80"
                    >
                      {item.claimId}
                    </Link>
                  ) : (
                    <>
                      {item.claimId}
                      <span className="block text-xs text-muted-fg">결제 기록의 아이디</span>
                    </>
                  )}
                </th>
                <td className="py-3 pr-4 whitespace-nowrap">
                  {linkedOrderId !== null ? (
                    <Link
                      href={orderHref(linkedOrderId)}
                      className="underline-offset-4 hover:underline"
                    >
                      {linkedOrderId}
                    </Link>
                  ) : (
                    <span className="text-muted-fg">연결 안 됨</span>
                  )}
                </td>
                <td className="py-3 pr-4 whitespace-nowrap">{item.paymentId}</td>
                <td className="py-3 whitespace-nowrap text-muted-fg">
                  {formatTime(item.firstObservedAt)}
                  <span className="block">{formatTime(item.lastObservedAt)}</span>
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}
