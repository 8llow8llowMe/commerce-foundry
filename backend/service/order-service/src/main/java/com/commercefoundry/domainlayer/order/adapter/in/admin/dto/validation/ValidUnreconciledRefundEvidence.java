package com.commercefoundry.domainlayer.order.adapter.in.admin.dto.validation;

import com.commercefoundry.domainlayer.order.adapter.in.admin.dto.request.ClaimRefundConfirmationRequest;
import com.commercefoundry.domainlayer.order.application.exception.OrderValidationMessage;
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.regex.Pattern;

/**
 * 수동 환불 확정의 선택 근거(환불일 · 이체 확인번호, #879)는 둘 다 없거나 둘 다 있다. 하나만 오면 빠진 칸, 형식이 틀리면 그 칸의 코드로 거절한다 — 근거를 조용히 버리지 않는다.
 * 없음은 null(칸 생략)만이고 빈 문자열은 형식 오류다. 환불일은 실제 있는 날짜만 받는다({@code 2026-02-30} 거절). 메시지에 입력값을 넣지 않는다.
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = ValidUnreconciledRefundEvidence.Validator.class)
public @interface ValidUnreconciledRefundEvidence {

    String message() default OrderValidationMessage.CLAIM_REFUNDED_ON;

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<ValidUnreconciledRefundEvidence, ClaimRefundConfirmationRequest> {

        private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
        private static final Pattern TRANSFER_REFERENCE = Pattern.compile(ClaimRefundConfirmationRequest.TRANSFER_REFERENCE_PATTERN);

        @Override
        public boolean isValid(ClaimRefundConfirmationRequest request, ConstraintValidatorContext context) {
            if (request == null || (request.refundedOn() == null && request.transferReference() == null)) {
                return true;
            }
            context.disableDefaultConstraintViolation();
            boolean valid = true;
            if (!isDate(request.refundedOn())) {
                reject(context, "refundedOn", OrderValidationMessage.CLAIM_REFUNDED_ON);
                valid = false;
            }
            if (request.transferReference() == null || !TRANSFER_REFERENCE.matcher(request.transferReference()).matches()) {
                reject(context, "transferReference", OrderValidationMessage.CLAIM_TRANSFER_REFERENCE);
                valid = false;
            }
            return valid;
        }

        private static boolean isDate(String value) {
            if (value == null || !DATE.matcher(value).matches()) {
                return false;
            }
            try {
                LocalDate.parse(value);
                return true;
            } catch (DateTimeParseException exception) {
                return false;
            }
        }

        private static void reject(ConstraintValidatorContext context, String field, String message) {
            context.buildConstraintViolationWithTemplate(message).addPropertyNode(field).addConstraintViolation();
        }
    }
}
