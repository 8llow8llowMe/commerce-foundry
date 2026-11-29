package com.commercefoundry.domainlayer.salesreport.application.model;

import java.util.Objects;

/**
 * 매출 원천(order · payment · product internal) 호출 실패의 고정 분류 ({@code coding-conventions.md} §10 작업 핸들러의 원격 실패 모델).
 * 원격 본문 · 원인 · 메시지를 싣지 않는다 — 핸들러가 코드와 재시도 여부만 {@code JobExecutionException} 으로 옮긴다.
 */
public final class SalesReportRemoteFailure extends RuntimeException {

    public enum Code {
        /** 서킷 열림 · 전송 실패 · 타임아웃 · 5xx. 다시 시도한다 */
        SALES_REPORT_SOURCE_UNAVAILABLE,
        /** 4xx — 서비스 토큰 · 허용 호출자 · 요청 창 문제라 다시 해도 같다. 재시도 불가 */
        SALES_REPORT_SOURCE_REJECTED,
        /** 성공 봉투가 아니거나 본문이 계약과 다르다(빠진 칸 · 음수 · 중복 키 · 통화 불일치 · 해석 실패). 재시도 불가 */
        SALES_REPORT_SOURCE_INVALID
    }

    private final Code code;
    private final boolean retryable;

    public SalesReportRemoteFailure(Code code, boolean retryable) {
        super(null, null, false, true);
        this.code = Objects.requireNonNull(code, "code");
        this.retryable = retryable;
    }

    public static SalesReportRemoteFailure unavailable() {
        return new SalesReportRemoteFailure(Code.SALES_REPORT_SOURCE_UNAVAILABLE, true);
    }

    public static SalesReportRemoteFailure rejected() {
        return new SalesReportRemoteFailure(Code.SALES_REPORT_SOURCE_REJECTED, false);
    }

    public static SalesReportRemoteFailure invalid() {
        return new SalesReportRemoteFailure(Code.SALES_REPORT_SOURCE_INVALID, false);
    }

    public Code getCode() {
        return code;
    }

    public String getErrorCode() {
        return code.name();
    }

    public boolean isRetryable() {
        return retryable;
    }
}
