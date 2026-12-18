'use client';

import { apiFetch } from '@cf/api-client';
import { Button, FieldError } from '@cf/ui';
import { useEffect, useId, useRef, useState } from 'react';
import { CANCELLATION_REJECT_RECORDED, cancellationRejectionRecorded } from '@/lib/claim/decision';
import {
  NO_REFUND_ACK_REQUIRED,
  NO_REFUND_DONE,
  NO_REFUND_EVIDENCE_LABEL,
  NO_REFUND_LABEL,
  NO_REFUND_MEMO_CHANGED,
  NO_REFUND_MEMO_MAX,
  NO_REFUND_RETRY_SAME_MEMO,
  clearSentNoRefundMemo,
  noRefundBody,
  noRefundFailure,
  noRefundMemoError,
  readSentNoRefundMemo,
  saveSentNoRefundMemo,
} from '@/lib/claim/no-refund';
import { adminClaimNoRefundConfirmationPath, type ClaimDetail } from '@/lib/claim/types';
import type { useClaimMutation } from './claim-mutation';

type Notice = { tone: 'info' | 'error'; message: string };

/**
 * '환불 없음' 수동 확정 폼(#795) — 결정 칸(`ClaimDecisions`) 안, 취소 거절이 409 `ORDER_078` 을 받았거나 결과를 모르는 채 보낸 메모가 남았을 때 그린다.
 * 메모(필수 · 200자) · 확인 출처(결제사 관리자 화면 고정) · 되돌릴 수 없음 확인(필수) → 한 번 더 확인 → POST. 버전은 확인 단계를 열 때의 상세 버전이다.
 * 메모는 다듬지 않고 보내고, 결과를 모르는 실패 뒤에는 보낸 메모를 클레임별로 남겨 다시 채운다(`saveSentNoRefundMemo`).
 * 결과 문구 · 403 은 결정 칸에 올린다 — 성공 · 다시 읽기로 이 폼이 사라져도 문구는 남는다.
 */
export function ClaimNoRefundConfirmation({
  claim,
  mutation,
  onUpdated,
  onReload,
  onNotice,
  onDenied,
  onClose,
}: {
  claim: ClaimDetail;
  mutation: ReturnType<typeof useClaimMutation>;
  onUpdated: (claim: ClaimDetail) => void;
  onReload: () => Promise<ClaimDetail | void> | void;
  onNotice: (notice: Notice) => void;
  onDenied: () => void;
  /** 이 폼이 더 쓸모없을 때(이미 환불된 건) */
  onClose: () => void;
}) {
  const id = useId();
  const { claimId } = claim;
  const [sentMemo, setSentMemo] = useState(() => readSentNoRefundMemo(claimId));
  const [memo, setMemo] = useState(() => sentMemo ?? '');
  const [acknowledged, setAcknowledged] = useState(false);
  /** 한 번 더 확인 단계 — 연 때의 상세 버전을 보낸다 */
  const [confirmVersion, setConfirmVersion] = useState<number | null>(null);
  const [memoError, setMemoError] = useState<string | null>(null);
  const [ackError, setAckError] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [sending, setSending] = useState(false);
  const pendingFocus = useRef<string | null>(null);
  const rootRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const key = pendingFocus.current;
    if (!key || sending) return;
    pendingFocus.current = null;
    rootRef.current?.querySelector<HTMLElement>(`[data-focus="${key}"]`)?.focus();
  });

  // 상세 버전이 바뀌면(다시 읽기) 확인 단계를 닫는다 — 최신 상태를 보고 다시 확인한다
  if (confirmVersion !== null && confirmVersion !== claim.recovery.version && !sending)
    setConfirmVersion(null);
  const confirming = confirmVersion !== null;

  const memoId = `${id}-memo`;
  const memoHintId = `${id}-memo-hint`;
  const memoErrorId = `${id}-memo-error`;
  const memoMismatchId = `${id}-memo-mismatch`;
  const ackId = `${id}-ack`;
  const ackErrorId = `${id}-ack-error`;

  /** 남은 메모가 있으면 그 메모 그대로만 보낸다(H1) */
  const memoMismatch = sentMemo !== null && memo !== sentMemo;

  const openConfirm = () => {
    if (mutation.isLocked()) return;
    setFormError(null);
    if (memoMismatch) {
      // 칸 아래 안내가 이유를 말한다 — 되돌리기 버튼으로 옮긴다
      rootRef.current?.querySelector<HTMLElement>('[data-focus="no-refund-restore"]')?.focus();
      return;
    }
    const invalid = noRefundMemoError(memo);
    setMemoError(invalid);
    setAckError(acknowledged ? null : NO_REFUND_ACK_REQUIRED);
    // 같은 오류를 다시 고르면 다시 그리지 않으니 effect 를 기다리지 않고 바로 옮긴다(칸은 이미 있다)
    if (invalid || !acknowledged) {
      const key = invalid ? 'no-refund-memo' : 'no-refund-ack';
      rootRef.current?.querySelector<HTMLElement>(`[data-focus="${key}"]`)?.focus();
      return;
    }
    setConfirmVersion(claim.recovery.version);
    pendingFocus.current = 'no-refund-send';
  };

  const send = () => {
    if (mutation.isLocked() || confirmVersion === null) return;
    if (memoMismatch || noRefundMemoError(memo) || !acknowledged) return;
    if (!mutation.start()) return;
    const sent = memo;
    setSending(true);
    setFormError(null);
    setMemoError(null);
    setAckError(null);
    apiFetch<ClaimDetail>(adminClaimNoRefundConfirmationPath(claimId), {
      method: 'POST',
      json: noRefundBody(confirmVersion, sent),
    })
      .then(
        (updated) => {
          clearSentNoRefundMemo(claimId);
          setSentMemo(null);
          setConfirmVersion(null);
          onNotice({ tone: 'info', message: NO_REFUND_DONE });
          onUpdated(updated);
        },
        async (cause: unknown) => {
          const failure = noRefundFailure(cause);
          setConfirmVersion(null);
          if ((failure.kind === 'form' || failure.kind === 'notice') && failure.keepMemo) {
            saveSentNoRefundMemo(claimId, sent);
            setSentMemo(readSentNoRefundMemo(claimId));
          }
          if (failure.kind === 'access') {
            onDenied();
            return;
          }
          if (failure.kind === 'memo') {
            setMemoError(failure.message);
            pendingFocus.current = 'no-refund-memo';
            return;
          }
          if (failure.kind === 'acknowledge') {
            setAckError(failure.message);
            pendingFocus.current = 'no-refund-ack';
            return;
          }
          if (failure.kind === 'form') {
            setFormError(failure.message);
            pendingFocus.current = 'no-refund-form-error';
            return;
          }
          onNotice({ tone: 'error', message: failure.message });
          if (failure.close) {
            // 이미 환불된 건 — '환불 없음' 대상이 아니니 남은 메모도 지워 폼을 실제로 닫는다
            clearSentNoRefundMemo(claimId);
            setSentMemo(null);
            onClose();
          }
          if (!failure.reload) return;
          const latest = await onReload();
          if (latest?.claimId !== claimId || !cancellationRejectionRecorded(latest)) return;
          // 겹친 요청이 이미 거절을 기록했다 — 더 보낼 것이 없다
          clearSentNoRefundMemo(claimId);
          setSentMemo(null);
          onNotice({ tone: 'info', message: CANCELLATION_REJECT_RECORDED });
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
      role="group"
      aria-labelledby={`${id}-title`}
      data-tour="claim-no-refund"
      className="flex flex-col gap-3 rounded-md border border-border p-3"
    >
      <p id={`${id}-title`} className="text-sm font-medium">
        {NO_REFUND_LABEL} — 결제사 조회로 확인할 수 없는 결제의 취소를 거절합니다
      </p>
      <ul className="flex list-disc flex-col gap-1 pl-5 text-sm">
        <li>
          결제사 관리자 화면에서 이 취소의 환불이 없었음을 직접 확인한 뒤에만 확정하세요. 이미
          환불됐다면 확정하지 말고 &quot;환불 완료로 확정&quot;을 고르세요.
        </li>
        <li>
          확정하면 결제 쪽에 이 취소의 &apos;환불 없음&apos;을 기록하고 취소를 거절합니다. 주문은
          취소 요청 전 상태로 돌아가고 환불 · 재고 복원은 하지 않습니다.
        </li>
        <li>되돌릴 수 없습니다. 확정한 뒤에는 이 결제를 결제사 관리자 화면에서 환불하지 마세요.</li>
      </ul>

      {sentMemo !== null && (
        <p role="note" className="rounded-md bg-muted p-2 text-sm">
          {NO_REFUND_RETRY_SAME_MEMO}
        </p>
      )}

      <dl className="grid grid-cols-[max-content_1fr] gap-x-6 text-sm">
        <dt className="text-muted-fg">확인 출처</dt>
        <dd>{NO_REFUND_EVIDENCE_LABEL}</dd>
      </dl>

      <div className="flex flex-col gap-1">
        <label htmlFor={memoId} className="text-sm font-medium">
          확인 메모 (필수)
        </label>
        <input
          id={memoId}
          type="text"
          data-focus="no-refund-memo"
          value={memo}
          maxLength={NO_REFUND_MEMO_MAX}
          readOnly={sending || confirming}
          required
          aria-required="true"
          aria-invalid={memoError ? true : undefined}
          aria-describedby={[
            memoHintId,
            memoError ? memoErrorId : null,
            memoMismatch ? memoMismatchId : null,
          ]
            .filter(Boolean)
            .join(' ')}
          onChange={(event) => {
            setMemo(event.currentTarget.value);
            setMemoError(null);
          }}
          className="h-10 min-w-0 rounded-md border border-border bg-bg px-3"
        />
        <p id={memoHintId} className="text-xs text-muted-fg">
          결제사 관리자 화면에서 무엇을 확인했는지 적어 주세요(예: 결제사 관리자 화면에서 이 취소의
          환불 내역 없음 확인). {NO_REFUND_MEMO_MAX}자 이하 · 줄바꿈 없이. 결제 기록의 확인 근거와
          결정 사유로 그대로 남으니 고객 개인정보 · 계좌번호 · 결제키는 적지 마세요.
        </p>
        <FieldError id={memoErrorId} messages={memoError ? [memoError] : []} />
        {memoMismatch && (
          <div className="flex flex-wrap items-center gap-3">
            <p id={memoMismatchId} className="text-sm text-danger">
              {NO_REFUND_MEMO_CHANGED}
            </p>
            <Button
              variant="secondary"
              data-focus="no-refund-restore"
              aria-disabled={mutation.busy || confirming || undefined}
              onClick={() => {
                if (mutation.isLocked() || confirming) return;
                setMemo(sentMemo);
                setMemoError(null);
                pendingFocus.current = 'no-refund-memo';
              }}
            >
              보낸 메모로 되돌리기
            </Button>
          </div>
        )}
      </div>

      <div className="flex flex-col gap-1">
        <label htmlFor={ackId} className="flex items-start gap-2 text-sm">
          <input
            id={ackId}
            type="checkbox"
            data-focus="no-refund-ack"
            checked={acknowledged}
            disabled={sending || confirming}
            required
            aria-invalid={ackError ? true : undefined}
            aria-describedby={ackError ? ackErrorId : undefined}
            onChange={(event) => {
              setAcknowledged(event.currentTarget.checked);
              setAckError(null);
            }}
            className="mt-1 accent-primary"
          />
          <span>
            되돌릴 수 없다는 것과, 확정한 뒤에는 이 결제를 결제사 관리자 화면에서 환불하지 않는다는
            것을 확인했습니다. (필수)
          </span>
        </label>
        <FieldError id={ackErrorId} messages={ackError ? [ackError] : []} />
      </div>

      {formError && (
        <p
          role="alert"
          tabIndex={-1}
          data-focus="no-refund-form-error"
          className="text-sm text-danger"
        >
          {formError}
        </p>
      )}

      {confirming ? (
        <div className="flex flex-col gap-3 rounded-md bg-muted p-3">
          <p className="text-sm">
            결제 쪽 &apos;환불 없음&apos; 기록은 되돌릴 수 없습니다. 위 메모 그대로 확정할까요?
          </p>
          <div className="flex flex-wrap items-center gap-3">
            {/* 보내는 중에도 disabled 로 두지 않는다 — 포커스가 body 로 빠진다. 겹친 요청은 send 가 막는다 */}
            <Button
              data-focus="no-refund-send"
              aria-disabled={mutation.busy || undefined}
              onClick={send}
            >
              {sending ? '보내는 중…' : `${NO_REFUND_LABEL} 확인`}
            </Button>
            <Button
              variant="secondary"
              aria-disabled={mutation.busy || undefined}
              onClick={() => {
                if (mutation.isLocked()) return;
                setConfirmVersion(null);
                pendingFocus.current = 'no-refund-open';
              }}
            >
              취소
            </Button>
          </div>
        </div>
      ) : (
        <div>
          <Button
            variant="secondary"
            data-focus="no-refund-open"
            aria-disabled={mutation.busy || undefined}
            onClick={openConfirm}
          >
            {NO_REFUND_LABEL}
          </Button>
        </div>
      )}
    </div>
  );
}
