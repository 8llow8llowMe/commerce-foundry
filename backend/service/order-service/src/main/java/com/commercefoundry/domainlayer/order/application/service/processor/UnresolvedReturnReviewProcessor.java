package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.command.UnresolvedReturnReviewQuery;
import com.commercefoundry.domainlayer.order.application.info.UnresolvedReturnReviewInfo;
import com.commercefoundry.domainlayer.order.application.info.UnresolvedReturnReviewInfo.Candidate;
import com.commercefoundry.domainlayer.order.application.port.in.UnresolvedReturnReviewUseCase;
import com.commercefoundry.domainlayer.order.application.port.out.UnresolvedReturnReviewQueryPort;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class UnresolvedReturnReviewProcessor implements UnresolvedReturnReviewUseCase {

    private final UnresolvedReturnReviewQueryPort queryPort;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW, timeout = 5)
    public UnresolvedReturnReviewInfo read(UnresolvedReturnReviewQuery query) {
        if (query.cutoffExclusive().isAfter(clock.instant())) {
            throw new IllegalArgumentException("반품 접수 시각의 상한은 현재 시각을 넘을 수 없습니다.");
        }
        var rows = queryPort.findCandidates(query, query.limit() + 1);
        var candidates = rows.stream().limit(query.limit())
            .map(row -> new Candidate(row.claimId(), row.orderId(), row.status(), row.requestedAt(), row.approvedAt(), row.attemptCount(), row.nextAttemptAt()))
            .toList();
        return new UnresolvedReturnReviewInfo(candidates, rows.size() > query.limit());
    }
}
