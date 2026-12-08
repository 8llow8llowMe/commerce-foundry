'use client';

import { apiFetch, type PageResponse } from '@cf/api-client';
import { Button, cx } from '@cf/ui';
import Link from 'next/link';
import { useEffect, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import {
  isPermanentDivergence,
  refundReconciliationsApiPath,
  refundReconciliationsHref,
  type RefundReconciliationItem,
  type RefundReconciliationView,
} from '@/lib/payment/refund-reconciliation';
import { RefundReconciliationTable } from './RefundReconciliationTable';

/** `reload` — 어느 다시 읽기의 응답인지. "다시 불러오기" 뒤 새 응답을 기다리는 중을 가른다 */
type Loaded =
  | { path: string; reload: number; kind: 'ok'; data: PageResponse<RefundReconciliationItem> }
  | { path: string; reload: number; kind: 'failed' }
  | { path: string; reload: number; kind: 'denied'; denied: AccessDenied };

/**
 * 어드민 수동 환불 대사 목록(#30 · BE #910) — `GET /api/v1/admin/claims/manual-refund-reconciliations`.
 * 조회 전용이다. 서버 조회 실패(503 `ORDER_064`)는 다른 실패와 같이 "다시 불러오기" 로 받는다.
 * 페이지와 현재 페이지의 분류는 주소가 정본이다.
 */
export function RefundReconciliationList({
  page,
  view,
}: {
  page: number;
  view: RefundReconciliationView;
}) {
  const path = refundReconciliationsApiPath(page);
  const [loaded, setLoaded] = useState<Loaded | null>(null);
  const [reload, setReload] = useState(0);

  // 상태는 응답 콜백에서만 바꾼다. 처음 읽는 중은 `loaded.path !== path` 로 그린다(늦게 온 이전 응답은 버린다)
  useEffect(() => {
    let alive = true;
    apiFetch<PageResponse<RefundReconciliationItem>>(path).then(
      (data) => alive && setLoaded({ path, reload, kind: 'ok', data }),
      (cause: unknown) => {
        if (!alive) return;
        const kind = accessDeniedOf(cause);
        setLoaded(
          kind ? { path, reload, kind: 'denied', denied: kind } : { path, reload, kind: 'failed' },
        );
      },
    );
    return () => {
      alive = false;
    };
  }, [path, reload]);

  const current = loaded?.path === path ? loaded : null;
  const refreshing = current !== null && current.reload !== reload;

  return (
    <div className="flex max-w-6xl flex-col gap-6">
      <div className="max-w-3xl">
        <h1 className="text-xl font-semibold">수동 환불 대사</h1>
        <p className="mt-1 text-sm text-muted-fg">
          결제 원장과 클레임·주문 사이에 남은 미해결 관측입니다. 마지막 확인 시각을 보고, 실제 환불
          여부는 결제사 관리 화면과 송금 내역에서 대조해 주세요.
        </p>
      </div>

      {!current && <p className="text-sm text-muted-fg">불러오는 중…</p>}
      {current?.kind === 'denied' && <AccessNotice denied={current.denied} />}
      {current?.kind === 'failed' && (
        <div role="alert" className="flex items-center gap-4">
          <p className="text-sm text-danger">{LOAD_FAILED}</p>
          <Button variant="secondary" disabled={refreshing} onClick={() => setReload((n) => n + 1)}>
            다시 불러오기
          </Button>
        </div>
      )}
      {current?.kind === 'ok' && (
        <>
          <details className="rounded-md border border-border p-4 text-sm">
            <summary className="cursor-pointer font-medium">수동 환불 대사 확인 가이드</summary>
            <ul className="mt-3 list-disc space-y-2 pl-5 text-muted-fg">
              <li>
                “전체 미해결” 건수는 전체 목록 기준입니다. “영구 불일치”는 현재 페이지에만
                적용되므로 다른 페이지는 “이전”과 “다음”으로 확인하세요.
              </li>
              <li>
                행의 사유와 “처음 · 마지막 확인” 시각을 보고, 결제 아이디와 연결이 확인된 클레임 ·
                주문을 대조하세요. “영구 불일치”와 “먼저 확인” 표시가 붙은 건부터 살펴보세요.
              </li>
              <li>
                빈 목록만으로 기록이 일치한다고 판단할 수 없습니다. 이 화면은 관측을 확인하는 읽기
                전용 목록입니다.
              </li>
            </ul>
          </details>
          <QueueResults data={current.data} page={page} view={view} />
        </>
      )}
    </div>
  );
}

const views = [
  { value: 'all', label: '전체 미해결' },
  { value: 'permanent', label: '영구 불일치' },
] as const;

function QueueResults({
  data,
  page,
  view,
}: {
  data: PageResponse<RefundReconciliationItem>;
  page: number;
  view: RefundReconciliationView;
}) {
  if (data.totalElements === 0) {
    return (
      <p className="text-sm text-muted-fg">
        저장된 미해결 관측이 없습니다. 수집이 시작되지 않았거나 중단된 경우에도 비어 있을 수
        있습니다.
      </p>
    );
  }

  if (data.contents.length === 0) {
    return (
      <p className="text-sm text-muted-fg">
        이 페이지에는 건이 없습니다.{' '}
        <Link
          href={refundReconciliationsHref(0, view)}
          className="text-fg underline underline-offset-4"
        >
          첫 페이지로
        </Link>
      </p>
    );
  }

  const items =
    view === 'permanent'
      ? data.contents.filter((item) => isPermanentDivergence(item.reason))
      : data.contents;

  return (
    <>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <p role="status" className="text-sm text-muted-fg">
          전체 미해결 {data.totalElements}건
          {view === 'permanent' && (
            <span className="block">
              {items.length > 0
                ? `이 페이지의 영구 불일치 ${items.length}건`
                : '이 페이지에 영구 불일치 관측이 없습니다.'}
            </span>
          )}
        </p>
        <nav aria-label="현재 페이지 분류" className="flex flex-wrap items-center gap-2 text-sm">
          <span className="text-muted-fg">현재 페이지</span>
          {views.map(({ value, label }) => (
            <Link
              key={value}
              href={refundReconciliationsHref(page, value)}
              aria-current={view === value ? 'page' : undefined}
              className={cx(
                'rounded-md border px-3 py-1.5',
                view === value ? 'border-primary font-semibold' : 'border-border hover:bg-accent',
              )}
            >
              {label}
            </Link>
          ))}
        </nav>
      </div>
      {items.length > 0 && <RefundReconciliationTable items={items} />}
      {data.totalPages > 1 && (
        <nav aria-label="페이지" className="flex items-center gap-3 text-sm">
          <PageLink page={page - 1} disabled={page === 0} view={view}>
            이전
          </PageLink>
          <span>
            {page + 1} / {data.totalPages}
          </span>
          <PageLink page={page + 1} disabled={page + 1 >= data.totalPages} view={view}>
            다음
          </PageLink>
        </nav>
      )}
    </>
  );
}

function PageLink({
  page,
  disabled,
  view,
  children,
}: {
  page: number;
  disabled: boolean;
  view: RefundReconciliationView;
  children: string;
}) {
  if (disabled) return <span className="text-muted-fg">{children}</span>;
  return (
    <Link
      href={refundReconciliationsHref(page, view)}
      className="rounded-md bg-accent px-3 py-1.5 text-accent-fg hover:opacity-90"
    >
      {children}
    </Link>
  );
}
