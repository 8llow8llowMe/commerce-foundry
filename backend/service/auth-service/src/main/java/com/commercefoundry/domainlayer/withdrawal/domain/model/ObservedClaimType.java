package com.commercefoundry.domainlayer.withdrawal.domain.model;

import java.util.Arrays;
import java.util.Optional;

/** auth 가 아는 order-service 클레임 유형 (#884 BE-3a). 정본은 order-service {@code Claim.Type} 이다. 모르는 유형의 클레임은 진행 중으로 센다(fail-closed). */
public enum ObservedClaimType {

    RETURN,
    CANCELLATION;

    /** 관측 응답의 유형 문자열을 읽는다. 정확히 같아야 하고, 모르는 값이면 비어 있다. */
    public static Optional<ObservedClaimType> parse(String value) {
        return Arrays.stream(values()).filter(type -> type.name().equals(value)).findFirst();
    }
}
