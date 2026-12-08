package com.commercefoundry.domainlayer.migration.application.port.out;

import java.util.List;
import java.util.Set;

public interface Cafe24TargetCategoryQueryPort {

    /** 조회에 모두 성공하면 존재하는 ID만 반환한다. 숨김도 포함되며 실패는 예외로 전달한다. */
    Set<Long> findExistingCategoryIds(List<Long> categoryIds);
}
