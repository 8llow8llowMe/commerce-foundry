package com.commercefoundry.domainlayer.storenavigation.application.port.out;

import java.util.List;

public interface StoreNavigationCategoryQueryPort {
    /** 숨김 여부와 무관하게 모든 카테고리가 존재하는지 확인한다. 확인 실패는 예외로 전달한다. */
    boolean allExist(List<Long> categoryIds);
}
