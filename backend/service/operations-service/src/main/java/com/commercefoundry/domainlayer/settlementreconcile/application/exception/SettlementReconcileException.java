package com.commercefoundry.domainlayer.settlementreconcile.application.exception;

import lombok.Getter;

@Getter
public class SettlementReconcileException extends RuntimeException {
    private final SettlementReconcileErrorCode errorCode;

    public SettlementReconcileException(SettlementReconcileErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    public SettlementReconcileException(SettlementReconcileErrorCode errorCode, Throwable cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
    }
}
