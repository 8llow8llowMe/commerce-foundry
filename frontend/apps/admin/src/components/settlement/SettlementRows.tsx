import type { PageResponse } from '@cf/api-client';
import Link from 'next/link';
import type { ReactNode } from 'react';
import { formatAdminMoney } from '@/lib/admin-money';
import { periodDays } from '@/lib/analytics/period';
import { formatJobTime } from '@/lib/job/format';
import type { SettlementDay, SettlementMismatch } from '@/lib/settlement/model';
import { MAX_MISMATCH_PAGE, settlementHref, type SettlementQuery } from '@/lib/settlement/query';

const dayHeaders = [
  '매출일 (KST)',
  '상태',
  '거래 수',
  'PG 금액',
  '수수료',
  '지급 금액',
  '미해결 불일치',
  '마지막 수집 (KST)',
  '마지막 대사 (KST)',
];
const mismatchHeaders = [
  '처음 발견한 매출일 (KST)',
  '결제키',
  '결제 ID',
  '유형',
  '처리 상태',
  '결제 기록 금액',
  'PG 금액',
  '마지막 발견 (KST)',
  '해소 방법',
  '해소 시각 (KST)',
  '해소 사유',
];
const cell = 'px-3 py-2 align-top';
const dash = '—';

export function SettlementDayRows({
  days,
  query,
}: {
  days: SettlementDay[];
  query: SettlementQuery;
}) {
  if (days.length === 0)
    return (
      <p role="status" className="mt-3 text-sm text-muted-fg">
        조회 기간에 수집된 정산 기록이 없습니다. 미수집 상태입니다.
      </p>
    );
  const byDate = new Map(days.map((row) => [row.soldDate, row]));
  return (
    <Table caption="일별 정산 요약" headers={dayHeaders}>
      {periodDays(query)
        .reverse()
        .map((date) => {
          const row = byDate.get(date);
          return (
            <tr key={date} className="border-t border-border">
              <th scope="row" className={cell}>
                {date}
              </th>
              {row ? (
                <>
                  <td className={cell}>{row.status.name}</td>
                  <td className={cell}>{row.collectedAt ? row.itemCount : '—'}</td>
                  <td className={cell}>
                    {row.collectedAt ? formatAdminMoney(row.pgAmountTotal) : '—'}
                  </td>
                  <td className={cell}>{row.collectedAt ? formatAdminMoney(row.feeTotal) : '—'}</td>
                  <td className={cell}>
                    {row.collectedAt ? formatAdminMoney(row.payOutTotal) : '—'}
                  </td>
                  <td className={cell}>{row.reconciledAt ? row.mismatchCount : '—'}</td>
                  <td className={cell}>
                    <Time value={row.collectedAt} />
                  </td>
                  <td className={cell}>
                    <Time value={row.reconciledAt} />
                  </td>
                </>
              ) : (
                <td colSpan={dayHeaders.length - 1} className={cell}>
                  미수집
                </td>
              )}
            </tr>
          );
        })}
    </Table>
  );
}

export function MismatchRows({
  page,
  query,
}: {
  page: PageResponse<SettlementMismatch>;
  query: SettlementQuery;
}) {
  return (
    <>
      <p className="mt-2 text-sm text-muted-fg">전체 {page.totalElements}건</p>
      {page.contents.length === 0 ? (
        <p role="status" className="mt-3 text-sm text-muted-fg">
          {page.totalElements > 0
            ? '이 페이지에 표시할 불일치가 없습니다.'
            : '조회 조건에 맞는 불일치가 없습니다.'}
        </p>
      ) : (
        <Table caption="대사 불일치 목록" headers={mismatchHeaders}>
          {page.contents.map((row) => (
            <tr key={row.mismatchId} className="border-t border-border">
              <th scope="row" className={cell}>
                {row.soldDate}
              </th>
              <td className={cell}>{row.paymentKey ?? dash}</td>
              <td className={cell}>{row.paymentId ?? dash}</td>
              <td className={cell}>{row.type.name}</td>
              <td className={cell}>{row.status.name}</td>
              <td className={cell}>{formatAdminMoney(row.expected)}</td>
              <td className={cell}>{formatAdminMoney(row.actual)}</td>
              <td className={cell}>
                <Time value={row.detectedAt} />
              </td>
              <td className={cell}>{row.resolution?.name ?? dash}</td>
              <td className={cell}>
                <Time value={row.resolvedAt} />
              </td>
              <td className={`${cell} min-w-32 max-w-72 whitespace-pre-wrap wrap-anywhere`}>
                {row.resolutionNote ?? dash}
              </td>
            </tr>
          ))}
        </Table>
      )}
      {(page.totalPages > 1 || page.page > 0) && (
        <nav aria-label="불일치 목록 페이지" className="mt-3 flex items-center gap-4 text-sm">
          {page.page > 0 && (
            <Link href={settlementHref({ ...query, page: page.page - 1 })} className="underline">
              이전
            </Link>
          )}
          <span>{page.page + 1}페이지</span>
          {page.page < MAX_MISMATCH_PAGE && page.page + 1 < page.totalPages && (
            <Link href={settlementHref({ ...query, page: page.page + 1 })} className="underline">
              다음
            </Link>
          )}
          {page.page >= page.totalPages && page.page > 0 && (
            <Link href={settlementHref({ ...query, page: 0 })} className="underline">
              첫 페이지로
            </Link>
          )}
        </nav>
      )}
    </>
  );
}

function Table({
  caption,
  headers,
  children,
}: {
  caption: string;
  headers: string[];
  children: ReactNode;
}) {
  return (
    <div className="mt-3 overflow-x-auto">
      <table className="w-full min-w-max text-left text-sm">
        <caption className="sr-only">{caption}</caption>
        <thead className="text-muted-fg">
          <tr>
            {headers.map((label) => (
              <th key={label} scope="col" className={cell}>
                {label}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>{children}</tbody>
      </table>
    </div>
  );
}

function Time({ value }: { value: string | null }) {
  return value === null ? dash : <time dateTime={value}>{formatJobTime(value)}</time>;
}
