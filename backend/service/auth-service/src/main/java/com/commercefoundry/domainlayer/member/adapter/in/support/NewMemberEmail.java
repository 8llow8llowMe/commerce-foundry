package com.commercefoundry.domainlayer.member.adapter.in.support;

import com.commercefoundry.common.validation.ConstraintPriority;
import com.commercefoundry.domainlayer.member.domain.model.Member;
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.OverridesAttribute;
import jakarta.validation.Payload;
import jakarta.validation.ReportAsSingleViolation;
import jakarta.validation.constraints.Email;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 신규 계정 이메일의 형식과 탈퇴 예약 도메인을 하나의 필드 오류로 검증한다. */
@Documented
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@ConstraintPriority(ConstraintPriority.Level.FORMAT)
@Email
@ReportAsSingleViolation
@Constraint(validatedBy = NewMemberEmail.Validator.class)
public @interface NewMemberEmail {

    String message();

    @OverridesAttribute(constraint = Email.class, name = "regexp")
    String regexp();

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<NewMemberEmail, String> {

        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            return !Member.isReservedEmail(value);
        }
    }
}
