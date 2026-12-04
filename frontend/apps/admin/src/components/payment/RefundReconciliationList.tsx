'use client';

import { apiFetch, type PageResponse } from '@cf/api-client';
import { Button } from '@cf/ui';
import Link from 'next/link';
import { useEffect, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import {
  refundReconciliationsApiPath,
  refundReconciliationsHref,
  type RefundReconciliationItem,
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
 * 페이지는 주소(`page`)가 정본이다.
 */
export function RefundReconciliationList({ page }: { page: number }) {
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
          수동 환불 확정으로 결제 기록에는 환불이 남았지만 클레임이나 주문이 아직 맞춰지지 않은 건을
          모았습니다. 서버가 마지막으로 확인해 저장한 결과이며, 이 화면은 아무것도 고치지 않습니다.
        </p>
        <p className="mt-2 text-sm text-muted-fg">
          클레임 아이디를 눌러 상세에서 처리 상황을 확인하고, 실제로 돈이 나갔는지는 결제사 관리
          화면과 송금 내역에서 대조해 주세요. 연결 확인이 필요한 건은 클레임을 찾지 못한 것이라
          상세로 연결하지 않습니다.
        </p>
        <p className="mt-2 text-sm text-muted-fg">
          클레임이 환불 완료나 종결로 맞춰지면 서버가 다시 확인할 때 목록에서 빠집니다. 거절한
          취소에 남은 환불 기록은 서버가 지우지 않아 목록에 계속 남습니다. 얼마나 최근 결과인지는
          마지막 확인 시각으로 봅니다.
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
      {current?.kind === 'ok' &&
        current.data.contents.length === 0 &&
        (current.data.totalElements > 0 ? (
          // 손으로 고친 주소 · 그사이 줄어든 목록 — 건은 있으니 "없다" 고 하지 않고 돌아갈 길을 준다
          <p className="text-sm text-muted-fg">
            이 페이지에는 건이 없습니다.{' '}
            <Link
              href={refundReconciliationsHref(0)}
              className="text-fg underline underline-offset-4"
            >
              첫 페이지로
            </Link>
          </p>
        ) : (
          <p className="text-sm text-muted-fg">
            지금은 맞춰지지 않은 수동 환불이 없습니다. 서버가 아직 확인을 시작하지 않았어도 이렇게
            보일 수 있습니다.
          </p>
        ))}
      {current?.kind === 'ok' && current.data.contents.length > 0 && (
        <>
          <p className="text-sm text-muted-fg" aria-live="polite">
            {current.data.totalElements}건
          </p>
          <RefundReconciliationTable items={current.data.contents} />
          {current.data.totalPages > 1 && (
            <nav aria-label="페이지" className="flex items-center gap-3 text-sm">
              <PageLink page={page - 1} disabled={page === 0}>
                이전
              </PageLink>
              <span>
                {page + 1} / {current.data.totalPages}
              </span>
              <PageLink page={page + 1} disabled={page + 1 >= current.data.totalPages}>
                다음
              </PageLink>
            </nav>
          )}
        </>
      )}
    </div>
  );
}

function PageLink({
  page,
  disabled,
  children,
}: {
  page: number;
  disabled: boolean;
  children: string;
}) {
  if (disabled) return <span className="text-muted-fg">{children}</span>;
  return (
    <Link
      href={refundReconciliationsHref(page)}
      className="rounded-md bg-accent px-3 py-1.5 text-accent-fg hover:opacity-90"
    >
      {children}
    </Link>
  );
}
