package com.commercefoundry.domainlayer.order.application.service.processor;

import com.commercefoundry.domainlayer.order.application.command.SharedShippingAddressGroupQuery;
import com.commercefoundry.domainlayer.order.application.info.SharedShippingAddressGroupInfo;
import com.commercefoundry.domainlayer.order.application.info.SharedShippingAddressGroupInfo.Group;
import com.commercefoundry.domainlayer.order.application.port.in.SharedShippingAddressGroupUseCase;
import com.commercefoundry.domainlayer.order.application.port.out.SharedShippingAddressGroupQueryPort;
import java.time.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class SharedShippingAddressGroupProcessor implements SharedShippingAddressGroupUseCase {

    private final SharedShippingAddressGroupQueryPort queryPort;
    private final Clock clock;

    /** 집계 한 문장이다. 트랜잭션 제한 시간(5초)이 그 문장의 질의 제한 시간으로도 걸린다. */
    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW, timeout = 5)
    public SharedShippingAddressGroupInfo read(SharedShippingAddressGroupQuery query) {
        if (query.cutoffExclusive().isAfter(clock.instant())) {
            throw new IllegalArgumentException("주문 생성 시각의 상한은 현재 시각을 넘을 수 없습니다.");
        }
        var rows = queryPort.findGroups(query, query.limit() + 1);
        var groups = rows.stream().limit(query.limit())
            .map(row -> new Group(row.representativeOrderId(), row.memberCount(), row.lastOrderedAt()))
            .toList();
        return new SharedShippingAddressGroupInfo(groups, rows.size() > query.limit());
    }
}
