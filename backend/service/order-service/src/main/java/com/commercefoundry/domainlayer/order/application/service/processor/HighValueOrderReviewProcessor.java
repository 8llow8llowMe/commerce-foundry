package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.command.HighValueOrderReviewQuery;
import com.commercefoundry.domainlayer.order.application.info.HighValueOrderReviewInfo;
import com.commercefoundry.domainlayer.order.application.info.HighValueOrderReviewInfo.Candidate;
import com.commercefoundry.domainlayer.order.application.port.in.HighValueOrderReviewUseCase;
import com.commercefoundry.domainlayer.order.application.port.out.HighValueOrderReviewQueryPort;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class HighValueOrderReviewProcessor implements HighValueOrderReviewUseCase {

    private final HighValueOrderReviewQueryPort queryPort;
    private final Clock clock;

    /** 조회 한 문장이다. 트랜잭션 제한 시간(5초)이 그 문장의 질의 제한 시간으로도 걸린다. */
    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW, timeout = 5)
    public HighValueOrderReviewInfo read(HighValueOrderReviewQuery query) {
        if (query.cutoffExclusive().isAfter(clock.instant())) {
            throw new IllegalArgumentException("주문 생성 시각의 상한은 현재 시각을 넘을 수 없습니다.");
        }
        var rows = queryPort.findCandidates(query, query.limit() + 1);
        var candidates = rows.stream().limit(query.limit())
            .map(row -> new Candidate(row.orderId(), row.orderedAt()))
            .toList();
        return new HighValueOrderReviewInfo(candidates, rows.size() > query.limit());
    }
}
