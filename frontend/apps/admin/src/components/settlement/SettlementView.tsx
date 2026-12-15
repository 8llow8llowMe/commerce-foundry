'use client';

import { Button } from '@cf/ui';
import Link from 'next/link';
import { useEffect, useRef, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { LOAD_FAILED } from '@/lib/api-errors';
import { useReportRead } from '@/lib/sales-report/use-report-read';
import { isMismatchPage, isSettlementDays } from '@/lib/settlement/model';
import {
  MISMATCH_STATUSES,
  MISMATCH_TYPES,
  SETTLEMENT_HREF,
  settlementDaysPath,
  settlementHref,
  settlementMismatchesPath,
  settlementPeriodError,
  type SettlementQuery,
} from '@/lib/settlement/query';
import { RESOLVE_DONE } from '@/lib/settlement/resolve';
import { SettlementReconcileRequest } from './SettlementReconcileRequest';
import { MismatchRows, SettlementDayRows } from './SettlementRows';

const input = 'rounded-md border border-border bg-bg px-2 py-1.5 text-fg';

export function SettlementView({
  query,
  latestDate,
  canManage,
}: {
  query: SettlementQuery;
  latestDate: string;
  /** 정산 쓰기 권한(`canManageSettlement`) — 불일치 직접 해소 버튼을 거른다. null 은 역할을 모름(숨기지 않는다) */
  canManage: boolean | null;
}) {
  const error = settlementPeriodError(query, latestDate);
  return (
    <div className="flex max-w-7xl flex-col gap-6">
      <h1 className="text-xl font-semibold">정산 조회</h1>
      <form action={SETTLEMENT_HREF} method="get" className="space-y-3" aria-label="정산 조회 조건">
        <p className="text-sm text-muted-fg">
          매출일 기준으로 시작일과 종료일을 포함해 조회합니다. 한국 시간 기준 어제까지 최대 92일을
          선택할 수 있습니다.
        </p>
        <div className="flex flex-wrap items-end gap-3">
          <label className="grid gap-1 text-sm">
            시작일
            <input
              key={query.from}
              type="date"
              name="from"
              max={latestDate}
              required
              defaultValue={query.from}
              className={input}
            />
          </label>
          <label className="grid gap-1 text-sm">
            종료일
            <input
              key={query.to}
              type="date"
              name="to"
              max={latestDate}
              required
              defaultValue={query.to}
              className={input}
            />
          </label>
          <label className="grid gap-1 text-sm">
            불일치 처리 상태
            <select key={query.status} name="status" defaultValue={query.status} className={input}>
              <option value="">전체 상태</option>
              {Object.entries(MISMATCH_STATUSES).map(([code, name]) => (
                <option key={code} value={code}>
                  {name}
                </option>
              ))}
            </select>
          </label>
          <label className="grid gap-1 text-sm">
            불일치 종류
            <select key={query.type} name="type" defaultValue={query.type} className={input}>
              <option value="">전체 종류</option>
              {Object.entries(MISMATCH_TYPES).map(([code, name]) => (
                <option key={code} value={code}>
                  {name}
                </option>
              ))}
            </select>
          </label>
          <Button type="submit">조회</Button>
        </div>
      </form>
      {error ? (
        <p role="alert" className="text-sm text-danger">
          {error}
        </p>
      ) : (
        <SettlementResults query={query} latestDate={latestDate} canManage={canManage} />
      )}
    </div>
  );
}

function SettlementResults({
  query,
  latestDate,
  canManage,
}: {
  query: SettlementQuery;
  latestDate: string;
  canManage: boolean | null;
}) {
  const mismatchesPath = settlementMismatchesPath(query);
  const days = useReportRead(settlementDaysPath(query));
  const mismatches = useReportRead(mismatchesPath);
  /** 해소 결과 알림 — 조건을 바꾸면(목록 경로가 바뀌면) 보이지 않는다 */
  const [notice, setNotice] = useState<{ path: string; message: string } | null>(null);
  const noticeRef = useRef<HTMLParagraphElement>(null);
  /** 목록을 다시 읽으면 패널 · 버튼이 사라진다 — 포커스가 body 로 빠지지 않게 이 제목으로 옮긴다 */
  const mismatchHeadingRef = useRef<HTMLHeadingElement>(null);
  const shownNotice = notice?.path === mismatchesPath ? notice.message : null;

  useEffect(() => {
    if (notice) noticeRef.current?.focus();
  }, [notice]);

  const denied = [days.state, mismatches.state].find((state) => state?.kind === 'denied');
  if (denied?.kind === 'denied') return <AccessNotice denied={denied.denied} />;
  const mismatchPage =
    mismatches.state?.kind === 'ready' && isMismatchPage(mismatches.state.data)
      ? mismatches.state.data
      : null;

  // 해소 · 어긋남 뒤에는 불일치 목록과 매출일 요약(미해결 불일치 건수)을 함께 다시 읽는다
  const reloadBoth = () => {
    days.reload();
    mismatches.reload();
  };

  return (
    <>
      <details className="rounded-md border border-border p-4 text-sm">
        <summary className="cursor-pointer font-medium">정산 조회 가이드</summary>
        <ul className="mt-3 list-disc space-y-2 pl-5 text-muted-fg">
          <li>
            위의 매출일 기간을 두 결과에 적용합니다. 처리 상태와 종류는 “대사 불일치” 목록만
            거릅니다. 불일치는 처음 발견한 대사의 매출일로 찾으세요.
          </li>
          <li>
            “일별 정산 요약”의 PG 지급 금액은 마지막 수집 성공분입니다. 실제 입금은 수취 계좌 거래
            내역과 대조하세요.
          </li>
          <li>
            대표 관리자의 “직접 해소”는 미해결 불일치 기록을 변경합니다. 조회 중이거나 근거가
            불확실하면 확인에서 멈추세요. 직접 확인한 사유를 저장했다면 “대사 불일치”의 “해결”
            상태에서 결과를 확인하세요.
          </li>
          <li>
            대표 관리자는 맨 아래 “대사 다시 실행”에서 최근 90일 안의 지난 매출일 대사를 다시 요청할
            수 있습니다. 진행과 결과는 작업 화면에서 확인합니다.
          </li>
        </ul>
      </details>
      <section aria-labelledby="settlement-days" aria-describedby="settlement-days-source">
        <h2 id="settlement-days" className="text-lg font-semibold">
          일별 정산 요약
        </h2>
        <p id="settlement-days-source" className="mt-1 text-sm text-muted-fg">
          PG 지급 금액은 매출일별 마지막 수집 성공분의 합계입니다. 매출일(거래 집계 기준일)과 마지막
          PG 수집 성공 시각(자료를 가져온 시각)은 한국 시간(KST)으로 표시합니다. PG 지급 예정일은
          마지막 수집 성공분의 토스페이먼츠 정산 자료에서 가져오며 매출일 조회 기간 밖의 날짜도
          표시합니다. 실제 입금 여부·시각·금액은 수취 계좌 거래 내역에서 확인합니다. 나머지
          수집·대사 항목은 기록이 없으면 —로 표시합니다.
        </p>
        {!days.state ? (
          <Loading />
        ) : days.state.kind === 'ready' && isSettlementDays(days.state.data) ? (
          <SettlementDayRows days={days.state.data} query={query} />
        ) : (
          <Failed retry={days.reload} message="PG 지급 관측 정보를 조회하지 못했습니다." />
        )}
        {mismatchPage && (
          <p className="mt-3 text-sm">
            <Link
              href={`${settlementHref({ ...query, status: 'OPEN', type: '', page: 0 })}#settlement-mismatches`}
              prefetch={false}
              className="underline underline-offset-4"
            >
              미해결 대사 불일치 보기
            </Link>
          </p>
        )}
      </section>
      <section aria-labelledby="settlement-mismatches">
        <h2
          id="settlement-mismatches"
          ref={mismatchHeadingRef}
          tabIndex={-1}
          className="text-lg font-semibold"
        >
          대사 불일치
        </h2>
        <p className="mt-1 text-sm text-muted-fg">기간은 처음 발견한 대사의 매출일에 적용됩니다.</p>
        {shownNotice && (
          <p ref={noticeRef} role="status" tabIndex={-1} className="mt-3 text-sm">
            {shownNotice}
          </p>
        )}
        {!mismatches.state ? (
          <Loading />
        ) : mismatchPage ? (
          <MismatchRows
            page={mismatchPage}
            query={query}
            canManage={canManage}
            onOpen={() => setNotice(null)}
            onResolved={() => {
              setNotice({ path: mismatchesPath, message: RESOLVE_DONE });
              reloadBoth();
            }}
            onReload={() => {
              mismatchHeadingRef.current?.focus();
              setNotice(null);
              reloadBoth();
            }}
          />
        ) : (
          <Failed retry={mismatches.reload} />
        )}
      </section>
      <SettlementReconcileRequest
        key={`${query.from}:${query.to}`}
        initialPeriod={query}
        latestDate={latestDate}
        canManage={canManage}
      />
    </>
  );
}

function Loading() {
  return (
    <p role="status" className="mt-3 text-sm text-muted-fg">
      불러오는 중…
    </p>
  );
}

function Failed({ retry, message = LOAD_FAILED }: { retry: () => void; message?: string }) {
  return (
    <div role="alert" className="mt-3 flex flex-wrap items-center gap-3 text-sm">
      <p className="text-danger">{message}</p>
      <Button variant="secondary" onClick={retry}>
        다시 조회
      </Button>
    </div>
  );
}
