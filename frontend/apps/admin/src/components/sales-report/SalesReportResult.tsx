import type { ReactNode } from 'react';
import { formatAdminMoney } from '@/lib/admin-money';
import type { ReportContent, ReportCurrency } from '@/lib/sales-report/report';
import { SALES_GUIDE_TARGETS } from './SalesReportGuide';

const number = new Intl.NumberFormat('ko-KR');
const percent = new Intl.NumberFormat('ko-KR', { style: 'percent', maximumFractionDigits: 2 });
const ratio = (value: number | null) => (value === null ? '—' : percent.format(value));

export function SalesReportResult({ content }: { content: ReportContent }) {
  return (
    <div
      data-tour={content.currencies.length ? SALES_GUIDE_TARGETS.amounts : undefined}
      className="space-y-6"
    >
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
      {content.definitionVersion === 'v1' && content.currencies.length > 0 && (
        <p className="text-sm text-muted-fg">이 리포트에는 일별 순매출이 저장되지 않았습니다.</p>
      )}
      {content.currencies.map((section) => (
        <CurrencyResult key={section.currency} section={section} content={content} />
      ))}
    </div>
  );
}

type Observation =
  | { observed: true; coverage: 'complete' | 'partial' | 'unknown' }
  | { observed: false; coverage: 'none' | 'unknown' };

function observationLabel(observation: Observation): string {
  switch (observation.coverage) {
    case 'complete':
      return '전체 날짜 관측';
    case 'partial':
      return '부분 관측';
    case 'none':
      return '미관측';
    case 'unknown':
      return observation.observed
        ? '날짜별 관측 범위 확인 불가'
        : '해당 통화의 관측 여부 확인 불가';
  }
}

function currentObservation(section: ReportCurrency, content: ReportContent): Observation {
  const observedDays = section.dailyNetSales?.length ?? 0;
  if (observedDays > 0) {
    return {
      observed: true,
      coverage: observedDays === content.dailyNetSalesDates?.length ? 'complete' : 'partial',
    };
  }

  // 구버전의 배송 범위는 현재 통화의 일별 요약 행에서만 만들어진다.
  if (section.shippingScopes.length > 0) {
    return { observed: true, coverage: content.missingDates.length > 0 ? 'partial' : 'unknown' };
  }
  return { observed: false, coverage: 'none' };
}

function previousObservation(section: ReportCurrency, content: ReportContent): Observation {
  const previousDays =
    (Date.parse(content.previousEndDate) - Date.parse(content.previousStartDate)) / 86_400_000 + 1;
  const missingDays = content.previousMissingDateCount;
  if (missingDays === previousDays) return { observed: false, coverage: 'none' };

  // 직전 결측일 수는 통화 공통이며, 복수 통화의 기본 0은 실제 0과 구별할 수 없다.
  const singleCurrency = content.currencies.length === 1;
  const { previousOrderCount, previousGrossAmount, previousNetAmount } = section.comparison;
  const hasStoredAmount = [previousOrderCount, previousGrossAmount, previousNetAmount].some(
    (value) => value !== 0,
  );
  if (missingDays > previousDays || (!singleCurrency && !hasStoredAmount)) {
    return { observed: false, coverage: 'unknown' };
  }
  if (missingDays > 0) return { observed: true, coverage: 'partial' };
  return { observed: true, coverage: singleCurrency ? 'complete' : 'unknown' };
}

function CurrencyResult({ section, content }: { section: ReportCurrency; content: ReportContent }) {
  const { currency, totals, comparison } = section;
  const current = currentObservation(section, content);
  const previous = previousObservation(section, content);
  const comparable = current.observed && previous.observed;
  const money = (amount: number | null) =>
    amount === null ? '—' : formatAdminMoney({ amount, currency });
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
    {
      label: '주문 수',
      current: totals.orderCount,
      previous: comparison.previousOrderCount,
      difference: number.format(comparison.orderCount.difference),
      rate: ratio(comparison.orderCount.rate),
      format: number.format,
    },
    {
      label: '결제 금액',
      current: totals.grossAmount,
      previous: comparison.previousGrossAmount,
      difference: money(comparison.grossAmount.difference),
      rate: ratio(comparison.grossAmount.rate),
      format: money,
    },
    {
      label: '순매출',
      current: totals.netAmount,
      previous: comparison.previousNetAmount,
      difference: money(comparison.netAmount.difference),
      rate: ratio(comparison.netAmount.rate),
      format: money,
    },
  ];
  const categoryScale = section.categories.reduce(
    (largest, row) => Math.max(largest, Math.abs(row.lineAmount)),
    0,
  );

  return (
    <section
      aria-label={`${currency} 매출`}
      className="space-y-5 rounded-lg border border-border p-4"
    >
      <div>
        <h2 className="text-lg font-semibold">{currency} 매출</h2>
        {current.coverage === 'partial' && (
          <p className="mt-1 text-sm text-muted-fg">이번 기간 부분 관측</p>
        )}
      </div>
      {current.observed ? (
        <dl className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
          {metrics.map(([label, value]) => (
            <div key={label} className="rounded-md bg-muted p-3">
              <dt className="text-sm text-muted-fg">{label}</dt>
              <dd className="mt-1 break-all font-semibold tabular-nums">{value}</dd>
            </div>
          ))}
        </dl>
      ) : (
        <p className="text-sm text-muted-fg">이번 기간에 이 통화의 매출 요약 기록이 없습니다.</p>
      )}
      <ReportTable
        title="직전 기간 대비"
        note={
          <>
            <span className="block">
              {currency} · 이번 기간 {observationLabel(current)} · 직전 기간{' '}
              {observationLabel(previous)}
            </span>
            <span className="block">
              막대 중앙이 0이며 왼쪽은 음수, 오른쪽은 양수입니다.
              {(content.missingDates.length > 0 || content.previousMissingDateCount > 0) &&
                ' 기록이 없는 날짜가 있어 저장된 수치만 표시합니다.'}
              {comparable &&
                (current.coverage !== 'complete' || previous.coverage !== 'complete') &&
                ' 차이와 증감률은 관측된 값 기준입니다.'}
              {!comparable && ' 두 기간에 모두 관측 근거가 있을 때만 차이와 증감률을 표시합니다.'}
            </span>
          </>
        }
        columns={[
          '지표',
          `이번 기간 (${content.startDate} ~ ${content.endDate})`,
          `직전 기간 (${content.previousStartDate} ~ ${content.previousEndDate})`,
          '차이',
          '증감률',
        ]}
        rows={comparisons.map(
          ({ label, current: currentValue, previous: previousValue, difference, rate, format }) => {
            const scale = Math.max(
              current.observed ? Math.abs(currentValue) : 0,
              previous.observed ? Math.abs(previousValue) : 0,
            );
            return [
              label,
              current.observed ? (
                <BarValue
                  key="current"
                  value={currentValue}
                  scale={scale}
                  formatted={format(currentValue)}
                />
              ) : (
                '기록 없음'
              ),
              previous.observed ? (
                <BarValue
                  key="previous"
                  value={previousValue}
                  scale={scale}
                  formatted={format(previousValue)}
                />
              ) : previous.coverage === 'none' ? (
                '기록 없음'
              ) : (
                '확인 불가'
              ),
              comparable ? difference : '—',
              comparable ? rate : '—',
            ];
          },
        )}
      />
      {content.definitionVersion === 'v2' && <DailyNetSales section={section} content={content} />}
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
        note={
          section.categories.length > 0 && (
            <>
              같은 통화의 상품 금액으로 막대를 표시합니다. 막대 중앙이 0입니다.
              {content.truncatedDates.length > 0 && (
                <> 상품 집계가 일부인 날짜는 저장된 상품 금액만 반영합니다.</>
              )}
            </>
          )
        }
        columns={['카테고리', '수량', '상품 금액 합']}
        emptyMessage="저장된 카테고리 금액이 없습니다."
        rows={section.categories.map((row) => [
          row.classified ? (row.rootCategoryName ?? '—') : '미분류',
          number.format(row.quantity),
          <BarValue
            key="category-amount"
            value={row.lineAmount}
            scale={categoryScale}
            formatted={money(row.lineAmount)}
          />,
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

function DailyNetSales({ section, content }: { section: ReportCurrency; content: ReportContent }) {
  const { currency, dailyNetSales } = section;
  const dates = content.dailyNetSalesDates;
  if (!dates || !dailyNetSales) {
    return <p className="text-sm text-muted-fg">일별 순매출을 표시할 수 없습니다.</p>;
  }

  const coverage: Observation =
    dailyNetSales.length === 0
      ? { observed: false, coverage: 'none' }
      : {
          observed: true,
          coverage: dailyNetSales.length === dates.length ? 'complete' : 'partial',
        };
  const amounts = new Map(dailyNetSales.map(({ date, netAmount }) => [date, netAmount]));
  const scale = dailyNetSales.reduce(
    (largest, { netAmount }) => Math.max(largest, Math.abs(netAmount)),
    0,
  );
  return (
    <ReportTable
      title="일별 순매출 추이"
      columns={['매출일', '순매출']}
      note={
        <>
          <span className="block">
            {currency} · {observationLabel(coverage)} · {number.format(dates.length)}일 중{' '}
            {number.format(dailyNetSales.length)}일 기록
          </span>
          {dailyNetSales.length > 0 && (
            <span className="block">
              막대 중앙이 0이며 왼쪽은 음수, 오른쪽은 양수입니다. 통화별 집계가 없는 날은 기록
              없음으로 표시합니다.
            </span>
          )}
        </>
      }
      emptyMessage="이 기간에 저장된 일별 순매출 기록이 없습니다."
      rows={
        dailyNetSales.length === 0
          ? []
          : dates.map((date) => {
              const amount = amounts.get(date);
              return [
                <time key="date" dateTime={date}>
                  {date}
                </time>,
                amount === undefined ? (
                  <span key="missing" className="text-muted-fg">
                    기록 없음
                  </span>
                ) : (
                  <BarValue
                    key="net"
                    value={amount}
                    scale={scale}
                    formatted={formatAdminMoney({ amount, currency })}
                  />
                ),
              ];
            })
      }
    />
  );
}

function BarValue({
  value,
  scale,
  formatted,
}: {
  value: number;
  scale: number;
  formatted: string;
}) {
  return (
    <div className="space-y-1">
      <span className="whitespace-nowrap">{formatted}</span>
      <span aria-hidden="true" className="relative block h-2 w-24 rounded-sm bg-muted sm:w-32">
        {value !== 0 && scale > 0 && (
          <span
            className={
              value < 0
                ? 'absolute inset-y-0 right-1/2 bg-primary'
                : 'absolute inset-y-0 left-1/2 bg-primary'
            }
            style={{ width: `${(Math.abs(value) / scale) * 50}%` }}
          />
        )}
        <span className="absolute inset-y-0 left-1/2 w-px bg-muted-fg" />
      </span>
    </div>
  );
}

function ReportTable({
  title,
  columns,
  rows,
  note,
  emptyMessage,
}: {
  title: string;
  columns: string[];
  rows: ReactNode[][];
  note?: ReactNode;
  emptyMessage?: string;
}) {
  if (!rows.length && !emptyMessage) return null;
  return (
    <div className="overflow-x-auto">
      <table className="w-full text-left text-sm">
        <caption className="pb-2 text-left font-semibold">
          {title}
          {note && <span className="mt-1 block text-xs font-normal text-muted-fg">{note}</span>}
        </caption>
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
          {rows.length === 0 && (
            <tr className="border-t border-border">
              <td colSpan={columns.length} className="px-3 py-2 text-muted-fg">
                {emptyMessage}
              </td>
            </tr>
          )}
          {rows.map(([label, ...values], index) => (
            <tr key={index} className="border-t border-border">
              <th scope="row" className="px-3 py-2 font-medium [overflow-wrap:anywhere]">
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
