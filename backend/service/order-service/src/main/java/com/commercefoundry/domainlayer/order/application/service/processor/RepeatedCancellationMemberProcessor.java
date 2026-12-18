package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.command.RepeatedCancellationMemberQuery;
import com.commercefoundry.domainlayer.order.application.info.RepeatedCancellationMemberInfo;
import com.commercefoundry.domainlayer.order.application.info.RepeatedCancellationMemberInfo.Member;
import com.commercefoundry.domainlayer.order.application.port.in.RepeatedCancellationMemberUseCase;
import com.commercefoundry.domainlayer.order.application.port.out.RepeatedCancellationMemberQueryPort;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class RepeatedCancellationMemberProcessor implements RepeatedCancellationMemberUseCase {

    private final RepeatedCancellationMemberQueryPort queryPort;
    private final Clock clock;

    /** 집계 한 문장이다. 트랜잭션 제한 시간(5초)이 그 문장의 질의 제한 시간으로도 걸린다. */
    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW, timeout = 5)
    public RepeatedCancellationMemberInfo read(RepeatedCancellationMemberQuery query) {
        if (query.cutoffExclusive().isAfter(clock.instant())) {
            throw new IllegalArgumentException("취소 접수 시각의 상한은 현재 시각을 넘을 수 없습니다.");
        }
        var rows = queryPort.findMembers(query, query.limit() + 1);
        var members = rows.stream().limit(query.limit())
            .map(row -> new Member(row.memberId(), row.canceledOrderCount(), row.lastRequestedAt()))
            .toList();
        return new RepeatedCancellationMemberInfo(members, rows.size() > query.limit());
    }
}
