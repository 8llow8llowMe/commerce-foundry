package com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response;

import com.commercefoundry.common.dto.metadata.CodeNameDescriptionMetadata;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 운영자 AI 답변 피드백 어드민 응답(#472). 스키마 이름이 다른 어드민 응답과 겹치지 않게 레코드 이름에 접두를 붙인다. */
public final class CsMessageFeedbackAdminResponses {

    private CsMessageFeedbackAdminResponses() {
    }

    @Schema(description = "등록한(또는 같은 내용으로 이미 있던) AI 답변 피드백 — 작성 운영자 아이디는 담지 않는다")
    public record CsMessageFeedbackCreated(
        @Schema(description = "피드백 아이디", example = "1234567890123456789")
        String feedbackId,

        @Schema(description = "대화 아이디", example = "1234567890123456789")
        String conversationId,

        @Schema(description = "피드백한 AI 메시지 아이디", example = "1234567890123456789")
        String messageId,

        @Schema(description = "피드백 사유",
            example = "{\"code\":\"WRONG_ANSWER\",\"name\":\"잘못된 답변\",\"description\":\"AI 답변의 내용이 사실이나 안내해야 할 정보와 다릅니다.\"}")
        CodeNameDescriptionMetadata reason,

        @Schema(description = "저장된 메모 — 개인정보를 가리고 앞뒤 공백을 없앤 값, 없으면 null", example = "환불 기간을 [PHONE] 로 안내함",
            nullable = true)
        String memo,

        @Schema(description = "작성 시각 (UTC, 마이크로초)")
        Instant createdAt,

        @Schema(description = "이번 요청이 새로 만들었으면 true(201), 같은 사유 · 메모의 기존 피드백을 돌려줬으면 false(200)")
        boolean created
    ) {
    }

    @Schema(description = "AI 답변 개선 목록 한 페이지 — 작성 시각 · 아이디 내림차순")
    public record CsMessageFeedbackImprovementPage(
        @Schema(description = "피드백 목록")
        List<CsMessageFeedbackImprovementItem> items,

        @Schema(description = "다음 페이지 커서 — 같은 from · to 와 함께 cursor 로 보낸다. 마지막 페이지면 null", nullable = true)
        String nextCursor
    ) {
    }

    @Schema(description = "AI 답변 개선 목록 한 건 — 작성 운영자 아이디는 담지 않는다(표시자 추적은 감사 로그)")
    public record CsMessageFeedbackImprovementItem(
        @Schema(description = "피드백 아이디", example = "1234567890123456789")
        String feedbackId,

        @Schema(description = "대화 아이디", example = "1234567890123456789")
        String conversationId,

        @Schema(description = "피드백한 AI 메시지 아이디", example = "1234567890123456789")
        String messageId,

        @Schema(description = "피드백 사유")
        CodeNameDescriptionMetadata reason,

        @Schema(description = "저장된(마스킹된) 메모, 없으면 null", nullable = true)
        String memo,

        @Schema(description = "작성 시각 (UTC, 마이크로초)")
        Instant createdAt,

        @Schema(description = "피드백한 AI 답변의 저장 본문 — 저장 때 개인정보를 가린 값. 메시지를 더 읽을 수 없으면 null", nullable = true)
        String messageContent
    ) {
    }

    @Schema(description = "대화의 AI 답변 한 페이지 — 순번 오름차순. 다음 조회에는 nextCursor 를 cursor 로 보낸다")
    public record CsMessageFeedbackAiAnswerPage(
        @Schema(description = "AI 답변 (순번 오름차순)")
        List<CsMessageFeedbackAiAnswer> answers,

        @Schema(description = "더 읽을 AI 답변이 있는지")
        boolean hasNext,

        @Schema(description = "다음 조회 커서 — 마지막 답변의 순번, 답변이 없으면 요청한 cursor 그대로", example = "20")
        long nextCursor
    ) {
    }

    @Schema(description = "대화의 AI 답변 한 건 — sourceCustomerMessageId 로 어드민 메시지 목록의 고객 메시지 옆에 놓는다")
    public record CsMessageFeedbackAiAnswer(
        @Schema(description = "AI 메시지 아이디 — 피드백 등록 경로의 messageId", example = "1234567890123456789")
        String messageId,

        @Schema(description = "대화 안 순번 (1부터)", example = "4")
        long seq,

        @Schema(description = "이 답변을 만든 같은 대화의 고객 메시지 아이디", example = "1234567890123456788")
        String sourceCustomerMessageId,

        @Schema(description = "AI 답변의 저장 본문 — 저장 때 개인정보를 가린 값")
        String content,

        @Schema(description = "저장 시각 (UTC, 마이크로초)")
        Instant createdAt,

        @Schema(description = "요청한 운영자 본인이 이 답변에 남긴 피드백, 없으면 null. 다른 운영자의 피드백은 담지 않는다", nullable = true)
        CsMessageFeedbackMine myFeedback
    ) {
        @Override
        public String toString() {
            return "CsMessageFeedbackAiAnswer[messageId=" + messageId + ", seq=" + seq + "]";
        }
    }

    @Schema(description = "요청한 운영자 본인이 남긴 AI 답변 피드백 — 작성 운영자 아이디는 담지 않는다")
    public record CsMessageFeedbackMine(
        @Schema(description = "피드백 아이디", example = "1234567890123456789")
        String feedbackId,

        @Schema(description = "피드백 사유")
        CodeNameDescriptionMetadata reason,

        @Schema(description = "저장된(마스킹된) 메모, 없으면 null", nullable = true)
        String memo,

        @Schema(description = "작성 시각 (UTC, 마이크로초)")
        Instant createdAt
    ) {
        /** 자유 입력 메모는 문자열 표현에 넣지 않는다. */
        @Override
        public String toString() {
            return "CsMessageFeedbackMine[feedbackId=" + feedbackId + ", reason=" + (reason == null ? null : reason.code()) + ", memoPresent=" + (memo != null)
                + ", createdAt=" + createdAt + "]";
        }
    }

    @Schema(description = "작성 시각 [from, to) 의 AI 답변 피드백 사유별 집계. 대표값은 flaggedMessageCount(서로 다른 메시지 수)다. "
        + "\"잘못된 안내\" 지표는 WRONG_ANSWER 행만 뜻하고 NO_EVIDENCE(근거 없음)는 따로 본다")
    public record CsMessageFeedbackReasonSummary(
        @Schema(description = "시작 날짜(포함, 서울)", example = "2026-11-01")
        LocalDate from,

        @Schema(description = "끝 날짜(제외, 서울)", example = "2026-12-01")
        LocalDate to,

        @Schema(description = "날짜를 해석한 시간대", example = "Asia/Seoul")
        String zone,

        @Schema(description = "사유별 집계 — WRONG_ANSWER · NO_EVIDENCE · POLICY_VIOLATION 순서로 항상 모두 담고, 피드백이 없는 사유는 0")
        List<CsMessageFeedbackReasonCount> reasons,

        @Schema(description = "사유와 무관하게 센 서로 다른 피드백 메시지 수 — 한 메시지가 운영자별로 다른 사유를 받으면 사유별 합보다 작다", example = "7")
        long flaggedMessageCount,

        @Schema(description = "피드백 행 수(운영자 표시 수) 합계 — 같은 메시지를 운영자 둘이 표시하면 2", example = "9")
        long feedbackCount
    ) {
    }

    @Schema(description = "한 사유의 피드백 집계")
    public record CsMessageFeedbackReasonCount(
        @Schema(description = "피드백 사유")
        CodeNameDescriptionMetadata reason,

        @Schema(description = "이 사유로 표시된 서로 다른 메시지 수(대표값). WRONG_ANSWER 행이 \"잘못된 안내\" 지표다", example = "4")
        long flaggedMessageCount,

        @Schema(description = "이 사유의 피드백 행 수(운영자 표시 수)", example = "5")
        long feedbackCount
    ) {
    }
}
