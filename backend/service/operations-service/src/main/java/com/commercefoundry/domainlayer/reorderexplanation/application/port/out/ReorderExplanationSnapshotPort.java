package com.commercefoundry.domainlayer.reorderexplanation.application.port.out;

import com.commercefoundry.domainlayer.reorderexplanation.domain.model.ReorderExplanationInput.Key;

public interface ReorderExplanationSnapshotPort {

    /** P1에서 SKU와 정확한 계산 시각을 확인한다. 응답의 현재 상품명이나 수치는 사용하지 않는다. */
    State check(Key key);

    enum State {
        CURRENT, STALE, UNAVAILABLE
    }
}
