package com.commercefoundry.domainlayer.settlementreconcile.application.exception;

/** 어드민 정산 재대사 등록 본문의 필드별 검증 문구 (#219 PR3c). 접두어 뒤 코드는 {@code SettlementReconcileErrorCode} 의 {@code 1xx} 대역이다. */
public final class SettlementReconcileValidationMessage {
    public static final String FROM_REQUIRED = "SETTLEMENT_RECONCILE_101:시작일을 입력해 주세요.";
    public static final String TO_REQUIRED = "SETTLEMENT_RECONCILE_102:종료일을 입력해 주세요.";

    private SettlementReconcileValidationMessage() {
    }
}
