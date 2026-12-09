package com.commercefoundry.domainlayer.campaign.application.service.facade;

import com.commercefoundry.domainlayer.campaign.application.command.MarketingDeliveryHistoryQuery;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryPage.Item;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryWithExecution;
import com.commercefoundry.domainlayer.campaign.application.info.MarketingDeliveryHistoryWithExecution.ExecutionStatus;
import com.commercefoundry.domainlayer.campaign.application.port.in.MarketingDeliveryHistoryUseCase;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryHistoryProcessor;
import com.commercefoundry.domainlayer.campaign.application.service.processor.MarketingDeliveryJobProcessor;
import com.commercefoundry.domainlayer.job.application.service.processor.JobSystemObservationReadProcessor;
import com.commercefoundry.domainlayer.job.domain.model.JobSystemExecutionStatus;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MarketingDeliveryHistoryFacade implements MarketingDeliveryHistoryUseCase {

    private final MarketingDeliveryHistoryProcessor history;
    private final JobSystemObservationReadProcessor jobs;

    /** 호출자가 발송 결과를 쓰는 중이어도 독립 트랜잭션에서 커밋된 상태를 관측한다. */
    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public MarketingDeliveryHistoryPage read(MarketingDeliveryHistoryQuery query) {
        return history.read(query);
    }

    /** 예약과 자동 작업을 같은 커밋 스냅숏에서 읽는다. */
    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW, isolation = Isolation.REPEATABLE_READ)
    public MarketingDeliveryHistoryWithExecution readWithExecution(MarketingDeliveryHistoryQuery query) {
        var page = history.read(query);
        if (page.items().isEmpty()) {
            return new MarketingDeliveryHistoryWithExecution(page, Map.of());
        }

        var deliveryIdsByKey = page.items().stream()
            .collect(Collectors.toMap(item -> MarketingDeliveryJobProcessor.dedupKeyOf(item.deliveryId()), Item::deliveryId));
        var executionByDeliveryId = new HashMap<Long, ExecutionStatus>();
        jobs.findUniqueExecutionStatuses(MarketingDeliveryJobProcessor.TYPE, deliveryIdsByKey.keySet())
            .forEach((key, status) -> executionByDeliveryId.put(deliveryIdsByKey.get(key), toExecutionStatus(status)));
        return new MarketingDeliveryHistoryWithExecution(page, executionByDeliveryId);
    }

    private static ExecutionStatus toExecutionStatus(JobSystemExecutionStatus status) {
        return switch (status) {
            case QUEUED -> ExecutionStatus.QUEUED;
            case RETRY_WAITING -> ExecutionStatus.RETRY_WAITING;
            case RUNNING -> ExecutionStatus.RUNNING;
            case FAILED -> ExecutionStatus.FAILED;
            case SUCCEEDED -> ExecutionStatus.SUCCEEDED;
            case CANCELLED -> ExecutionStatus.CANCELLED;
        };
    }
}
