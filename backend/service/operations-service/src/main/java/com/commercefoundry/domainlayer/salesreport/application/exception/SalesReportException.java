package com.commercefoundry.domainlayer.salesreport.application.exception;

import lombok.Getter;

@Getter
public class SalesReportException extends RuntimeException {

    private final SalesReportErrorCode errorCode;

    public SalesReportException(SalesReportErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    /** 메시지의 {@code %s} 를 채운다. */
    public SalesReportException(SalesReportErrorCode errorCode, Object... args) {
        super(errorCode.getMessage().formatted(args));
        this.errorCode = errorCode;
    }

    public SalesReportException(SalesReportErrorCode errorCode, Throwable cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
    }
}
