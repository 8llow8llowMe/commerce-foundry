package com.commercefoundry.domainlayer.sizechart.domain.model;

/** 템플릿을 어떤 상품의 사이즈표가 쓰는지. 상품은 soft delete 라 삭제한 상품의 표도 행이 남는다. */
public enum SizeChartTemplateUsage {

    /** 이 템플릿으로 만든 표가 없다. */
    UNUSED,

    /** 삭제한 상품의 표만 있다. 삭제 · 구조 변경을 막지 않고, 그때 남은 표를 함께 지운다. */
    DELETED_PRODUCTS_ONLY,

    /** 삭제하지 않은 상품(숨김 · 판매 종료 포함)의 표가 쓴다. */
    IN_USE
}
