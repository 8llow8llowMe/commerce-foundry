package com.commercefoundry.domainlayer.payment.adapter.in.internal.dto.request;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 결제사 대조 없는 환불의 근거 네 칸(#879)은 전부 있거나 전부 없어야 한다. 판정은 {@link RefundEvidenceValidator}.
 * 위반은 빠지거나 틀린 칸의 이름과 코드({@code PAYMENT_132} ~ {@code PAYMENT_135})로 낸다.
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = RefundEvidenceValidator.class)
public @interface ValidRefundEvidence {

    /** 쓰지 않는다 — 검증기가 칸별 메시지({@code PaymentValidationMessage})로 바꿔 낸다. */
    String message() default "PAYMENT_100:요청 값이 올바르지 않습니다.";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};
}
