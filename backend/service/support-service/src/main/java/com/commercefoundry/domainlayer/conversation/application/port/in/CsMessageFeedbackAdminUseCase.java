package com.commercefoundry.domainlayer.conversation.application.port.in;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackAiAnswerPage;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackCreated;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackImprovementPage;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackReasonSummary;
import com.commercefoundry.domainlayer.conversation.domain.model.CsMessageFeedbackReason;
import java.time.LocalDate;

/** 운영자 AI 답변 피드백 어드민 API(#472). 인가(CS_MANAGE · CS_READ)는 진입 어댑터가 먼저 확인한다. */
public interface CsMessageFeedbackAdminUseCase {

    /**
     * 그 대화의 AI 메시지에 운영자 피드백을 남긴다. {@code reviewerMemberId} 는 토큰의 회원 아이디다.
     * 새로 만들면 {@code created=true}, 같은 운영자가 같은 사유 · 메모로 이미 남겼으면 기존 행 {@code created=false}, 다르면 409 {@code SUPPORT_031}.
     */
    CsMessageFeedbackCreated create(long conversationId, long messageId, long reviewerMemberId, CsMessageFeedbackReason reason, String memo);

    /** 서울 날짜 {@code [from, to)}(1~92일)의 개선 목록. {@code cursor} 는 직전 응답의 {@code nextCursor}(첫 페이지 null). */
    CsMessageFeedbackImprovementPage readImprovements(LocalDate from, LocalDate to, int size, String cursor);

    /** 서울 날짜 {@code [from, to)}(1~92일)의 사유별 집계. */
    CsMessageFeedbackReasonSummary readReasonSummary(LocalDate from, LocalDate to);

    /**
     * 대화의 AI 답변을 순번 {@code cursor} 다음부터 오름차순으로 {@code size} 건 읽고, {@code reviewerMemberId}(토큰의 회원 아이디) 본인의 피드백을 붙인다.
     * 커서 · 크기 · 대화 없음 판정은 어드민 메시지 목록과 같다(400 {@code SUPPORT_114} · {@code SUPPORT_115}, 404 {@code SUPPORT_010}).
     */
    CsMessageFeedbackAiAnswerPage readAiAnswers(long conversationId, long reviewerMemberId, long cursor, int size);
}
