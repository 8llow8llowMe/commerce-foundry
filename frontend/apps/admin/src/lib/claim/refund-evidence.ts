import { isDateOnly } from '@/lib/analytics/period';

/**
 * 결제사로 대조할 수 없는 결제(가상계좌 · 외화 · 결제키 없음)를 결제사 밖에서 환불한 근거(#879) — 수동 환불 확정 본문의 선택 칸 둘.
 * 서버는 둘 다 있거나 둘 다 없는 요청만 받는다(빈 문자열도 400). 화면은 결제가 대조 불가인지 · 서버 기능이 켜져 있는지 알 수 없어
 * 선택 입력으로 두고, 필요하면 서버가 409 `ORDER_062` 문구로 안내한다.
 * 두 값은 화면 상태에만 둔다 — 저장소 · 주소 · 콘솔에 남기지 않는다.
 */
export type RefundEvidence = { refundedOn: string; transferReference: string };
export type RefundEvidenceField = keyof RefundEvidence;
export type RefundEvidenceErrors = Partial<Record<RefundEvidenceField, string>>;

export const EMPTY_REFUND_EVIDENCE: RefundEvidence = { refundedOn: '', transferReference: '' };

/** 서버 `transferReference` 규칙과 같다 — 영문 · 숫자 · 하이픈 1~50자, 영문이나 숫자가 하나는 있어야 한다 */
const TRANSFER_REFERENCE = /^(?=.*[A-Za-z0-9])[A-Za-z0-9-]{1,50}$/;

export const REFUNDED_ON_REQUIRED =
  '환불일이 비어 있습니다. 이체 확인번호와 함께 적거나 두 칸을 모두 비워 주세요.';
export const TRANSFER_REFERENCE_REQUIRED =
  '이체 확인번호가 비어 있습니다. 환불일과 함께 적거나 두 칸을 모두 비워 주세요.';
export const REFUNDED_ON_INVALID = '환불일을 실제 날짜(연-월-일)로 끝까지 적어 주세요.';
export const TRANSFER_REFERENCE_INVALID =
  '이체 확인번호는 영문 · 숫자 · 하이픈(-)만 써서 50자 이하로 적어 주세요. 영문이나 숫자가 하나 이상 있어야 합니다.';

/** 400 코드 → 칸. 서버 `fieldErrors[].field` 는 "request" 라 코드로만 가른다 */
export const REFUND_EVIDENCE_CODES: Readonly<Record<string, RefundEvidenceField>> = {
  ORDER_180: 'refundedOn',
  ORDER_181: 'transferReference',
};

/** 결제사 대조 없이 근거로 기록했을 때(응답 `pgReconciled` 가 false)의 안내 */
export const REFUND_NOT_RECONCILED = '결제사 대조 없이 기록했습니다.';

/** 근거를 보냈지만 결제사 잔액으로 확인돼 서버가 근거를 쓰지 않았을 때(응답 `pgReconciled` 가 true)의 안내 */
export const REFUND_EVIDENCE_NOT_STORED =
  '결제사 잔액으로 확인해 환불일 · 이체 확인번호는 저장하지 않았습니다.';

/** 근거를 보낸 확정의 결과를 모를 때 — 이미 기록됐을 수 있어 다른 근거로 다시 보내면 서버가 막는다(`ORDER_062`) */
export const REFUND_EVIDENCE_SAME_ON_RETRY =
  '다시 확정할 때는 같은 환불일 · 이체 확인번호를 쓰세요.';

const normalize = ({ refundedOn, transferReference }: RefundEvidence): RefundEvidence => ({
  refundedOn,
  transferReference: transferReference.trim(),
});

/**
 * 보내기 전 확인 — 한 칸만 채움과 형식만 본다. 미래 날짜 · 승인일보다 빠른 날짜는 시간대 때문에 서버(`ORDER_062`)에 맡긴다.
 * `dateIncomplete` 는 날짜 칸을 치다 만 상태다(`validity.badInput`) — 값은 빈 문자열이라 따로 받지 않으면 근거 없이 보내게 된다.
 */
export function refundEvidenceErrors(
  evidence: RefundEvidence,
  dateIncomplete = false,
): RefundEvidenceErrors {
  const { refundedOn, transferReference } = normalize(evidence);
  const errors: RefundEvidenceErrors = {};
  if (dateIncomplete) errors.refundedOn = REFUNDED_ON_INVALID;
  else if (refundedOn === '') {
    if (transferReference !== '') errors.refundedOn = REFUNDED_ON_REQUIRED;
  } else if (!isDateOnly(refundedOn)) errors.refundedOn = REFUNDED_ON_INVALID;

  if (transferReference === '') {
    if (refundedOn !== '' || dateIncomplete) errors.transferReference = TRANSFER_REFERENCE_REQUIRED;
  } else if (!TRANSFER_REFERENCE.test(transferReference))
    errors.transferReference = TRANSFER_REFERENCE_INVALID;
  return errors;
}

/** 본문에 더할 칸. 비었으면 칸을 아예 만들지 않아 근거 없는 요청의 본문은 그대로다 */
export function refundEvidenceBody(evidence: RefundEvidence): Partial<RefundEvidence> {
  const value = normalize(evidence);
  return value.refundedOn && value.transferReference ? value : {};
}
