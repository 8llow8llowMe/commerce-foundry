'use client';

import type { PageResponse } from '@cf/api-client';
import { Button } from '@cf/ui';
import Link from 'next/link';
import { Fragment, useEffect, useId, useRef, useState, type ReactNode, type Ref } from 'react';
import { formatAdminMoney } from '@/lib/admin-money';
import { periodDays } from '@/lib/analytics/period';
import { formatJobTime } from '@/lib/job/format';
import {
  readPayoutSchedule,
  type SettlementDay,
  type SettlementMismatch,
} from '@/lib/settlement/model';
import { MAX_MISMATCH_PAGE, settlementHref, type SettlementQuery } from '@/lib/settlement/query';
import { isOpenMismatch, RESOLVE_LEAVE } from '@/lib/settlement/resolve';
import { leavesScreen } from '@/components/store/StoreNavigationParts';
import { MismatchResolvePanel } from './MismatchResolvePanel';

const dayHeaders = [
  '매출일 (KST)',
  '수집·대사 실행 상태',
  '거래 수',
  'PG 금액',
  '수수료',
  'PG 지급 금액',
  'PG 지급 예정일',
  '미해결 불일치',
  '마지막 PG 수집 성공 (KST)',
  '마지막 대사 완료 (KST)',
];
const mismatchHeaders = [
  '처음 발견한 매출일 (KST)',
  '결제키',
  '결제 ID',
  '유형',
  '불일치 처리 상태',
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
    <Table caption="일별 정산 요약" headers={dayHeaders} scrollLabel="일별 정산 표">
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
                    {row.collectedAt ? (
                      <>
                        <span>{formatAdminMoney(row.payOutTotal)}</span>
                        <span className="block text-xs text-muted-fg">마지막 수집 성공분</span>
                      </>
                    ) : (
                      <span className="text-muted-fg">수집 성공 기록 없음</span>
                    )}
                  </td>
                  <td className={cell}>
                    <PayoutSchedule row={row} />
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

function PayoutSchedule({ row }: { row: SettlementDay }) {
  const evidence = readPayoutSchedule(row);
  switch (evidence.kind) {
    case 'uncollected':
      return <span className="text-muted-fg">예정일 미수집</span>;
    case 'countMismatch':
      return (
        <span className="text-muted-fg">
          지급 예정일 표시 불가
          <span className="block text-xs">수집 거래 수 불일치</span>
        </span>
      );
    case 'unavailable':
      return <span className="text-muted-fg">지급 예정일 표시 불가</span>;
    case 'observed':
      return (
        <>
          {evidence.dates.map((date) => (
            <time key={date} dateTime={date} className="block whitespace-nowrap">
              {date}
            </time>
          ))}
          {row.itemCount === 0 && <span className="text-muted-fg">수집 거래 0건</span>}
          {evidence.undatedItemCount > 0 && (
            <span className="text-muted-fg">예정일 없는 거래 {evidence.undatedItemCount}건</span>
          )}
        </>
      );
  }
}

/**
 * 대사 불일치 목록. 정산 쓰기 권한(`canManage`)이 false 가 아니면 맨 끝에 '처리' 열을 두고 미해결 행에만 '직접 해소' 버튼을 둔다 —
 * 역할을 모르면(null) 숨기지 않고 서버 403 에 맡긴다. 버튼을 누르면 그 행 바로 아래에 해소 패널을 연다(한 번에 하나).
 * 패널이 보내는 중이면 다른 행으로 바꾸지 않는다 — 앞선 요청의 결과가 새 패널을 닫거나 실패 안내가 사라지지 않게 한다.
 */
export function MismatchRows({
  page,
  query,
  canManage,
  onOpen,
  onResolved,
  onReload,
}: {
  page: PageResponse<SettlementMismatch>;
  query: SettlementQuery;
  /** 정산 쓰기 권한(`canManageSettlement`). null 은 역할을 모름 */
  canManage: boolean | null;
  /** 해소 패널을 열 때 — 앞선 결과 알림을 지운다 */
  onOpen: () => void;
  onResolved: (resolved: SettlementMismatch) => void;
  onReload: () => void;
}) {
  const [openId, setOpenId] = useState<string | null>(null);
  const panelId = useId();
  /** 패널이 보내는 중 — 버튼 표시용 상태와, 상태 반영 전 클릭도 막는 ref */
  const [sending, setSending] = useState(false);
  const sendingRef = useRef(false);
  const onSendingChange = (value: boolean) => {
    sendingRef.current = value;
    setSending(value);
  };
  /** 패널을 닫은 뒤 포커스를 돌려줄 행의 버튼 */
  const pendingFocus = useRef<string | null>(null);
  const tableRef = useRef<HTMLDivElement>(null);
  const manageable = canManage !== false;
  const headers = manageable ? [...mismatchHeaders, '처리'] : mismatchHeaders;
  // 다시 읽은 목록에서 행이 사라졌거나 해결됐으면 패널을 그리지 않는다
  const openRow = page.contents.find((row) => row.mismatchId === openId && isOpenMismatch(row));

  useEffect(() => {
    const key = pendingFocus.current;
    if (!key) return;
    pendingFocus.current = null;
    tableRef.current?.querySelector<HTMLElement>(`[data-resolve="${key}"]`)?.focus();
  });

  // 보내는 중에 화면을 떠나면 서버는 처리해도 결과 안내가 사라진다 — 조회 조건 제출 · 페이지 이동 · 메뉴 같은 앱 안 링크는 묻고,
  // 창 닫기 · 새로 고침은 beforeunload 로 묻는다(SizeChartBatch 와 같은 방식). 새 탭으로 여는 링크와 브라우저 뒤로 가기는 막지 않는다
  useEffect(() => {
    if (!sending) return;
    /** 조회 조건 제출을 이미 확인했다 — 이어지는 문서 이동에서 다시 묻지 않는다 */
    let confirmed = false;
    const warn = (event: BeforeUnloadEvent) => {
      if (!confirmed) event.preventDefault();
    };
    const confirmLink = (event: MouseEvent) => {
      if (event.defaultPrevented || event.button !== 0 || !(event.target instanceof Element))
        return;
      const anchor = event.target.closest('a[href]');
      if (!(anchor instanceof HTMLAnchorElement)) return;
      const modified = event.metaKey || event.ctrlKey || event.shiftKey || event.altKey;
      if (!leavesScreen(anchor, window.location, modified)) return;
      if (!window.confirm(RESOLVE_LEAVE)) event.preventDefault();
    };
    const confirmSubmit = (event: SubmitEvent) => {
      if (event.defaultPrevented) return;
      if (window.confirm(RESOLVE_LEAVE)) confirmed = true;
      else event.preventDefault();
    };
    window.addEventListener('beforeunload', warn);
    document.addEventListener('click', confirmLink, true);
    document.addEventListener('submit', confirmSubmit, true);
    return () => {
      window.removeEventListener('beforeunload', warn);
      document.removeEventListener('click', confirmLink, true);
      document.removeEventListener('submit', confirmSubmit, true);
    };
  }, [sending]);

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
        <Table caption="대사 불일치 목록" headers={headers} containerRef={tableRef}>
          {page.contents.map((row) => (
            <Fragment key={row.mismatchId}>
              <tr className="border-t border-border">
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
                {manageable && (
                  <td className={cell}>
                    {isOpenMismatch(row) ? (
                      <Button
                        variant="secondary"
                        data-resolve={row.mismatchId}
                        aria-expanded={openRow === row}
                        aria-controls={openRow === row ? panelId : undefined}
                        aria-disabled={sending || undefined}
                        aria-label={`직접 해소 — ${row.soldDate} ${row.type.name}, 우리 기록 ${formatAdminMoney(row.expected)}, PG ${formatAdminMoney(row.actual)}`}
                        className="aria-disabled:cursor-not-allowed aria-disabled:opacity-50"
                        onClick={() => {
                          if (sendingRef.current) return;
                          setOpenId(row.mismatchId);
                          onOpen();
                        }}
                      >
                        직접 해소
                      </Button>
                    ) : (
                      dash
                    )}
                  </td>
                )}
              </tr>
              {openRow === row && (
                <MismatchResolvePanel
                  key={row.mismatchId}
                  id={panelId}
                  row={row}
                  colSpan={headers.length}
                  onSendingChange={onSendingChange}
                  onCancel={() => {
                    setOpenId(null);
                    pendingFocus.current = row.mismatchId;
                  }}
                  onResolved={(resolved) => {
                    setOpenId(null);
                    onResolved(resolved);
                  }}
                  onReload={onReload}
                />
              )}
            </Fragment>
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
  containerRef,
  scrollLabel,
  children,
}: {
  caption: string;
  headers: string[];
  containerRef?: Ref<HTMLDivElement>;
  scrollLabel?: string;
  children: ReactNode;
}) {
  return (
    <div
      ref={containerRef}
      role={scrollLabel ? 'region' : undefined}
      aria-label={scrollLabel}
      tabIndex={scrollLabel ? 0 : undefined}
      className={
        scrollLabel
          ? 'mt-3 overflow-x-auto focus-visible:outline-2 focus-visible:outline-primary'
          : 'mt-3 overflow-x-auto'
      }
    >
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
