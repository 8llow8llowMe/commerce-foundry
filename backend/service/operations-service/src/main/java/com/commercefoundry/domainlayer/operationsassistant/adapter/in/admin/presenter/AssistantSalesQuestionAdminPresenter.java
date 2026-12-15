package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.presenter;

import com.commercefoundry.common.dto.item.MoneyItem;
import com.commercefoundry.common.dto.metadata.CodeNameDescribable;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesQuestionResponse;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesQuestionResponse.Day;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesQuestionResponse.Evidence;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesQuestionResponse.Source;
import com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response.AssistantSalesQuestionSubmitResponse;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesAnswerView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionEvidence;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionResultView;
import com.commercefoundry.domainlayer.operationsassistant.application.info.AssistantSalesQuestionSubmissionInfo;
import java.util.List;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
public class AssistantSalesQuestionAdminPresenter {

    public AssistantSalesQuestionResponse toResponse(long questionId, AssistantSalesQuestionResultView view) {
        return new AssistantSalesQuestionResponse(Long.toString(questionId), JobState.valueOf(view.status().name()).toMetadata(),
            view.retryScheduledAt(), view.source() == null ? null : toSource(view.source()));
    }

    /** 접수 결과. 작업 종류 · 요청 키 · 저장 입력 원문은 싣지 않는다. */
    public AssistantSalesQuestionSubmitResponse toSubmitResponse(AssistantSalesQuestionSubmissionInfo info) {
        return new AssistantSalesQuestionSubmitResponse(Long.toString(info.questionId()), info.replayed(), PeriodUnit.valueOf(info.periodType()).toMetadata(),
            info.startDate(), info.endDate(), info.zone().getId(), info.currency().name());
    }

    private static Source toSource(AssistantSalesAnswerView source) {
        var scope = source.scope();
        return new Source(Long.toString(scope.sourceSalesReportJobId()), PeriodUnit.valueOf(scope.periodType()).toMetadata(),
            scope.startDate(), scope.endDate(), scope.zone(), scope.currency().name(), JobState.valueOf(source.sourceJobStatus().name()).toMetadata(),
            source.retryScheduledAt(), source.evidence() == null ? null : toEvidence(source.evidence()));
    }

    @Getter
    @RequiredArgsConstructor
    private enum PeriodUnit implements CodeNameDescribable {
        DAILY("일간", "매장 시간대의 하루입니다."),
        WEEKLY("주간", "매장 시간대의 월요일부터 일요일까지입니다."),
        MONTHLY("월간", "매장 시간대의 월 첫날부터 마지막 날까지입니다.");

        private final String displayName;
        private final String description;
    }

    private static Evidence toEvidence(AssistantSalesQuestionEvidence evidence) {
        EvidenceState state = switch (evidence.status()) {
            case AVAILABLE -> EvidenceState.AVAILABLE;
            case PARTIAL -> EvidenceState.PARTIAL;
            default -> EvidenceState.UNVERIFIED;
        };
        if (state == EvidenceState.UNVERIFIED) {
            return new Evidence(state.toMetadata(), null, null, List.of(), null);
        }
        var source = evidence.source();
        String currency = evidence.currency().name();
        var days = evidence.dailyNetSales().stream().map(day -> new Day(day.date(), MoneyItem.of(day.netAmount(), currency))).toList();
        var total = evidence.periodNetSales() == null ? null : MoneyItem.of(evidence.periodNetSales(), currency);
        return new Evidence(state.toMetadata(), Long.toString(source.reportId()), source.generatedAt(), days, total);
    }

    @Getter
    @RequiredArgsConstructor
    private enum JobState implements CodeNameDescribable {
        QUEUED("대기", "작업이 시작되기를 기다리고 있습니다."),
        RUNNING("실행 중", "작업이 진행 중입니다."),
        RETRY_WAITING("재시도 대기", "예약 시각에 작업을 다시 시도합니다."),
        SUCCEEDED("완료", "작업을 완료했습니다."),
        FAILED("실패", "작업을 끝내지 못했습니다. 확인이 필요하면 관리자에게 문의해 주세요."),
        CANCELLED("취소", "작업이 취소되었습니다."),
        LEASE_EXPIRED("실행 시간 만료", "실행 시간이 만료되어 작업을 끝내지 못했습니다."),
        UNAVAILABLE("확인 불가", "연결된 리포트 작업을 확인할 수 없습니다.");

        private final String displayName;
        private final String description;
    }

    @Getter
    @RequiredArgsConstructor
    private enum EvidenceState implements CodeNameDescribable {
        AVAILABLE("근거 확인", "요청한 기간 전체의 순매출을 확인했습니다."),
        PARTIAL("일부 근거 확인", "확인된 날짜의 순매출을 표시합니다."),
        UNVERIFIED("근거 확인 불가", "표시할 수 있는 저장 근거를 확인하지 못했습니다.");

        private final String displayName;
        private final String description;
    }
}
