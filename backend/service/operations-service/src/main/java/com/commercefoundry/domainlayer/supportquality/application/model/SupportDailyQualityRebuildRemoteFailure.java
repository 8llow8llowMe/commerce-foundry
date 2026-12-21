package com.commercefoundry.domainlayer.supportquality.application.model;

/** 원격 응답 원문이나 원인 없이 작업 엔진에 전달하는 오류 분류. */
public final class SupportDailyQualityRebuildRemoteFailure extends RuntimeException {

    public enum Code {
        SUPPORT_QUALITY_REBUILD_UNAVAILABLE(true),
        SUPPORT_QUALITY_REBUILD_REJECTED(false),
        SUPPORT_QUALITY_REBUILD_INVALID_RESPONSE(false);

        private final boolean retryable;

        Code(boolean retryable) {
            this.retryable = retryable;
        }
    }

    private final Code code;

    public SupportDailyQualityRebuildRemoteFailure(Code code) {
        super(code.name(), null, false, true);
        this.code = code;
    }

    public String errorCode() {
        return code.name();
    }

    public boolean retryable() {
        return code.retryable;
    }
}
