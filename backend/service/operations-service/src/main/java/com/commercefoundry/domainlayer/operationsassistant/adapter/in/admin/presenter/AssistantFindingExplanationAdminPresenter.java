package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter;

import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantFindingExplanationResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantFindingExplanationSubmitResponse;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantFindingExplanationResultView.Explanation;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingOpenCounts;
import com.commercefoundry.domainlayer.operationsassistant.domain.model.AssistantFindingType;
import java.util.List;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
public class AssistantFindingExplanationAdminPresenter {

    public AssistantFindingExplanationSubmitResponse toSubmitResponse(long explanationId, boolean replayed, AssistantFindingType type) {
        return new AssistantFindingExplanationSubmitResponse(Long.toString(explanationId), replayed, type.toMetadata());
    }

    public AssistantFindingExplanationResponse toResponse(long explanationId, AssistantFindingExplanationResultView view) {
        return new AssistantFindingExplanationResponse(Long.toString(explanationId), ExplanationState.valueOf(view.status().name()).toMetadata(),
            view.type().toMetadata(), view.retryScheduledAt(), view.failureNotice(),
            view.explanation() == null ? null : toExplanation(view.explanation(), view.notices()));
    }

    private static AssistantFindingExplanationResponse.Explanation toExplanation(Explanation explanation, List<String> notices) {
        var snapshot = explanation.snapshot();
        var counts = snapshot.counts();
        return new AssistantFindingExplanationResponse.Explanation(explanation.countedAt(), snapshot.scanState().toMetadata(), snapshot.lastCompleteScanAt(),
            counts.total(),
            AssistantFindingOpenCounts.MOST_URGENT_FIRST.stream()
                .map(severity -> new AssistantFindingExplanationResponse.SeverityCount(severity.toMetadata(), counts.count(severity))).toList(),
            explanation.sentences().stream()
                .map(sentence -> new AssistantFindingExplanationResponse.Sentence(sentence.code().name(), sentence.text())).toList(),
            notices);
    }

    @Getter
    @RequiredArgsConstructor
    private enum ExplanationState implements CodeNameDescribable {
        QUEUED("대기", "설명을 만들 차례를 기다리고 있습니다."),
        RUNNING("만드는 중", "탐지 결과를 세고 설명을 만들고 있습니다."),
        RETRY_WAITING("재시도 대기", "예약한 시각에 다시 시도합니다."),
        SUCCEEDED("완료", "설명을 만들었습니다."),
        FAILED("실패", "설명을 만들지 못했습니다."),
        CANCELLED("취소", "설명 요청이 취소되었습니다."),
        LEASE_EXPIRED("실행 시간 만료", "처리하던 서버의 응답이 끊겨 설명을 만들지 못했습니다. 새로 요청해 주세요.");

        private final String displayName;
        private final String description;
    }
}
