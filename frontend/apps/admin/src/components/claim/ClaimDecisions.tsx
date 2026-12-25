'use client';

import { apiFetch } from '@cf/api-client';
import { Button, FieldError } from '@cf/ui';
import { useEffect, useId, useRef, useState } from 'react';
import { AccessNotice } from '@/components/AccessNotice';
import {
  CANCELLATION_REJECT_CAN_RETRY,
  CANCELLATION_REJECT_RECORDED,
  DECISION_CHOICE_HINT,
  DECISION_DONE,
  DECISION_LABEL,
  DECISION_OWNER_ONLY,
  DECISION_REASON_MAX,
  REFUND_CHANNEL_REQUIRED,
  REFUND_CONFIRMATION_REVIEW,
  cancellationRejectionRecorded,
  showsDecisionChoiceHint,
  decisionActions,
  decisionFailure,
  decisionNeedsOwner,
  decisionPath,
  decisionReasonError,
  normalizeDecisionReason,
  type DecisionKind,
} from '@/lib/claim/decision';
import { clearSentNoRefundMemo, showsNoRefundConfirmation } from '@/lib/claim/no-refund';
import {
  EMPTY_REFUND_EVIDENCE,
  REFUND_EVIDENCE_NOT_STORED,
  REFUND_NOT_RECONCILED,
  refundEvidenceBody,
  refundEvidenceErrors,
  type RefundEvidenceErrors,
} from '@/lib/claim/refund-evidence';
import type { ClaimDetail, ManualRefundChannel } from '@/lib/claim/types';
import { useClaimMutation } from './claim-mutation';
import { ClaimNoRefundConfirmation } from './ClaimNoRefundConfirmation';
import { REFUND_EVIDENCE_FOCUS, RefundEvidenceFields } from './RefundEvidenceFields';

const REFUND_CHANNEL_OPTIONS = [
  { value: 'PG', label: '결제사 관리 화면에서 환불' },
  { value: 'OFF_PG', label: '결제사 밖에서 환불 (계좌 송금 등)' },
] as const;

type Notice = { tone: 'info' | 'error'; message: string };

/**
 * 운영자가 실제 외부 환불을 확인한 뒤 서버에 그 기록을 요청하도록 안내한다.
 * 결제 후 취소와 승인된 반품의 확정, 종결, 거절에 같은 확인 UI를 쓴다.
 */
const CONFIRM_COPY: Record<DecisionKind, { title: string; lines: string[] }> = {
  refundConfirmation: {
    title: '이미 진행한 환불을 확인합니다',
    lines: [
      '결제사 관리 화면이나 송금 내역에서 고객에게 실제로 환불된 것을 확인한 뒤 확정하세요.',
      '확정하면 이 클레임에 환불 완료를 기록하고 주문 상태를 정리합니다. 필요한 재고 복원은 이어서 진행합니다.',
      '중복 환불을 막으려면 같은 건의 환불 내역을 먼저 확인하세요.',
    ],
  },
  completion: {
    title: '재고를 복원하지 않고 이 클레임을 닫습니다',
    lines: [
      '재고를 조정하기 전에 재고 이력에서 이 주문의 재고 복원이 이미 들어갔는지 먼저 확인하세요. 이미 복원됐으면 조정하지 않고 종결합니다 — 그대로 조정하면 재고가 두 번 늘어납니다.',
      '복원되지 않았으면 재고 조정 화면에서 재고를 맞춘 뒤 종결하세요. 종결은 결제사 · 재고 서비스에 아무것도 요청하지 않습니다.',
      '종결하면 이 클레임은 완료가 되고 재고 복원을 다시 시도하지 않습니다.',
    ],
  },
  cancellationRejection: {
    title: '취소를 거절하고 주문을 취소 요청 전 상태로 되돌립니다',
    lines: [
      '결제사 관리 화면과 송금 내역에서 이 건이 실제로 환불되지 않았는지 확인한 뒤에만 거절하세요. 이미 환불됐다면 "환불 완료로 확정"을 고르세요.',
      '서버가 환불이 없음을 확인한 경우에만 거절을 기록합니다. 결제 수단이나 처리 상태에 따라 결제사 조회가 지원되지 않거나 조회 전에 요청이 차단될 수 있습니다.',
      '이 작업은 환불이나 재고 복원을 시작하지 않습니다.',
      '거절을 기록하면 되돌릴 수 없습니다. 전체 주문 취소를 거절하면 고객은 같은 주문의 전체·부분 취소를 다시 요청할 수 없습니다. 사유는 어드민의 클레임 상세에 남습니다.',
    ],
  },
};

/** 사유 칸 예시 — 결정마다 근거가 다르다 */
const REASON_EXAMPLE: Record<DecisionKind, string> = {
  refundConfirmation: '결제사 또는 송금 내역에서 환불 완료 확인',
  completion: '재고 이력에서 복원 내역 확인',
  cancellationRejection: '결제사 관리 화면과 송금 내역에서 환불 없음 확인',
};

/**
 * 결제 후 취소 · 승인된 반품의 운영자 결정 — 수동 환불 확정 · 재고 복원 없이 종결 · 결제 후 취소 거절(#30 · BE #17 A3 · A4 · B2b · #816). 처리 상황 칸(`ClaimRecovery`) 안에 그린다.
 * 버튼은 서버 플래그(`refundConfirmable` · `completable` · `cancellationRejectable`)가 true 이고 대표 관리자(`canSettle`)일 때만 둔다. 역할을 모르면(null) 두고 서버 403 에 맡긴다.
 * 확인 단계에서 사유(필수)를 받고, 보내는 중에는 다시 보낼 수 없다(ref 로 연타도 막는다). 409 · 결과 모름은 상세를 다시 읽는다.
 * 취소 거절이 409 `ORDER_078`(결제사 조회로 확인할 수 없는 결제)이면 '환불 없음' 수동 확정 폼(`ClaimNoRefundConfirmation`, #795)을 연다.
 * 환불 확정의 경로가 결제사 밖(`OFF_PG`)이면 환불일 · 이체 확인번호(#879)를 선택으로 받는다 — 실패로 닫혀도 다시 확정할 수 있게 사유처럼 남긴다.
 */
export function ClaimDecisions({
  claim,
  canSettle,
  onUpdated,
  onReload,
}: {
  claim: ClaimDetail;
  /** 정산 쓰기 권한(`canManageSettlement`). null 은 역할을 모름 */
  canSettle: boolean | null;
  onUpdated: (claim: ClaimDetail) => void;
  onReload: () => Promise<ClaimDetail | void> | void;
}) {
  const id = useId();
  const [confirmation, setConfirmation] = useState<{
    kind: DecisionKind;
    version: number;
  } | null>(null);
  /** 결정별 입력 — 실패로 확인 단계를 닫아도 다시 열면 남아 있다 */
  const [drafts, setDrafts] = useState<Partial<Record<DecisionKind, string>>>({});
  const [refundChannel, setRefundChannel] = useState<ManualRefundChannel | null>(null);
  const [channelError, setChannelError] = useState<string | null>(null);
  /** 결제사 밖 환불의 근거(#879) — 경로를 바꾸거나 확인 단계를 닫아도 남지만 경로가 `OFF_PG` 일 때만 보낸다 */
  const [evidence, setEvidence] = useState(EMPTY_REFUND_EVIDENCE);
  const [evidenceErrors, setEvidenceErrors] = useState<RefundEvidenceErrors>({});
  const [reasonError, setReasonError] = useState<string | null>(null);
  /** 확인 단계 전체 오류(쓰기 401 등) — 사유 칸이 틀린 것이 아니라 칸에 붙이지 않는다 */
  const [formError, setFormError] = useState<string | null>(null);
  const [sending, setSending] = useState(false);
  const [notice, setNotice] = useState<Notice | null>(null);
  const [denied, setDenied] = useState<'forbidden' | null>(null);
  /** 이 화면에서 취소 거절이 `ORDER_078` 을 받았다 — '환불 없음' 수동 확정 폼을 연다 */
  const [noRefundUnlocked, setNoRefundUnlocked] = useState(false);
  const mutation = useClaimMutation();
  /** 전환 뒤 포커스를 둘 `data-focus` 키(ClaimRecovery 와 같은 방식) */
  const pendingFocus = useRef<string | null>(null);
  const rootRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const key = pendingFocus.current;
    if (!key || (sending && key !== 'decision-notice')) return;
    pendingFocus.current = null;
    const root = rootRef.current;
    // 옮길 곳이 사라졌으면(다시 읽은 상세가 버튼을 거둠) 결과 문구로 옮긴다
    (
      root?.querySelector<HTMLElement>(`[data-focus="${key}"]`) ??
      root?.querySelector<HTMLElement>('[data-focus="decision-notice"]')
    )?.focus();
  });

  // 취소 거절이 기록된 상세면 '환불 없음' 재시도용으로 남긴 메모가 더 쓸모없다 — 남겨 두지 않는다
  const rejectionRecorded = cancellationRejectionRecorded(claim);
  useEffect(() => {
    if (rejectionRecorded) clearSentNoRefundMemo(claim.claimId);
  }, [rejectionRecorded, claim.claimId]);

  const actions = decisionActions(claim, canSettle);
  const needsOwner = decisionNeedsOwner(claim, canSettle);
  const showsNoRefund = showsNoRefundConfirmation(claim, canSettle, noRefundUnlocked);
  const open =
    confirmation &&
    confirmation.version === claim.recovery.version &&
    actions.includes(confirmation.kind)
      ? confirmation.kind
      : null;
  if (confirmation && !open && !sending) {
    setConfirmation(null);
    setRefundChannel(null);
  }
  if (actions.length === 0 && !needsOwner && !notice && !denied) return null;

  const channelName = `${id}-refund-channel`;
  const channelErrorId = `${id}-refund-channel-error`;
  const reasonId = `${id}-reason`;
  const hintId = `${id}-reason-hint`;
  const errorId = `${id}-reason-error`;

  const send = (kind: DecisionKind) => {
    if (mutation.isLocked() || !confirmation || open !== kind) return;
    if (kind === 'refundConfirmation' && !refundChannel) {
      setChannelError(REFUND_CHANNEL_REQUIRED);
      rootRef.current?.querySelector<HTMLElement>('[data-focus="decision-channel"]')?.focus();
      return;
    }
    const withEvidence = kind === 'refundConfirmation' && refundChannel === 'OFF_PG';
    if (withEvidence) {
      const dateInput = rootRef.current?.querySelector<HTMLInputElement>(
        `[data-focus="${REFUND_EVIDENCE_FOCUS.refundedOn}"]`,
      );
      const errors = refundEvidenceErrors(evidence, dateInput?.validity.badInput);
      setEvidenceErrors(errors);
      if (errors.refundedOn || errors.transferReference) {
        const field = errors.refundedOn ? 'refundedOn' : 'transferReference';
        // 같은 오류를 다시 고르면 다시 그리지 않으니 effect 를 기다리지 않고 바로 옮긴다(칸은 이미 있다)
        rootRef.current
          ?.querySelector<HTMLElement>(`[data-focus="${REFUND_EVIDENCE_FOCUS[field]}"]`)
          ?.focus();
        return;
      }
    }
    const draft = drafts[kind] ?? '';
    const invalid = decisionReasonError(draft);
    if (invalid) {
      setReasonError(invalid);
      pendingFocus.current = 'decision-reason';
      return;
    }
    const evidenceBody = withEvidence ? refundEvidenceBody(evidence) : {};
    const sentEvidence = Boolean(evidenceBody.refundedOn);
    if (!mutation.start()) return;
    setSending(true);
    setNotice(null);
    setDenied(null);
    setReasonError(null);
    setChannelError(null);
    setFormError(null);
    apiFetch<ClaimDetail>(decisionPath(kind, claim.claimId), {
      method: 'POST',
      json: {
        expectedVersion: confirmation.version,
        reason: normalizeDecisionReason(draft),
        ...(kind === 'refundConfirmation' ? { channel: refundChannel } : {}),
        ...evidenceBody,
      },
    })
      .then(
        (updated) => {
          const recordedChannel = updated.refundConfirmation?.channel?.code;
          const requiresReview =
            kind === 'refundConfirmation' && recordedChannel && recordedChannel !== refundChannel;
          const alreadyRefunded =
            kind === 'refundConfirmation' &&
            updated.refundConfirmation?.outcome.code === 'ALREADY_REFUNDED';
          const message = alreadyRefunded
            ? '결제사에서 이미 처리한 환불을 클레임에 반영했습니다.'
            : requiresReview
              ? REFUND_CONFIRMATION_REVIEW
              : DECISION_DONE[kind];
          // null(모름)과 칸이 없는 응답은 아무 말도 하지 않는다
          const pgReconciled =
            kind === 'refundConfirmation' ? updated.refundConfirmation?.pgReconciled : null;
          setNotice({
            tone: 'info',
            message:
              pgReconciled === false
                ? `${REFUND_NOT_RECONCILED} ${message}`
                : pgReconciled === true && sentEvidence
                  ? `${message} ${REFUND_EVIDENCE_NOT_STORED}`
                  : message,
          });
          if (kind === 'refundConfirmation') {
            setRefundChannel(null);
            setEvidence(EMPTY_REFUND_EVIDENCE);
          }
          setDrafts((current) => ({ ...current, [kind]: '' }));
          setConfirmation(null);
          pendingFocus.current = 'decision-notice';
          onUpdated(updated);
        },
        async (cause: unknown) => {
          const failure = decisionFailure(cause, kind, sentEvidence);
          if (failure.kind === 'reason') {
            // 확인 단계와 입력은 그대로 — 고쳐서 다시 보낸다
            setReasonError(failure.message);
            pendingFocus.current = 'decision-reason';
            return;
          }
          if (failure.kind === 'channel') {
            setChannelError(failure.message);
            pendingFocus.current = 'decision-channel';
            return;
          }
          if (failure.kind === 'evidence') {
            setEvidenceErrors({ [failure.field]: failure.message });
            pendingFocus.current = REFUND_EVIDENCE_FOCUS[failure.field];
            return;
          }
          if (failure.kind === 'form') {
            // 권한을 다시 얻거나 결제 기록을 다시 확인할 때 같은 입력을 유지한다.
            setFormError(failure.message);
            pendingFocus.current = 'decision-form-error';
            return;
          }
          setConfirmation(null);
          if (kind === 'refundConfirmation') setRefundChannel(null);
          if (failure.kind === 'access') {
            setDenied(failure.denied);
            pendingFocus.current = `decision-${kind}`;
            return;
          }
          if (failure.openNoRefund) {
            // 서버 문구가 '환불 없음' 수동 확정을 안내한다 — 폼을 열고 메모 칸으로 옮긴다
            setNotice({ tone: 'info', message: failure.message });
            setNoRefundUnlocked(true);
            pendingFocus.current = 'no-refund-memo';
            return;
          }
          setNotice({ tone: 'error', message: failure.message });
          pendingFocus.current = 'decision-notice';
          if (!failure.reload) return;
          const latest = await onReload();
          if (kind !== 'cancellationRejection' || latest?.claimId !== claim.claimId) return;
          if (cancellationRejectionRecorded(latest)) {
            setNotice({ tone: 'info', message: CANCELLATION_REJECT_RECORDED });
            setDrafts((current) => ({ ...current, [kind]: '' }));
          } else if (
            failure.retryRejectionIfUnchanged &&
            canSettle === true &&
            latest.type.code === 'CANCELLATION' &&
            latest.status.code === 'REFUND_FAILED' &&
            latest.recovery.cancellationRejectable &&
            latest.recovery.version === confirmation.version
          ) {
            setNotice({ tone: 'info', message: CANCELLATION_REJECT_CAN_RETRY });
          }
        },
      )
      .finally(() => {
        mutation.finish();
        setSending(false);
      });
  };

  return (
    <div
      ref={rootRef}
      data-tour="claim-decisions"
      className="flex flex-col gap-3 border-t border-border pt-3"
    >
      <h3 className="text-sm font-medium">운영자 확정 (대표 관리자)</h3>
      {needsOwner && <p className="text-sm text-muted-fg">{DECISION_OWNER_ONLY}</p>}

      {!open && showsDecisionChoiceHint(actions) && (
        <p className="text-sm text-muted-fg">{DECISION_CHOICE_HINT}</p>
      )}

      {actions.length > 0 && !open && (
        <div className="flex flex-wrap gap-3">
          {actions.map((kind) => (
            <Button
              key={kind}
              variant="secondary"
              data-focus={`decision-${kind}`}
              aria-disabled={mutation.busy || undefined}
              onClick={() => {
                if (mutation.isLocked()) return;
                setConfirmation({ kind, version: claim.recovery.version });
                setChannelError(null);
                setEvidenceErrors({});
                setReasonError(null);
                setFormError(null);
                setNotice(null);
                setDenied(null);
                pendingFocus.current =
                  kind === 'refundConfirmation' ? 'decision-channel' : 'decision-reason';
              }}
            >
              {DECISION_LABEL[kind]}
            </Button>
          ))}
        </div>
      )}

      {open && (
        <div
          role="group"
          aria-labelledby={`${id}-title`}
          className="flex flex-col gap-3 rounded-md bg-muted p-3"
        >
          <p id={`${id}-title`} className="text-sm font-medium">
            {DECISION_LABEL[open]} — {CONFIRM_COPY[open].title}
          </p>
          <ul className="flex list-disc flex-col gap-1 pl-5 text-sm">
            {CONFIRM_COPY[open].lines.map((line) => (
              <li key={line}>{line}</li>
            ))}
          </ul>
          {open === 'refundConfirmation' && (
            <fieldset
              disabled={sending}
              aria-describedby={channelError ? channelErrorId : undefined}
              className="flex flex-col gap-1"
            >
              <legend className="mb-1 text-sm font-medium">실제로 환불한 경로 (필수)</legend>
              {REFUND_CHANNEL_OPTIONS.map(({ value, label }, index) => (
                <label key={value} className="flex min-h-10 items-center gap-2 text-sm">
                  <input
                    type="radio"
                    name={channelName}
                    value={value}
                    checked={refundChannel === value}
                    required
                    data-focus={index === 0 ? 'decision-channel' : undefined}
                    onChange={() => {
                      setRefundChannel(value);
                      setChannelError(null);
                      setEvidenceErrors({});
                    }}
                    className="accent-primary"
                  />
                  {label}
                </label>
              ))}
              <FieldError id={channelErrorId} messages={channelError ? [channelError] : []} />
            </fieldset>
          )}
          {open === 'refundConfirmation' && refundChannel === 'OFF_PG' && (
            <RefundEvidenceFields
              evidence={evidence}
              errors={evidenceErrors}
              readOnly={sending}
              onChange={(next) => {
                setEvidence(next);
                setEvidenceErrors({});
              }}
            />
          )}
          <div className="flex flex-col gap-1">
            <label htmlFor={reasonId} className="text-sm font-medium">
              처리 사유 (필수)
            </label>
            <input
              id={reasonId}
              data-focus="decision-reason"
              value={drafts[open] ?? ''}
              maxLength={DECISION_REASON_MAX}
              readOnly={sending}
              required
              aria-required="true"
              aria-invalid={reasonError ? true : undefined}
              aria-describedby={reasonError ? `${hintId} ${errorId}` : hintId}
              onChange={(event) => {
                const value = event.currentTarget.value;
                setDrafts((current) => ({ ...current, [open]: value }));
              }}
              onKeyDown={(event) => {
                // 한글 조합 중 Enter 는 글자 확정이다 — 보내지 않는다
                if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                  event.preventDefault();
                  send(open);
                }
              }}
              className="h-10 min-w-0 rounded-md border border-border bg-bg px-3"
            />
            <p id={hintId} className="text-xs text-muted-fg">
              예: {REASON_EXAMPLE[open]}. {DECISION_REASON_MAX}자 이하. 클레임 상세를 볼 수 있는
              운영자에게 보이니 고객 개인정보 · 계좌번호는 적지 마세요.
            </p>
            <FieldError id={errorId} messages={reasonError ? [reasonError] : []} />
          </div>
          {formError && (
            <p
              role="alert"
              tabIndex={-1}
              data-focus="decision-form-error"
              className="text-sm text-danger"
            >
              {formError}
            </p>
          )}
          <div className="flex flex-wrap items-center gap-3">
            {/* 보내는 중에도 disabled 로 두지 않는다 — 포커스가 body 로 빠진다. 겹친 요청은 send 가 막는다 */}
            <Button aria-disabled={mutation.busy || undefined} onClick={() => send(open)}>
              {sending ? '보내는 중…' : `${DECISION_LABEL[open]} 확인`}
            </Button>
            <Button
              variant="secondary"
              aria-disabled={mutation.busy || undefined}
              onClick={() => {
                if (mutation.isLocked()) return;
                if (open === 'refundConfirmation') setRefundChannel(null);
                setChannelError(null);
                setConfirmation(null);
                setReasonError(null);
                setFormError(null);
                pendingFocus.current = `decision-${open}`;
              }}
            >
              취소
            </Button>
          </div>
        </div>
      )}

      {notice && (
        <p
          role={notice.tone === 'error' ? 'alert' : 'status'}
          tabIndex={-1}
          data-focus="decision-notice"
          className={notice.tone === 'error' ? 'text-sm text-danger' : 'text-sm'}
        >
          {notice.message}
        </p>
      )}
      {denied && <AccessNotice denied={denied} />}

      {showsNoRefund && (
        <ClaimNoRefundConfirmation
          claim={claim}
          mutation={mutation}
          onUpdated={onUpdated}
          onReload={onReload}
          onNotice={(next) => {
            setNotice(next);
            setDenied(null);
            pendingFocus.current = 'decision-notice';
          }}
          onDenied={() => {
            setNotice(null);
            setDenied('forbidden');
            pendingFocus.current = 'no-refund-open';
          }}
          onClose={() => setNoRefundUnlocked(false)}
        />
      )}
    </div>
  );
}
