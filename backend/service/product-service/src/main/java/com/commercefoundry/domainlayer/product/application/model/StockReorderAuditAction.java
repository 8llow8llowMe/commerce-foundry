package com.commercefoundry.domainlayer.product.application.model;

/** 기존 상품 · 품절 임박 감사 행위와 분리한 재주문 설정 관리의 고정 행위 이름. */
public enum StockReorderAuditAction {
    STOCK_REORDER_EXPLANATION_REQUEST,
    STOCK_REORDER_SETTING_SET,
    STOCK_REORDER_SETTING_CLEAR
}
