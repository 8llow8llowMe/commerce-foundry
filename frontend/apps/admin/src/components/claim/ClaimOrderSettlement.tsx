'use client';

import { apiFetch } from '@cf/api-client';
import { Button, FieldError } from '@cf/ui';
import { useEffect, useId, useRef, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import type { AccessDenied } from '@/lib/api-errors';
import { DECISION_REASON_MAX, decisionReasonError } from '@/lib/claim/decision';
import {
  ORDER_SETTLEMENT_DONE,
  ORDER_SETTLEMENT_DONE_RESTOCK,
  ORDER_SETTLEMENT_LABEL,
  ORDER_SETTLEMENT_MATCH_UNCONFIRMED,
  ORDER_SETTLEMENT_NO_PG_REFUND,
  ORDER_SETTLEMENT_OWNER_ONLY,
  ORDER_SETTLEMENT_PARTIAL_RETURN_CAP,
  ORDER_SETTLEMENT_RECORDED,
  ORDER_SETTLEMENT_RESTOCK_UNDECIDED,
  ORDER_SETTLEMENT_SITUATION,
  orderSettlementBody,
  orderSettlementCount,
  orderSettlementExecutable,
  orderSettlementFailure,
  orderSettlementIntro,
  orderSettlementPanel,
  orderSettlementPartialReturnCap,
  orderSettlementPreviewFailure,
  orderSettlementRestockConfirm,
  orderSettlementRestockLabel,
  orderSettlementSubject,
} from '@/lib/claim/order-settlement';
import {
  adminClaimOrderSettlementPath,
  type ClaimDetail,
  type ClaimOrderSettlementPreview,
} from '@/lib/claim/types';
import { refundLabel } from './ClaimTable';
import { useClaimMutation } from './claim-mutation';

type Notice = { tone: 'info' | 'error'; message: string };

type PreviewState =
  | { kind: 'closed' }
  | { kind: 'loading' }
  | { kind: 'ready'; preview: ClaimOrderSettlementPreview }
  | { kind: 'failed'; message: string }
  | { kind: 'denied'; denied: AccessDenied };

const STALE_PREVIEW = '처리 상황이 바뀌었습니다. 미리보기를 다시 불러온 뒤 판단해 주세요.';

/**
 * 어드민 클레임 주문 정리(#695 PR-3 · 반품 PR-4) — 환불은 기록됐는데 주문 상태가 맞지 않아 멈춘 결제 후 취소 · 승인된 반품(`ORDER_STATUS_MISMATCH`)을 대표가 정리한다.
 * 문구는 클레임 유형(`claim.type`)에 맞추고, 재고 복원 여부는 미리보기의 `restoresStock`(서버 판정)만 따른다.
 * 미리보기는 돈 대조 금액을 보이는 정산 조회라 버튼으로 열 때만 부른다. 막힌 이유(`blocker`)가 있으면 실행 버튼을 두지 않는다.
 * 사유 → 한 번 더 확인 → 실행이고, 본문은 미리보기 값을 그대로 보낸다. 같은 상세의 다른 쓰기와 잠금(`useClaimMutation`)을 함께 쓴다.
 * 성공 · 실패 문구는 이 칸에 두고, 정리 뒤 처리 상황이 바뀌어도 문구가 남게 칸을 지운다.
 */
export function ClaimOrderSettlement({
  claim,
  canSettle,
  onUpdated,
  onReload,
}: {
  claim: ClaimDetail;
  /** 정산 권한(`canManageSettlement`, 대표만). null 은 역할을 모름 — 칸을 두고 서버 403 에 맡긴다 */
  canSettle: boolean | null;
  onUpdated: (claim: ClaimDetail) => void;
  onReload: () => Promise<ClaimDetail | void> | void;
}) {
  const id = useId();
  const [state, setState] = useState<PreviewState>({ kind: 'closed' });
  const [draft, setDraft] = useState('');
  const [reasonError, setReasonError] = useState<string | null>(null);
  /** 확인 단계 전체 오류(쓰기 401) — 사유가 틀린 것이 아니라 칸에 붙이지 않는다 */
  const [formError, setFormError] = useState<string | null>(null);
  const [confirming, setConfirming] = useState(false);
  const [sending, setSending] = useState(false);
  const [notice, setNotice] = useState<Notice | null>(null);
  const [denied, setDenied] = useState<'forbidden' | null>(null);
  const mutation = useClaimMutation();
  /** 마지막으로 보낸 미리보기 읽기 — 늦게 온 이전 응답이 최신을 덮지 않게 */
  const latestPreview = useRef(0);
  const pendingFocus = useRef<string | null>(null);
  /**
   * 포커스 요청 번호 — 같은 오류가 되풀이돼 다른 상태가 바뀌지 않아도(빈 사유 두 번) 다시 그려 포커스를 옮기게 한다.
   */
  const [focusRequest, setFocusRequest] = useState(0);
  const rootRef = useRef<HTMLElement>(null);
  const requestFocus = (key: string) => {
    pendingFocus.current = key;
    setFocusRequest((count) => count + 1);
  };

  useEffect(() => {
    const key = pendingFocus.current;
    if (!key) return;
    pendingFocus.current = null;
    const root = rootRef.current;
    (
      root?.querySelector<HTMLElement>(`[data-focus="${key}"]`) ??
      root?.querySelector<HTMLElement>('[data-focus="settlement-notice"]')
    )?.focus();
  }, [focusRequest]);

  const panel = orderSettlementPanel(claim, canSettle);
  const subject = orderSettlementSubject(claim);
  const preview = state.kind === 'ready' ? state.preview : null;
  /** 미리보기와 상세의 버전이 다르다 — 어느 쪽이 새로운지 모르니 다시 불러올 때 상세부터 읽는다 */
  const stale = preview !== null && preview.version !== claim.recovery.version;
  const executable =
    panel === 'panel' && preview !== null && !stale && orderSettlementExecutable(preview);
  if (confirming && !executable && !sending) setConfirming(false);
  if (panel === 'hidden' && !notice && !denied) return null;

  const reasonId = `${id}-reason`;
  const hintId = `${id}-reason-hint`;
  const errorId = `${id}-reason-error`;

  const loadPreview = (focus: boolean) => {
    const request = ++latestPreview.current;
    setState({ kind: 'loading' });
    setConfirming(false);
    return apiFetch<ClaimOrderSettlementPreview>(adminClaimOrderSettlementPath(claim.claimId), {
      cache: 'no-store',
    }).then(
      (loaded) => {
        if (request !== latestPreview.current) return;
        setState({ kind: 'ready', preview: loaded });
        if (focus) requestFocus('settlement-preview');
      },
      (cause: unknown) => {
        if (request !== latestPreview.current) return;
        const failure = orderSettlementPreviewFailure(cause);
        setState(
          failure.kind === 'access'
            ? { kind: 'denied', denied: failure.denied }
            : { kind: 'failed', message: failure.message },
        );
        if (focus) requestFocus('settlement-preview-error');
      },
    );
  };

  const openPreview = () => {
    if (mutation.isLocked()) return;
    setNotice(null);
    setDenied(null);
    setReasonError(null);
    setFormError(null);
    if (!stale) {
      void loadPreview(true);
      return;
    }
    // 미리보기가 상세보다 새로우면 미리보기만 다시 읽어서는 버전이 맞지 않는다 — 실패 뒤 다시 읽기와 같이 상세 → 미리보기 순서로, 잠금을 쥔 채 읽는다
    if (!mutation.start()) return;
    void (async () => {
      try {
        const latest = await onReload();
        if (!latest || latest.claimId !== claim.claimId) return;
        if (latest.recovery.situation.code === ORDER_SETTLEMENT_SITUATION) await loadPreview(true);
      } finally {
        mutation.finish();
      }
    })();
  };

  const openConfirm = () => {
    if (mutation.isLocked() || !executable) return;
    const invalid = decisionReasonError(draft);
    if (invalid) {
      setReasonError(invalid);
      requestFocus('settlement-reason');
      return;
    }
    setReasonError(null);
    setFormError(null);
    setNotice(null);
    setDenied(null);
    setConfirming(true);
    requestFocus('settlement-confirm');
  };

  const send = () => {
    if (mutation.isLocked() || !confirming || !executable || !preview) return;
    const body = orderSettlementBody(preview, draft);
    if (!body) return;
    if (!mutation.start()) return;
    const recordedBefore = orderSettlementCount(claim);
    const restoresStock = preview.restoresStock;
    setSending(true);
    setNotice(null);
    setDenied(null);
    setReasonError(null);
    setFormError(null);
    apiFetch<ClaimDetail>(adminClaimOrderSettlementPath(claim.claimId), {
      method: 'POST',
      json: body,
    })
      .then(
        (updated) => {
          ++latestPreview.current;
          setNotice({
            tone: 'info',
            message: restoresStock ? ORDER_SETTLEMENT_DONE_RESTOCK : ORDER_SETTLEMENT_DONE,
          });
          setDraft('');
          setConfirming(false);
          setState({ kind: 'closed' });
          requestFocus('settlement-notice');
          onUpdated(updated);
        },
        async (cause: unknown) => {
          const failure = orderSettlementFailure(cause);
          if (failure.kind === 'form') {
            // 다시 로그인한 뒤 같은 확인 단계에서 다시 누른다
            setFormError(failure.message);
            requestFocus('settlement-form-error');
            return;
          }
          setConfirming(false);
          if (failure.kind === 'reason') {
            setReasonError(failure.message);
            requestFocus('settlement-reason');
            return;
          }
          if (failure.kind === 'access') {
            setDenied(failure.denied);
            requestFocus('settlement-denied');
            return;
          }
          setNotice({ tone: 'error', message: failure.message });
          requestFocus('settlement-notice');
          if (failure.kind === 'blocked') {
            // 낡은 미리보기("막힌 이유 없음")를 남기지 않는다 — 실행 버튼은 새 미리보기의 막힌 이유를 따른다
            await loadPreview(false);
            return;
          }
          // 다시 읽는 동안에도 잠금을 쥔다 — 낡은 미리보기로 다시 보내지 않게
          const latest = await onReload();
          if (!latest || latest.claimId !== claim.claimId) return;
          if (orderSettlementCount(latest) > recordedBefore) {
            ++latestPreview.current;
            setNotice({ tone: 'info', message: ORDER_SETTLEMENT_RECORDED });
            setDraft('');
            setState({ kind: 'closed' });
            return;
          }
          if (latest.recovery.situation.code === ORDER_SETTLEMENT_SITUATION)
            await loadPreview(false);
        },
      )
      .finally(() => {
        mutation.finish();
        setSending(false);
      });
  };

  return (
    <section
      ref={rootRef}
      aria-labelledby={`${id}-heading`}
      data-tour="claim-order-settlement"
      className="flex flex-col gap-3 rounded-md border border-border p-4"
    >
      <h2 id={`${id}-heading`} className="font-medium">
        {ORDER_SETTLEMENT_LABEL} (대표 관리자)
      </h2>

      {panel === 'ownerOnly' && (
        <p className="text-sm text-muted-fg">{ORDER_SETTLEMENT_OWNER_ONLY}</p>
      )}

      {panel === 'panel' && (
        <>
          <p className="text-sm text-muted-fg">
            {orderSettlementIntro(subject)} {ORDER_SETTLEMENT_NO_PG_REFUND}
          </p>
          <div>
            <Button
              variant="secondary"
              data-focus="settlement-open"
              aria-disabled={mutation.busy || state.kind === 'loading' || undefined}
              onClick={() => {
                if (state.kind === 'loading') return;
                openPreview();
              }}
            >
              {state.kind === 'loading'
                ? '불러오는 중…'
                : state.kind === 'closed'
                  ? '주문 정리 미리보기'
                  : '미리보기 다시 불러오기'}
            </Button>
          </div>

          {state.kind === 'failed' && (
            <p
              role="alert"
              tabIndex={-1}
              data-focus="settlement-preview-error"
              className="text-sm text-danger"
            >
              {state.message}
            </p>
          )}
          {state.kind === 'denied' && (
            <div tabIndex={-1} data-focus="settlement-preview-error">
              <AccessNotice denied={state.denied} />
            </div>
          )}

          {preview && (
            <div className="flex flex-col gap-3">
              <h3 tabIndex={-1} data-focus="settlement-preview" className="text-sm font-medium">
                미리보기
              </h3>
              {stale && (
                <p role="status" className="text-sm text-danger">
                  {STALE_PREVIEW}
                </p>
              )}
              {preview.blocker && (
                <div role="status" className="flex flex-col gap-1 rounded-md bg-muted p-3 text-sm">
                  <p className="font-medium">지금 정리할 수 없습니다 — {preview.blocker.name}</p>
                  <p className="text-muted-fg">{preview.blocker.description}</p>
                </div>
              )}
              <dl className="grid grid-cols-[max-content_1fr] gap-x-6 gap-y-2 text-sm">
                <dt className="text-muted-fg">정리 방법</dt>
                <dd>
                  {preview.action ? (
                    <>
                      <p className="font-medium">{preview.action.name}</p>
                      <p className="text-muted-fg">{preview.action.description}</p>
                    </>
                  ) : (
                    '정할 수 없습니다'
                  )}
                </dd>
                <dt className="text-muted-fg">지금 주문 상태</dt>
                <dd>{preview.orderStatus?.name ?? '확인할 수 없습니다'}</dd>
                <dt className="text-muted-fg">정리 뒤 주문 상태</dt>
                <dd>{preview.nextOrderStatus?.name ?? '정할 수 없습니다'}</dd>
                <dt className="text-muted-fg">재고 복원</dt>
                <dd>
                  {preview.action
                    ? orderSettlementRestockLabel(subject, preview.restoresStock)
                    : ORDER_SETTLEMENT_RESTOCK_UNDECIDED}
                </dd>
                <dt className="text-muted-fg">결제 총액</dt>
                <dd>{refundLabel(preview.refundCheck.paid)}</dd>
                <dt className="text-muted-fg">기록된 환불 합</dt>
                <dd>{refundLabel(preview.refundCheck.settledRefund)}</dd>
                {/* 이 주문에서 환불이 기록된 반품 전부의 차감 합(이 클레임 한 건의 차감이 아니다) — 환불 합에 들지 않고 결제 총액 대조에 더해진다 */}
                {preview.refundCheck.returnDeduction && (
                  <>
                    <dt className="text-muted-fg">반품 차감 합</dt>
                    <dd>{refundLabel(preview.refundCheck.returnDeduction)}</dd>
                  </>
                )}
                <dt className="text-muted-fg">있어야 할 환불 합</dt>
                <dd>
                  {orderSettlementPartialReturnCap(preview.refundCheck)
                    ? ORDER_SETTLEMENT_PARTIAL_RETURN_CAP
                    : refundLabel(preview.refundCheck.expectedSettledRefund)}
                </dd>
                <dt className="text-muted-fg">돈 대조</dt>
                <dd>
                  <p>
                    {preview.refundCheck.matched ? '맞습니다' : '맞지 않거나 계산할 수 없습니다'}
                  </p>
                  {/* 막힌 이유는 blocker 로만 본다 — 대조가 false 여도 막힌 이유가 없으면 정리할 수 있다 */}
                  {!preview.refundCheck.matched && executable && (
                    <p className="text-muted-fg">{ORDER_SETTLEMENT_MATCH_UNCONFIRMED}</p>
                  )}
                </dd>
              </dl>
              {preview.notices.length > 0 && (
                <ul className="flex list-disc flex-col gap-1 pl-5 text-sm">
                  {preview.notices.map((item) => (
                    <li key={item.code}>
                      <span className="font-medium">{item.name}</span> — {item.description}
                    </li>
                  ))}
                </ul>
              )}

              {executable && (
                <div className="flex flex-col gap-1">
                  <label htmlFor={reasonId} className="text-sm font-medium">
                    처리 사유 (필수)
                  </label>
                  <input
                    id={reasonId}
                    data-focus="settlement-reason"
                    value={draft}
                    maxLength={DECISION_REASON_MAX}
                    readOnly={sending || confirming}
                    required
                    aria-required="true"
                    aria-invalid={reasonError ? true : undefined}
                    aria-describedby={reasonError ? `${hintId} ${errorId}` : hintId}
                    onChange={(event) => {
                      const value = event.currentTarget.value;
                      setDraft(value);
                    }}
                    onKeyDown={(event) => {
                      // 한글 조합 중 Enter 는 글자 확정이다 — 넘기지 않는다
                      if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                        event.preventDefault();
                        if (!confirming) openConfirm();
                      }
                    }}
                    className="h-10 min-w-0 rounded-md border border-border bg-bg px-3"
                  />
                  <p id={hintId} className="text-xs text-muted-fg">
                    예: 결제 관리 화면에서 환불 확인 후 주문 정리. {DECISION_REASON_MAX}자 이하.
                    고객 개인정보 · 계좌번호는 적지 마세요.
                  </p>
                  <FieldError id={errorId} messages={reasonError ? [reasonError] : []} />
                </div>
              )}

              {executable && !confirming && (
                <div>
                  <Button
                    data-focus="settlement-execute"
                    aria-disabled={mutation.busy || undefined}
                    onClick={openConfirm}
                  >
                    {ORDER_SETTLEMENT_LABEL}
                  </Button>
                </div>
              )}

              {executable && confirming && (
                <div
                  role="group"
                  aria-labelledby={`${id}-confirm-title`}
                  className="flex flex-col gap-3 rounded-md bg-muted p-3"
                >
                  <p id={`${id}-confirm-title`} className="text-sm font-medium">
                    {ORDER_SETTLEMENT_LABEL} — {preview.action?.name}
                  </p>
                  <ul className="flex list-disc flex-col gap-1 pl-5 text-sm">
                    <li>
                      주문 상태: {preview.orderStatus?.name} →{' '}
                      {preview.nextOrderStatus?.name ?? preview.orderStatus?.name}
                    </li>
                    <li>{orderSettlementRestockConfirm(subject, preview.restoresStock)}</li>
                    <li>{ORDER_SETTLEMENT_NO_PG_REFUND}</li>
                    <li>사유는 클레임 결정 이력과 주문 이력에 남습니다.</li>
                  </ul>
                  {formError && (
                    <p
                      role="alert"
                      tabIndex={-1}
                      data-focus="settlement-form-error"
                      className="text-sm text-danger"
                    >
                      {formError}
                    </p>
                  )}
                  <div className="flex flex-wrap items-center gap-3">
                    {/* 보내는 중에도 disabled 로 두지 않는다 — 포커스가 body 로 빠진다. 겹친 요청은 send 가 막는다 */}
                    <Button
                      data-focus="settlement-confirm"
                      aria-disabled={mutation.busy || undefined}
                      onClick={send}
                    >
                      {sending ? '보내는 중…' : `${ORDER_SETTLEMENT_LABEL} 확인`}
                    </Button>
                    <Button
                      variant="secondary"
                      aria-disabled={mutation.busy || undefined}
                      onClick={() => {
                        if (mutation.isLocked()) return;
                        setConfirming(false);
                        setFormError(null);
                        pendingFocus.current = 'settlement-execute';
                      }}
                    >
                      취소
                    </Button>
                  </div>
                </div>
              )}
            </div>
          )}
        </>
      )}

      {notice && (
        <p
          role={notice.tone === 'error' ? 'alert' : 'status'}
          tabIndex={-1}
          data-focus="settlement-notice"
          className={notice.tone === 'error' ? 'text-sm text-danger' : 'text-sm'}
        >
          {notice.message}
        </p>
      )}
      {denied && (
        <div tabIndex={-1} data-focus="settlement-denied">
          <AccessNotice denied={denied} />
        </div>
      )}
    </section>
  );
}
