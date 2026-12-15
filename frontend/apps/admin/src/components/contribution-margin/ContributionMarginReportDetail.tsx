'use client';

import type { Currency, Money } from '@cf/api-client';
import { Button } from '@cf/ui';
import Link from 'next/link';
import { useId, type ReactNode } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { formatAdminMoney } from '@/lib/admin-money';
import { LOAD_FAILED } from '@/lib/api-errors';
import {
  contributionMarginReportApiPath,
  productDetailHref,
  reportJobHref,
} from '@/lib/contribution-margin/query';
import {
  parseContributionMarginReport,
  type ContributionMarginReport,
  type MarginCurrencySection,
  type MarginEvidence,
  type RankedProduct,
} from '@/lib/contribution-margin/report';
import { formatJobTime } from '@/lib/job/format';
import { useReportRead } from '@/lib/sales-report/use-report-read';

/**
 * 공헌이익 리포트 상세(#221 · #362) — 읽기 전용. `GET /api/v1/admin/reports/contribution-margins/{reportId}`.
 * 금액 · 상태 · 사유는 서버 값을 그대로 보인다. 통화끼리 합산 · 환산하지 않고, 화면에서 합계나 차감을 계산하지 않는다.
 * 운영자가 회계 순이익으로 오인하지 않게 맨 위에 공헌이익의 범위를 늘 안내한다.
 */
export function ContributionMarginReportDetail({ reportId }: { reportId: string }) {
  const { state, reload } = useReportRead(contributionMarginReportApiPath(reportId));
  const parsed = state?.kind === 'ready' ? parseContributionMarginReport(state.data) : null;
  const report = parsed?.reportId === reportId ? parsed : null;

  return (
    <div className="flex max-w-6xl flex-col gap-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <Link href="/jobs" className="text-sm underline underline-offset-4">
            작업 목록
          </Link>
          <h1 className="mt-2 text-xl font-semibold">공헌이익 리포트 상세</h1>
        </div>
        <Button variant="secondary" onClick={reload} disabled={!state}>
          새로 고침
        </Button>
      </div>
      {!state && (
        <p role="status" className="text-sm text-muted-fg">
          불러오는 중…
        </p>
      )}
      {state?.kind === 'denied' && <AccessNotice denied={state.denied} />}
      {state?.kind === 'notFound' && (
        <p role="status" className="text-sm">
          리포트를 찾을 수 없습니다.
        </p>
      )}
      {(state?.kind === 'failed' || (state?.kind === 'ready' && !report)) && (
        <div role="alert" className="flex flex-wrap items-center gap-3 text-sm">
          <p className="text-danger">{LOAD_FAILED}</p>
          <Button variant="secondary" onClick={reload}>
            다시 불러오기
          </Button>
        </div>
      )}
      {report && <StoredReport report={report} />}
    </div>
  );
}

const CURRENCY_LABELS: Record<Currency, string> = { KRW: '원화(KRW)', USD: '달러(USD)' };

const money = (value: Money) => formatAdminMoney(value);

function StoredReport({ report }: { report: ContributionMarginReport }) {
  const noticeId = useId();
  const rows: { label: string; value: ReactNode }[] = [
    {
      label: '결제 승인 기간 (한국 시간)',
      value: (
        <>
          <time dateTime={report.from}>{formatJobTime(report.from)}</time>부터{' '}
          <time dateTime={report.to}>{formatJobTime(report.to)}</time> 전까지
        </>
      ),
    },
    {
      label: '대상 통화',
      value: report.currency ? CURRENCY_LABELS[report.currency] : '전체 통화',
    },
    {
      label: '생성 시각',
      value: <time dateTime={report.generatedAt}>{formatJobTime(report.generatedAt)}</time>,
    },
    { label: '계산 기준 버전', value: report.definitionVersion },
    {
      label: '생성 작업',
      value: (
        <Link href={reportJobHref(report.reportId)} className="underline underline-offset-4">
          작업 상세
        </Link>
      ),
    },
  ];

  return (
    <>
      <section
        aria-labelledby={noticeId}
        className="space-y-2 rounded-lg border-2 border-fg bg-muted p-4"
      >
        <h2 id={noticeId} className="font-semibold">
          회계상 순이익이 아닙니다
        </h2>
        <p className="text-sm">
          이 금액은 상품 순매출에서 상품 원가 · 포장비 · 결제 수수료만 뺀 공헌이익입니다. 광고비 ·
          고정비 · 실제 택배비 등은 빼지 않았으므로 회계상 순이익과 다릅니다.
        </p>
        {report.notices.length > 0 && (
          <ul aria-label="리포트 안내" className="list-disc space-y-1 pl-5 text-sm text-muted-fg">
            {report.notices.map((notice, index) => (
              <li key={index}>{notice}</li>
            ))}
          </ul>
        )}
      </section>
      <dl className="grid gap-4 rounded-lg border border-border p-4 sm:grid-cols-2 lg:grid-cols-3">
        {rows.map(({ label, value }) => (
          <div key={label}>
            <dt className="text-sm text-muted-fg">{label}</dt>
            <dd className="mt-1 text-sm font-medium">{value}</dd>
          </div>
        ))}
      </dl>
      {report.currencies.length === 0 ? (
        <p role="status" className="text-sm text-muted-fg">
          이 기간에 집계된 결제가 없습니다.
        </p>
      ) : (
        <>
          {report.currencies.length > 1 && (
            <p className="text-sm text-muted-fg">
              통화마다 따로 집계합니다. 통화끼리 더하거나 환산하지 않습니다.
            </p>
          )}
          {report.currencies.map((section) => (
            <CurrencySection key={section.currency} section={section} />
          ))}
        </>
      )}
    </>
  );
}

function CurrencySection({ section }: { section: MarginCurrencySection }) {
  const headingId = useId();
  const label = CURRENCY_LABELS[section.currency];
  const { totals } = section;

  return (
    <section aria-labelledby={headingId} className="space-y-6 rounded-lg border border-border p-4">
      <h2 id={headingId} className="text-lg font-semibold">
        {label} 공헌이익
      </h2>
      <div className="grid gap-6 lg:grid-cols-2">
        <div className="overflow-x-auto">
          <table className="w-full text-left text-sm">
            <caption className="pb-2 text-left font-semibold">{label} 합계</caption>
            <thead className="sr-only">
              <tr>
                <th scope="col">항목</th>
                <th scope="col">금액</th>
              </tr>
            </thead>
            <tbody>
              <AmountRow label="상품 순매출" value={money(totals.merchandiseNetSales)} />
              <AmountRow label="빼는 금액: 상품 원가" value={money(totals.knownGoodsCost)} />
              <AmountRow label="빼는 금액: 포장비" value={money(totals.knownPackagingCost)} />
              <AmountRow
                label="빼는 금액: 결제 수수료(환급 반영)"
                value={money(totals.knownNetPaymentFee)}
                note={<RefundNote fee={totals.knownNetPaymentFee} />}
              />
              <AmountRow
                label="그중 상품별로 나누지 못한 수수료 (위 수수료에 포함)"
                value={money(totals.unallocatedPaymentFee)}
                muted
              />
              <tr className="border-t-2 border-fg">
                <th scope="row" className="px-3 py-2 font-semibold">
                  공헌이익
                </th>
                <td className="px-3 py-2">
                  <MarginValue evidence={totals} />
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <div className="space-y-4">
          <div className="overflow-x-auto">
            <table className="w-full text-left text-sm">
              <caption className="pb-2 text-left font-semibold">
                공헌이익에 포함하지 않는 수입
                <span className="mt-1 block text-xs font-normal text-muted-fg">
                  아래 금액은 참고용이며 위 공헌이익에 더하지 않았습니다.
                </span>
              </caption>
              <thead className="sr-only">
                <tr>
                  <th scope="col">항목</th>
                  <th scope="col">금액</th>
                </tr>
              </thead>
              <tbody>
                <AmountRow
                  label="배송비 수입(환불 반영)"
                  value={money(totals.netShippingRevenue)}
                />
                <AmountRow label="반품 차감 수입" value={money(totals.returnDeductionRevenue)} />
              </tbody>
            </table>
          </div>
          <Reasons evidence={totals} />
        </div>
      </div>
      <RankingTable
        title={`${label} 상품 순매출 순위`}
        note="순매출이 큰 상품부터 최대 20개입니다. 공헌이익이 확정되지 않은 상품도 포함합니다."
        rows={section.salesRanking}
        emptyMessage="순매출이 집계된 상품이 없습니다."
      />
      <RankingTable
        title={`${label} 공헌이익 순위`}
        note="공헌이익이 확정된 상품만 큰 순서로 최대 20개입니다."
        rows={section.marginRanking}
        emptyMessage="확정된 공헌이익 상품이 없습니다."
      />
    </section>
  );
}

function AmountRow({
  label,
  value,
  muted,
  note,
}: {
  label: string;
  value: string;
  muted?: boolean;
  note?: ReactNode;
}) {
  return (
    <tr className="border-t border-border">
      <th scope="row" className={`px-3 py-2 font-medium ${muted ? 'pl-6 text-muted-fg' : ''}`}>
        {label}
      </th>
      <td className={`px-3 py-2 ${muted ? 'text-muted-fg' : ''}`}>
        <span className="tabular-nums">{value}</span>
        {note}
      </td>
    </tr>
  );
}

/** 순수수료가 음수면 환급이 수수료보다 커서 공헌이익에 더해진 것이다. 금액은 서버 값 그대로 두고 뜻만 덧붙인다 */
function RefundNote({ fee }: { fee: Money }) {
  if (fee.amount >= 0) return null;
  return (
    <span className="mt-0.5 block text-xs text-muted-fg">
      환급이 수수료보다 커서 이익에 더해졌습니다.
    </span>
  );
}

function StatusBadge({ evidence }: { evidence: MarginEvidence }) {
  const tone =
    evidence.status.code === 'COMPLETE'
      ? 'bg-primary text-primary-fg'
      : evidence.status.code === 'ESTIMATED'
        ? 'bg-accent text-accent-fg'
        : 'border border-danger text-danger';
  return (
    <span
      className={`inline-block rounded-full px-2 py-0.5 text-xs font-medium whitespace-nowrap ${tone}`}
    >
      {evidence.status.name}
    </span>
  );
}

function MarginAmount({ evidence }: { evidence: MarginEvidence }) {
  return evidence.contributionMargin ? (
    <span className="font-semibold tabular-nums">{money(evidence.contributionMargin)}</span>
  ) : (
    <span className="font-medium whitespace-nowrap text-danger">계산할 수 없음</span>
  );
}

function MarginValue({ evidence }: { evidence: MarginEvidence }) {
  return (
    <span className="flex flex-wrap items-center gap-2">
      <MarginAmount evidence={evidence} />
      <StatusBadge evidence={evidence} />
    </span>
  );
}

function Reasons({ evidence }: { evidence: MarginEvidence }) {
  return (
    <div className="space-y-2 text-sm">
      <p className="font-semibold">
        계산 상태: {evidence.status.name}
        <span className="block text-xs font-normal text-muted-fg">
          {evidence.status.description}
        </span>
      </p>
      {evidence.reasons.length > 0 && (
        <ul aria-label="계산 상태 사유" className="list-disc space-y-1 pl-5">
          {evidence.reasons.map((reason) => (
            <li key={reason.code}>
              <span className="font-medium">{reason.name}</span>
              <span className="text-muted-fg"> — {reason.description}</span>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

const RANKING_COLUMNS = [
  '순번',
  '상품',
  '상품 순매출',
  '상품 원가',
  '포장비',
  '결제 수수료',
  '공헌이익',
  '상태',
] as const;

function RankingTable({
  title,
  note,
  rows,
  emptyMessage,
}: {
  title: string;
  note: string;
  rows: RankedProduct[];
  emptyMessage: string;
}) {
  return (
    <div className="overflow-x-auto">
      <table className="w-full min-w-[56rem] text-left text-sm">
        <caption className="pb-2 text-left font-semibold">
          {title}
          <span className="mt-1 block text-xs font-normal text-muted-fg">{note}</span>
        </caption>
        <thead className="text-muted-fg">
          <tr>
            {RANKING_COLUMNS.map((column) => (
              <th key={column} scope="col" className="px-3 py-2 font-medium whitespace-nowrap">
                {column}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.length === 0 && (
            <tr className="border-t border-border">
              <td colSpan={RANKING_COLUMNS.length} className="px-3 py-2 text-muted-fg">
                {emptyMessage}
              </td>
            </tr>
          )}
          {rows.map(({ rank, productId, totals }) => (
            <tr key={`${rank}-${productId}`} className="border-t border-border align-top">
              <td className="px-3 py-2 tabular-nums">{rank}</td>
              <th scope="row" className="px-3 py-2 font-medium">
                <Link
                  href={productDetailHref(productId)}
                  aria-label={`상품 ${productId} 상세 보기`}
                  className="underline underline-offset-4 [overflow-wrap:anywhere]"
                >
                  상품 {productId}
                </Link>
              </th>
              <td className="px-3 py-2 tabular-nums">{money(totals.merchandiseNetSales)}</td>
              <td className="px-3 py-2 tabular-nums">{money(totals.knownGoodsCost)}</td>
              <td className="px-3 py-2 tabular-nums">{money(totals.knownPackagingCost)}</td>
              <td className="px-3 py-2">
                <span className="tabular-nums">{money(totals.knownNetPaymentFee)}</span>
                <RefundNote fee={totals.knownNetPaymentFee} />
              </td>
              <td className="px-3 py-2">
                <MarginAmount evidence={totals} />
              </td>
              <td className="px-3 py-2">
                <StatusBadge evidence={totals} />
                <span className="sr-only"> {totals.status.description}</span>
                {totals.reasons.length > 0 && (
                  <ul aria-label="사유" className="mt-1 min-w-48 space-y-1 text-xs">
                    {totals.reasons.map((reason) => (
                      <li key={reason.code}>
                        <span className="font-medium">{reason.name}</span>
                        <span className="text-muted-fg"> — {reason.description}</span>
                      </li>
                    ))}
                  </ul>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
