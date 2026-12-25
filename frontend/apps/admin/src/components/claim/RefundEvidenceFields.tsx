import { FieldError } from '@cf/ui';
import { useId } from 'react';
import type { RefundEvidence, RefundEvidenceErrors } from '@/lib/claim/refund-evidence';

/** 오류가 난 칸으로 포커스를 옮길 `data-focus` 키 — 결정 칸(`ClaimDecisions`)이 옮긴다 */
export const REFUND_EVIDENCE_FOCUS = {
  refundedOn: 'decision-refunded-on',
  transferReference: 'decision-transfer-reference',
} as const;

const input = 'h-10 min-w-0 rounded-md border border-border bg-bg px-3';

/**
 * 결제사 밖 환불의 근거(#879) — 환불일 · 이체 확인번호. 수동 환불 확정에서 경로가 `OFF_PG` 일 때만 그린다.
 * 확인번호에는 `maxLength` 를 두지 않는다 — 붙여 넣은 값이 조용히 잘리면 고칠 수 없는 틀린 번호가 기록된다.
 */
export function RefundEvidenceFields({
  evidence,
  errors,
  readOnly,
  onChange,
  onSubmit,
}: {
  evidence: RefundEvidence;
  errors: RefundEvidenceErrors;
  readOnly: boolean;
  onChange: (evidence: RefundEvidence) => void;
  /** 확인번호 칸의 Enter — 사유 칸과 같다 */
  onSubmit: () => void;
}) {
  const id = useId();
  const dateId = `${id}-refunded-on`;
  const dateErrorId = `${id}-refunded-on-error`;
  const referenceId = `${id}-transfer-reference`;
  const referenceHintId = `${id}-transfer-reference-hint`;
  const referenceErrorId = `${id}-transfer-reference-error`;
  const guideId = `${id}-guide`;

  return (
    <fieldset aria-describedby={guideId} className="flex flex-col gap-3">
      <legend className="mb-1 text-sm font-medium">
        결제사로 확인할 수 없는 환불의 근거 (선택)
      </legend>
      <div id={guideId} className="flex flex-col gap-1 text-sm">
        <p>
          가상계좌 · 해외 통화처럼 결제사로 대조할 수 없는 결제를 계좌 송금 등으로 환불했을 때만 두
          칸을 함께 적어 주세요. 그 밖에는 비워 두세요.
        </p>
        <ul className="flex list-disc flex-col gap-1 pl-5">
          <li>
            결제사 관리자 화면에서 이 취소가 처리되지 않았는지 먼저 확인해 주세요. 이미 처리됐다면
            확정하지 말고 시스템 관리자에게 문의해 주세요.
          </li>
          <li>계좌번호 · 고객 정보는 입력하지 마세요. 처리 사유도 같습니다.</li>
          <li>기록한 뒤에는 고칠 수 없습니다.</li>
        </ul>
      </div>
      <div className="flex flex-col gap-1">
        <label htmlFor={dateId} className="text-sm font-medium">
          환불일
        </label>
        <input
          id={dateId}
          type="date"
          data-focus={REFUND_EVIDENCE_FOCUS.refundedOn}
          value={evidence.refundedOn}
          readOnly={readOnly}
          autoComplete="off"
          aria-invalid={errors.refundedOn ? true : undefined}
          aria-describedby={errors.refundedOn ? dateErrorId : undefined}
          onChange={(event) => onChange({ ...evidence, refundedOn: event.currentTarget.value })}
          className={input}
        />
        <FieldError id={dateErrorId} messages={errors.refundedOn ? [errors.refundedOn] : []} />
      </div>
      <div className="flex flex-col gap-1">
        <label htmlFor={referenceId} className="text-sm font-medium">
          이체 확인번호
        </label>
        <input
          id={referenceId}
          type="text"
          data-focus={REFUND_EVIDENCE_FOCUS.transferReference}
          value={evidence.transferReference}
          readOnly={readOnly}
          autoComplete="off"
          autoCapitalize="none"
          spellCheck={false}
          aria-invalid={errors.transferReference ? true : undefined}
          aria-describedby={
            errors.transferReference ? `${referenceHintId} ${referenceErrorId}` : referenceHintId
          }
          onChange={(event) =>
            onChange({ ...evidence, transferReference: event.currentTarget.value })
          }
          onKeyDown={(event) => {
            if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
              event.preventDefault();
              onSubmit();
            }
          }}
          className={input}
        />
        <p id={referenceHintId} className="text-xs text-muted-fg">
          은행 이체 내역의 확인번호입니다. 영문 · 숫자 · 하이픈(-) 50자 이하.
        </p>
        <FieldError
          id={referenceErrorId}
          messages={errors.transferReference ? [errors.transferReference] : []}
        />
      </div>
    </fieldset>
  );
}
