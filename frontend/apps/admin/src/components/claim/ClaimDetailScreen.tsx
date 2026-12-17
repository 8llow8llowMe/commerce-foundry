'use client';

import { ApiError, apiFetch } from '@cf/api-client';
import { Button } from '@cf/ui';
import Link from 'next/link';
import { useCallback, useEffect, useRef, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import { accessDeniedOf, LOAD_FAILED, type AccessDenied } from '@/lib/api-errors';
import { adminClaimPath, type ClaimDetail } from '@/lib/claim/types';
import { DEFAULT_QUERY, paymentsHref } from '@/lib/payment/query';
import { ClaimMutationContext, useClaimMutationLock } from './claim-mutation';
import { ClaimDetailView } from './ClaimDetailView';
import { ClaimOrderSettlement } from './ClaimOrderSettlement';
import { ClaimRecovery } from './ClaimRecovery';
import { ClaimReturnDecision } from './ClaimReturnDecision';

type Status =
  | { kind: 'loading' }
  | { kind: 'denied'; denied: AccessDenied }
  | { kind: 'notFound' }
  | { kind: 'loadFailed' }
  | { kind: 'ready'; claim: ClaimDetail };

/**
 * 어드민 클레임 상세(#30 · BE #574 · #680 · #686) — `GET /api/v1/admin/claims/{claimId}`.
 * 반품은 승인 · 거절과 승인 · 거절 내용(`ClaimReturnDecision`, #17 B2c-2), 결제 후 취소 접수는 처리 상황과 "다시 시도" ·
 * 대표 관리자의 환불 완료 확정 · 재고 복원 없이 종결(`ClaimRecovery`)을 함께 보인다. 주문 상태가 맞지 않아 멈춘 취소는
 * 대표의 주문 정리(`ClaimOrderSettlement`, #695)를 그 아래에 둔다.
 * 없는 클레임(404 `ORDER_032`)과 형식이 틀린 아이디(400 `ORDER_166`)는 없는 클레임으로 안내한다.
 */
export function ClaimDetailScreen({
  claimId,
  canSettle = null,
  showPayments = false,
  canManageOrders = null,
}: {
  claimId: string;
  /** 정산 쓰기 권한(서버 컴포넌트가 access 쿠키의 역할로 정한다, #237). null 은 역할을 모름 */
  canSettle?: boolean | null;
  showPayments?: boolean;
  /** 주문 쓰기 권한 — 반품 승인 · 거절 · 다시 시도 버튼을 거른다. null 은 역할을 모름 */
  canManageOrders?: boolean | null;
}) {
  const [status, setStatus] = useState<Status>({ kind: 'loading' });
  /** 마지막으로 보낸 읽기 — 늦게 온 이전 응답(다시 불러오기 연타)이 최신을 덮지 않게 */
  const latest = useRef(0);
  const focusNextLoadError = useRef(false);
  const focusLoadError = useCallback((element: HTMLDivElement | null) => {
    if (element && focusNextLoadError.current) {
      focusNextLoadError.current = false;
      element.focus();
    }
  }, []);
  // 쓰기와 실패 후 재조회가 끝날 때까지 다른 결정도 같은 클레임에 보낼 수 없다.
  const mutation = useClaimMutationLock();

  // 상태는 응답 콜백에서만 바꾼다 — 마운트 effect 가 부른다
  const load = useCallback(
    (focusFailure = false) => {
      const request = ++latest.current;
      return apiFetch<ClaimDetail>(adminClaimPath(claimId), { cache: 'no-store' }).then(
        (claim) => {
          if (request !== latest.current) return;
          setStatus({ kind: 'ready', claim });
          return claim;
        },
        (cause: unknown) => {
          if (request !== latest.current) return;
          focusNextLoadError.current = focusFailure;
          const denied = accessDeniedOf(cause);
          if (denied) setStatus({ kind: 'denied', denied });
          else if (cause instanceof ApiError && (cause.kind === 'notFound' || cause.status === 400))
            setStatus({ kind: 'notFound' });
          else setStatus({ kind: 'loadFailed' });
        },
      );
    },
    [claimId],
  );

  useEffect(() => {
    void load();
  }, [load]);

  return (
    <div className="flex max-w-4xl flex-col gap-6">
      <div className="flex flex-col gap-1">
        <Link href="/claims" className="text-sm text-muted-fg underline underline-offset-4">
          클레임 목록
        </Link>
        <h1 className="text-xl font-semibold">클레임 상세</h1>
        {status.kind === 'ready' && (
          <p className="text-sm text-muted-fg">클레임 {status.claim.claimId}</p>
        )}
      </div>

      {status.kind === 'loading' && <p className="text-sm text-muted-fg">불러오는 중…</p>}
      {status.kind === 'denied' && (
        <div ref={focusLoadError} tabIndex={-1}>
          <AccessNotice denied={status.denied} />
        </div>
      )}
      {status.kind === 'notFound' && (
        <div
          ref={focusLoadError}
          tabIndex={-1}
          role="status"
          className="flex max-w-xl flex-col gap-3 rounded-md bg-muted px-5 py-6"
        >
          <p className="font-medium">없는 클레임입니다.</p>
          <p className="text-sm text-muted-fg">
            주소가 맞는지 확인하거나 클레임 목록에서 다시 찾아 주세요.
          </p>
        </div>
      )}
      {status.kind === 'loadFailed' && (
        <div ref={focusLoadError} tabIndex={-1} role="alert" className="flex items-center gap-4">
          <p className="text-sm text-danger">{LOAD_FAILED}</p>
          <Button
            variant="secondary"
            onClick={() => {
              setStatus({ kind: 'loading' });
              void load(true);
            }}
          >
            다시 불러오기
          </Button>
        </div>
      )}
      {status.kind === 'ready' && (
        <ClaimMutationContext.Provider value={mutation}>
          <ClaimDetailView claim={status.claim} />
          {showPayments && status.claim.status.code === 'REFUND_FAILED' && (
            <Link
              href={paymentsHref({ ...DEFAULT_QUERY, orderId: status.claim.orderId })}
              className="self-start text-sm underline underline-offset-4"
            >
              이 주문의 결제 기록 보기
            </Link>
          )}
          {/* 다시 읽기는 '불러오는 중' 으로 바꾸지 않는다 — 반품 결정 · 처리 상황 칸의 결과 문구가 남게 */}
          <ClaimReturnDecision
            claim={status.claim}
            canManage={canManageOrders}
            onUpdated={(claim) => {
              ++latest.current;
              setStatus({ kind: 'ready', claim });
            }}
            onReload={load}
          />
          <ClaimRecovery
            claim={status.claim}
            canSettle={canSettle}
            canManageOrders={canManageOrders}
            onUpdated={(claim) => {
              ++latest.current;
              setStatus({ kind: 'ready', claim });
            }}
            onReload={() => load(true)}
          />
          <ClaimOrderSettlement
            claim={status.claim}
            canSettle={canSettle}
            onUpdated={(claim) => {
              ++latest.current;
              setStatus({ kind: 'ready', claim });
            }}
            onReload={() => load(true)}
          />
        </ClaimMutationContext.Provider>
      )}
    </div>
  );
}
