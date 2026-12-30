package com.commercefoundry.domainlayer.operationsassistant.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

@Schema(description = "운영 비서 탐지 결과 설명 조회")
public record AssistantFindingExplanationResponse(
    @Schema(description = "설명 아이디", example = "9250000000000001")
    String explanationId,

    @Schema(description = "상태 (QUEUED · RUNNING · RETRY_WAITING · SUCCEEDED · FAILED · CANCELLED · LEASE_EXPIRED)")
    CodeNameDescriptionMetadata status,

    @Schema(description = "설명한 탐지 종류")
    CodeNameDescriptionMetadata type,

    @Schema(description = "다시 시도할 시각. RETRY_WAITING 일 때만 있다", nullable = true)
    Instant retryScheduledAt,

    @Schema(description = "실패 안내 문구. FAILED 일 때만 있다", example = "AI 서비스에 연결하지 못했습니다. 잠시 후 다시 요청해 주세요.", nullable = true)
    String failureNotice,

    @Schema(description = "설명. SUCCEEDED 이고 저장된 설명을 확인했을 때만 있다", nullable = true)
    Explanation explanation
) {

    @Schema(name = "AssistantFindingExplanation", description = "탐지 결과 설명. 건수는 마지막으로 탐지를 실행했을 때의 결과다")
    public record Explanation(
        @Schema(description = "저장된 탐지 결과를 읽은 시각. 탐지를 실행한 시각이 아니다")
        Instant countedAt,

        @Schema(description = "마지막 탐지가 끝까지 실행됐는지 (COMPLETED · INCOMPLETE · NEVER_COMPLETED). COMPLETED 가 아니면 빠진 건이 있을 수 있다")
        CodeNameDescriptionMetadata scanState,

        @Schema(description = "마지막으로 탐지를 끝까지 실행한 시각. scanState 가 NEVER_COMPLETED 일 때만 없다", nullable = true)
        Instant lastCompleteScanAt,

        @Schema(description = "확인이 필요한(OPEN) 탐지 결과 수. scanState 가 NEVER_COMPLETED 이면 0 이어도 없다는 뜻이 아니라 아직 모른다는 뜻이다", example = "12")
        long openCount,

        @Schema(description = "심각도별 건수. 긴급 · 주의 · 안내 순서로 언제나 셋이고 없으면 0 이다")
        List<SeverityCount> severityCounts,

        @Schema(description = "화면에 순서대로 보여 줄 문장. COUNT · RULE 이 언제나 앞이고, 이어서 AI 가 고른 문장이 1 ~ 3개 온다. openCount 가 0 이면 앞의 둘뿐이다")
        List<Sentence> sentences,

        @Schema(description = "함께 보여 줄 안내 문구")
        List<String> notices
    ) {
    }

    @Schema(name = "AssistantFindingExplanationSeverityCount", description = "심각도별 건수")
    public record SeverityCount(
        @Schema(description = "심각도 (CRITICAL · WARNING · INFO)")
        CodeNameDescriptionMetadata severity,

        @Schema(description = "건수", example = "11")
        long count
    ) {
    }

    @Schema(name = "AssistantFindingExplanationSentence", description = "설명 문장. 모두 서버가 만든 문구다")
    public record Sentence(
        @Schema(description = "문장 코드 (COUNT · RULE · SEVERITY · WINDOW · UNIT · ALERT · NEXT)", example = "RULE")
        String code,

        @Schema(description = "문장", example = "결제 후 48시간이 지나도록 출고되지 않은 상품 준비중 주문을 찾는 규칙입니다.")
        String text
    ) {
    }
}
