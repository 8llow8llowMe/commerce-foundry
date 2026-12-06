package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.command.OrderOverdueFulfillmentQuery;
import com.commercefoundry.domainlayer.order.application.info.OrderOverdueFulfillmentInfo;
import com.commercefoundry.domainlayer.order.application.info.OrderOverdueFulfillmentInfo.Candidate;
import com.commercefoundry.domainlayer.order.application.port.in.OrderOverdueFulfillmentUseCase;
import com.commercefoundry.domainlayer.order.application.port.out.OrderOverdueFulfillmentQueryPort;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class OrderOverdueFulfillmentProcessor implements OrderOverdueFulfillmentUseCase {

    private final OrderOverdueFulfillmentQueryPort queryPort;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW, isolation = Isolation.REPEATABLE_READ, timeout = 5)
    public OrderOverdueFulfillmentInfo read(OrderOverdueFulfillmentQuery query) {
        if (query.cutoffExclusive().isAfter(clock.instant())) {
            throw new IllegalArgumentException("승인 시각의 상한은 현재 시각을 넘을 수 없습니다.");
        }
        var rows = queryPort.findCandidates(query, query.limit() + 1);
        var candidates = rows.stream().limit(query.limit()).map(row -> new Candidate(row.orderId(), row.approvedAt())).toList();
        return new OrderOverdueFulfillmentInfo(candidates, rows.size() > query.limit(), queryPort.existsWithoutApprovalEvidence());
    }
}
