import { formatMoney } from '@cf/api-client';
import type { ReportContent, ReportCurrency } from '@/lib/sales-report/report';

const number = new Intl.NumberFormat('ko-KR');
const percent = new Intl.NumberFormat('ko-KR', { style: 'percent', maximumFractionDigits: 2 });
const ratio = (value: number | null) => (value === null ? '—' : percent.format(value));

export function SalesReportResult({ content }: { content: ReportContent }) {
  return (
    <div className="space-y-6">
      <dl className="grid gap-3 text-sm sm:grid-cols-2">
        <div>
          <dt className="text-muted-fg">매장 시간대</dt>
          <dd>{content.zone}</dd>
        </div>
        <div>
          <dt className="text-muted-fg">직전 기간 (시작일·종료일 포함)</dt>
          <dd>
            {content.previousStartDate} ~ {content.previousEndDate}
          </dd>
        </div>
        {content.sourceDefinitionVersions.length > 0 && (
          <div>
            <dt className="text-muted-fg">원천 집계 버전</dt>
            <dd>{content.sourceDefinitionVersions.join(', ')}</dd>
          </div>
        )}
        {content.previousMissingDateCount > 0 && (
          <div>
            <dt className="text-muted-fg">직전 기간의 기록 없는 날짜</dt>
            <dd>{content.previousMissingDateCount}일</dd>
          </div>
        )}
        {content.missingDates.length > 0 && (
          <div>
            <dt className="text-muted-fg">매출 기록이 없는 날짜</dt>
            <dd>{content.missingDates.join(', ')}</dd>
          </div>
        )}
        {content.truncatedDates.length > 0 && (
          <div>
            <dt className="text-muted-fg">상품 집계가 일부인 날짜</dt>
            <dd>{content.truncatedDates.join(', ')}</dd>
          </div>
        )}
      </dl>
      {content.currencies.length === 0 && (
        <p className="text-sm text-muted-fg">저장된 매출 수치가 없습니다.</p>
      )}
      {content.currencies.map((section) => (
        <CurrencyResult key={section.currency} section={section} />
      ))}
    </div>
  );
}

function CurrencyResult({ section }: { section: ReportCurrency }) {
  const { currency, totals, comparison } = section;
  const money = (amount: number | null) => {
    if (amount === null) return '—';
    // Above this magnitude, dividing USD cents by 100 can round by a full cent.
    if (currency === 'USD' && Math.abs(amount) >= 100 * 2 ** 46) {
      const cents = amount % 100;
      const wholeDollars = formatMoney({ amount: amount - cents, currency });
      return wholeDollars.replace(/\.00$/, `.${String(Math.abs(cents)).padStart(2, '0')}`);
    }
    return formatMoney({ amount, currency });
  };
  const metrics = [
    ['순매출', money(totals.netAmount)],
    ['결제 금액', money(totals.grossAmount)],
    ['환불 금액', money(totals.refundedAmount)],
    ['주문 수', number.format(totals.orderCount)],
    ['객단가', money(totals.averageOrderAmount)],
    [
      '취소 주문 / 취소율',
      `${number.format(totals.cancellationOrderCount)}건 / ${ratio(totals.cancellationRate)}`,
    ],
    [
      '반품 주문 / 반품률',
      `${number.format(totals.returnOrderCount)}건 / ${ratio(totals.returnRate)}`,
    ],
  ];
  const comparisons = [
    [
      '주문 수',
      number.format(comparison.previousOrderCount),
      number.format(comparison.orderCount.difference),
      ratio(comparison.orderCount.rate),
    ],
    [
      '결제 금액',
      money(comparison.previousGrossAmount),
      money(comparison.grossAmount.difference),
      ratio(comparison.grossAmount.rate),
    ],
    [
      '순매출',
      money(comparison.previousNetAmount),
      money(comparison.netAmount.difference),
      ratio(comparison.netAmount.rate),
    ],
  ];

  return (
    <section
      aria-label={`${currency} 매출`}
      className="space-y-5 rounded-lg border border-border p-4"
    >
      <h2 className="text-lg font-semibold">{currency} 매출</h2>
      <dl className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
        {metrics.map(([label, value]) => (
          <div key={label} className="rounded-md bg-muted p-3">
            <dt className="text-sm text-muted-fg">{label}</dt>
            <dd className="mt-1 break-all font-semibold tabular-nums">{value}</dd>
          </div>
        ))}
      </dl>
      <ReportTable
        title="직전 기간 대비"
        columns={['지표', '직전 기간', '차이', '증감률']}
        rows={comparisons}
      />
      <ReportTable
        title="배송 범위별 매출"
        columns={['배송 범위', '주문 수', '결제 금액', '환불 금액', '순매출']}
        rows={section.shippingScopes.map((row) => [
          row.shippingScope === 'DOMESTIC'
            ? '국내'
            : row.shippingScope === 'INTERNATIONAL'
              ? '해외'
              : row.shippingScope,
          number.format(row.orderCount),
          money(row.grossAmount),
          money(row.refundedAmount),
          money(row.netAmount),
        ])}
      />
      <ReportTable
        title="상위 상품"
        columns={['순위', '상품', '수량', '상품 금액 합', '주문 수']}
        rows={section.topProducts.map((row) => [
          number.format(row.rank),
          row.productName,
          number.format(row.quantity),
          money(row.lineAmount),
          number.format(row.orderCount),
        ])}
      />
      <ReportTable
        title="카테고리별 매출"
        columns={['카테고리', '수량', '상품 금액 합']}
        rows={section.categories.map((row) => [
          row.classified ? (row.rootCategoryName ?? '—') : '미분류',
          number.format(row.quantity),
          money(row.lineAmount),
        ])}
      />
      <ReportTable
        title="결제수단별 승인"
        columns={['결제수단', '승인 건수', '최초 승인 원금']}
        rows={section.paymentMethods.map((row) => [
          row.method,
          number.format(row.approvalCount),
          money(row.grossApprovedAmount),
        ])}
      />
    </section>
  );
}

function ReportTable({
  title,
  columns,
  rows,
}: {
  title: string;
  columns: string[];
  rows: string[][];
}) {
  if (!rows.length) return null;
  return (
    <div className="overflow-x-auto">
      <table className="w-full text-left text-sm">
        <caption className="pb-2 text-left font-semibold">{title}</caption>
        <thead className="text-muted-fg">
          <tr>
            {columns.map((column) => (
              <th key={column} scope="col" className="px-3 py-2 font-medium">
                {column}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map(([label, ...values], index) => (
            <tr key={index} className="border-t border-border">
              <th scope="row" className="px-3 py-2 font-medium">
                {label}
              </th>
              {values.map((value, column) => (
                <td key={column} className="px-3 py-2 tabular-nums">
                  {value}
                </td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
