package com.commercefoundry.domainlayer.withdrawal.application.exception;

import lombok.Getter;

@Getter
public class WithdrawalException extends RuntimeException {

    private final WithdrawalErrorCode errorCode;

    public WithdrawalException(WithdrawalErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    /** 메시지의 {@code %s} 를 채운다. */
    public WithdrawalException(WithdrawalErrorCode errorCode, Object... args) {
        super(errorCode.getMessage().formatted(args));
        this.errorCode = errorCode;
    }

    public WithdrawalException(WithdrawalErrorCode errorCode, Throwable cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
    }
}
