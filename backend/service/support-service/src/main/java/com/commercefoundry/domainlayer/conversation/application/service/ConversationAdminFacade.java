package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.SupportAdminAuditProcessor;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationAdminResponses;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.ConversationAdminPresenter;
import com.commercefoundry.domainlayer.conversation.application.command.ConversationStatusChangeCommand;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.model.ConversationAdminQuery;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationAdminUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAssignmentEligibilityProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationAdminProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.persistence.dto.PageResponse;
import java.time.Clock;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 어드민 상담 큐 · 수락 · 상태 변경(#471 A2). 트랜잭션을 열지 않는다 — Processor 가 시도마다 새 트랜잭션을 연다.
 *
 * <p>낙관 충돌(SUPPORT_013)은 최대 3번까지 새 트랜잭션으로 다시 시도한다. 다시 읽은 대화가 이미 다른 상담원 몫이면
 * Processor 가 SUPPORT_021 로 끝낸다. 감사는 최종 결과(성공 · 실패) 한 줄만 남긴다.
 */
@Service
@RequiredArgsConstructor
public class ConversationAdminFacade implements ConversationAdminUseCase {
    static final int MAX_ATTEMPTS = 3;

    private final ConversationAdminProcessor processor;
    private final ConversationAdminPresenter presenter;
    private final SupportAdminAuditProcessor audit;
    private final Clock clock;
    private final ConversationAssignmentEligibilityProcessor eligibility;
    private final com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor streams;

    @Override
    public PageResponse<ConversationAdminResponses.Summary> list(ConversationAdminQuery query, long actor) {
        ConversationStatus status = query.status() == null ? ConversationStatus.WAITING_AGENT : query.status();
        return presenter.toPage(processor.list(status, query.mine() ? actor : null, query.page(), query.size(), query.handoffWindow(),
            query.category(), query.urgency()));
    }

    @Override
    public ConversationAdminResponses.Detail get(long conversationId) {
        return presenter.toDetail(processor.get(conversationId));
    }

    @Override
    public ConversationAdminResponses.Detail assign(long conversationId, long actor) {
        statusChanged(audited(() -> retrying(() -> processor.assign(conversationId, actor, clock.instant())), ok -> audit.assigned(actor, conversationId, ok)));
        return get(conversationId);
    }

    @Override
    public ConversationAdminResponses.Detail assignTo(long conversationId, long assigneeMemberId, long actor) {
        var summary = audited(() -> {
            var expected = processor.assignmentState(conversationId);
            eligibility.requireEligible(assigneeMemberId);
            return retrying(() -> processor.assignTo(conversationId, assigneeMemberId, actor, expected, clock.instant()));
        }, ok -> audit.assigned(actor, conversationId, ok));
        statusChanged(summary);
        return get(conversationId);
    }

    @Override
    public ConversationAdminResponses.Detail changeStatus(long conversationId, ConversationStatusChangeCommand command, long actor) {
        audited(() -> retrying(() -> processor.changeStatus(conversationId, command.target(), actor, clock.instant())),
            ok -> audit.statusChanged(actor, conversationId, ok)).ifPresent(this::statusChanged);
        return get(conversationId);
    }

    /** 고객 실시간 연결(#470 PR-1a) — Processor 트랜잭션이 커밋된 뒤라 바로 전달된다. */
    private void statusChanged(com.commercefoundry.domainlayer.conversation.application.info.ConversationAdminSummaryInfo summary) {
        streams.publishAfterCommit(com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamEvent.statusChanged(
            summary.id(), summary.status(), summary.lastSeq()));
    }

    @Override
    public ConversationAdminResponses.MessagePage messages(long conversationId, long cursor, int size) {
        return presenter.toMessagePage(processor.messages(conversationId, cursor, size));
    }

    // 낙관 재시도를 하지 않는다 — 잠금 경합(SUPPORT_012)은 같은 멱등 키로 다시 보내면 된다
    @Override
    public ConversationAdminResponses.Message sendMessage(long conversationId, String key, String content, long actor) {
        var message = audited(() -> processor.sendMessage(conversationId, actor, key, content), ok -> audit.messageSent(actor, conversationId, ok));
        streams.publishAfterCommit(com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor.messageCreated(message));
        return presenter.toMessage(message);
    }

    private static <T> T retrying(Supplier<T> attempt) {
        for (int tries = 1; ; tries++) {
            try {
                return attempt.get();
            } catch (ConversationException exception) {
                if (exception.getErrorCode() != ConversationErrorCode.CONCURRENTLY_CHANGED || tries >= MAX_ATTEMPTS) {
                    throw exception;
                }
            }
        }
    }

    private static <T> T audited(Supplier<T> work, Consumer<Boolean> record) {
        T result;
        try {
            result = work.get();
        } catch (RuntimeException exception) {
            record.accept(false);
            throw exception;
        }
        record.accept(true);
        return result;
    }
}
