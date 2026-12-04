package com.commercefoundry.domainlayer.conversation.adapter.in.internal.presenter;

import com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.response.ConversationMetricsInternalResponse;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationMetricsCounts;
import java.time.Instant;
import org.springframework.stereotype.Component;

@Component
public class ConversationMetricsInternalPresenter {

    public ConversationMetricsInternalResponse toResponse(Instant from, Instant to, Instant asOf, ConversationMetricsCounts metrics) {
        // 상담원 이관 외 비율과 미확인 종료 전체를 계산할 관측 근거는 아직 없다.
        return new ConversationMetricsInternalResponse(from, to, asOf, metrics.receivedCount(), metrics.handoffRequestedCount(),
            metrics.handoffRate(), metrics.terminalCount(), metrics.resolvedCount(), metrics.closedCount(), metrics.unconfirmedAiClosureCandidateCount(),
            null, null, null);
    }
}
