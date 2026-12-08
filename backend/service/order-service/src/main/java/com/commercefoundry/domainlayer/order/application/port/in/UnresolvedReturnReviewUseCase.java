package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.application.command.UnresolvedReturnReviewQuery;
import com.commercefoundry.domainlayer.order.application.info.UnresolvedReturnReviewInfo;

/** 접수 시각으로 범위를 정해 읽기 시점에 검토가 필요한 반품 클레임을 읽는다. */
public interface UnresolvedReturnReviewUseCase {

    UnresolvedReturnReviewInfo read(UnresolvedReturnReviewQuery query);
}
