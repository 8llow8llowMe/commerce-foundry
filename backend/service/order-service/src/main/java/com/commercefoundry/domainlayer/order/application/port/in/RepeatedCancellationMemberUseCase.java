package com.commercefoundry.domainlayer.order.application.port.in;

import com.commercefoundry.domainlayer.order.application.command.RepeatedCancellationMemberQuery;
import com.commercefoundry.domainlayer.order.application.info.RepeatedCancellationMemberInfo;

/** 결제 후 취소 접수 시각 범위에서 서로 다른 주문을 하한 이상 취소 접수한 회원을 읽는다. */
public interface RepeatedCancellationMemberUseCase {

    RepeatedCancellationMemberInfo read(RepeatedCancellationMemberQuery query);
}
