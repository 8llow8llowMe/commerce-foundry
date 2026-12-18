package com.commercefoundry.domainlayer.order.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.RepeatedCancellationMemberInternalResponse;
import com.commercefoundry.domainlayer.order.adapter.in.internal.dto.response.RepeatedCancellationMemberInternalResponse.Member;
import com.commercefoundry.domainlayer.order.application.info.RepeatedCancellationMemberInfo;
import org.springframework.stereotype.Component;

@Component
public class RepeatedCancellationMemberInternalPresenter {

    public RepeatedCancellationMemberInternalResponse toResponse(RepeatedCancellationMemberInfo info) {
        var members = info.members().stream()
            .map(row -> new Member(Long.toString(row.memberId()), row.canceledOrderCount(), row.lastRequestedAt()))
            .toList();
        return new RepeatedCancellationMemberInternalResponse(members, info.truncated());
    }
}
