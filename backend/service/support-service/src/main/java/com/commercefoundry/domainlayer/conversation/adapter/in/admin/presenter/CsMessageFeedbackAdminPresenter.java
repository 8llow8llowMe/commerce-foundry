package com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter;

import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackAiAnswer;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackAiAnswerPage;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackCreated;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackImprovementItem;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackImprovementPage;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackMine;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackReasonCount;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.CsMessageFeedbackAdminResponses.CsMessageFeedbackReasonSummary;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackAdminItemInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackAdminPageInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackAiAnswerInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackAiAnswerPageInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackReasonCountInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackReasonSummaryInfo;
import com.commercefoundry.domainlayer.conversation.application.info.CsMessageFeedbackRegistrationInfo;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.stereotype.Component;

/** 운영자 AI 답변 피드백 Info → 어드민 응답(#472). 식별자 long → String, 사유 enum → metadata, 커서 → 불투명 문자열을 여기서 바꾼다. */
@Component
public class CsMessageFeedbackAdminPresenter {

    public CsMessageFeedbackCreated toCreated(CsMessageFeedbackRegistrationInfo info) {
        return new CsMessageFeedbackCreated(String.valueOf(info.feedbackId()), String.valueOf(info.conversationId()), String.valueOf(info.messageId()),
            info.reason().toMetadata(), info.maskedMemo(), info.createdAt(), info.created());
    }

    public CsMessageFeedbackImprovementPage toImprovementPage(CsMessageFeedbackAdminPageInfo page) {
        return new CsMessageFeedbackImprovementPage(page.items().stream().map(CsMessageFeedbackAdminPresenter::toItem).toList(),
            page.nextCursor() == null ? null : page.nextCursor().encode());
    }

    public CsMessageFeedbackAiAnswerPage toAiAnswerPage(CsMessageFeedbackAiAnswerPageInfo page) {
        return new CsMessageFeedbackAiAnswerPage(page.answers().stream().map(CsMessageFeedbackAdminPresenter::toAnswer).toList(), page.hasNext(),
            page.nextCursor());
    }

    /** 날짜 · 시간대는 요청 그대로 되돌린다 — Info 의 UTC 경계가 아니라 운영자가 고른 서울 날짜로 읽힌다. */
    public CsMessageFeedbackReasonSummary toReasonSummary(LocalDate from, LocalDate to, ZoneId zone, CsMessageFeedbackReasonSummaryInfo info) {
        return new CsMessageFeedbackReasonSummary(from, to, zone.getId(), info.reasons().stream().map(CsMessageFeedbackAdminPresenter::toCount).toList(),
            info.flaggedMessageCount(), info.feedbackCount());
    }

    private static CsMessageFeedbackImprovementItem toItem(CsMessageFeedbackAdminItemInfo item) {
        var feedback = item.feedback();
        return new CsMessageFeedbackImprovementItem(String.valueOf(feedback.feedbackId()), String.valueOf(feedback.conversationId()),
            String.valueOf(feedback.messageId()), feedback.reason().toMetadata(), feedback.maskedMemo(), feedback.createdAt(), item.messageContent());
    }

    private static CsMessageFeedbackAiAnswer toAnswer(CsMessageFeedbackAiAnswerInfo answer) {
        var mine = answer.myFeedback();
        return new CsMessageFeedbackAiAnswer(String.valueOf(answer.messageId()), answer.seq(), String.valueOf(answer.sourceCustomerMessageId()),
            answer.content(), answer.createdAt(), mine == null ? null
                : new CsMessageFeedbackMine(String.valueOf(mine.feedbackId()), mine.reason().toMetadata(), mine.maskedMemo(), mine.createdAt()));
    }

    private static CsMessageFeedbackReasonCount toCount(CsMessageFeedbackReasonCountInfo count) {
        return new CsMessageFeedbackReasonCount(count.reason().toMetadata(), count.flaggedMessageCount(), count.feedbackCount());
    }
}
