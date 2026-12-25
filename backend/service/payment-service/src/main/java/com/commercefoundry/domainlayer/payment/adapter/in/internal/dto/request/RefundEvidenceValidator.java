package com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.request;

import com.commercefoundry.domainlayer.payment.application.exception.PaymentValidationMessage;
import com.commercefoundry.domainlayer.payment.domain.model.UnreconciledRefundEvidence;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

/** {@link ValidRefundEvidence} 의 판정. 형식 규칙은 도메인({@link UnreconciledRefundEvidence}) 것을 그대로 쓴다. */
public class RefundEvidenceValidator implements ConstraintValidator<ValidRefundEvidence, PaymentCancelExternalRefundRequest> {

    @Override
    public boolean isValid(PaymentCancelExternalRefundRequest request, ConstraintValidatorContext context) {
        if (request == null || !request.hasEvidence()) {
            return true;
        }
        context.disableDefaultConstraintViolation();
        boolean valid = true;
        if (request.actorId() == null || request.actorId() <= 0) {
            valid = reject(context, PaymentValidationMessage.REFUND_EVIDENCE_ACTOR_INVALID, "actorId");
        }
        if (!UnreconciledRefundEvidence.isReason(request.reason())) {
            valid = reject(context, PaymentValidationMessage.REFUND_EVIDENCE_REASON_INVALID, "reason");
        }
        if (PaymentCancelExternalRefundRequest.parseDate(request.refundedOn()) == null) {
            valid = reject(context, PaymentValidationMessage.REFUND_EVIDENCE_DATE_INVALID, "refundedOn");
        }
        if (!UnreconciledRefundEvidence.isTransferReference(request.transferReference())) {
            valid = reject(context, PaymentValidationMessage.REFUND_EVIDENCE_REFERENCE_INVALID, "transferReference");
        }
        return valid;
    }

    /** 메시지는 고정 문구다 — 받은 값을 싣지 않는다. */
    private static boolean reject(ConstraintValidatorContext context, String message, String field) {
        context.buildConstraintViolationWithTemplate(message).addPropertyNode(field).addConstraintViolation();
        return false;
    }
}
