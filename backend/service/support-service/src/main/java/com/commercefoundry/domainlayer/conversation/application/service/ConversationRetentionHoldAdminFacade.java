package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.adminaudit.application.service.processor.SupportAdminAuditProcessor;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.dto.response.ConversationRetentionHoldAdminResponses.Holds;
import com.commercefoundry.domainlayer.conversation.adapter.in.admin.presenter.ConversationRetentionHoldAdminPresenter;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationRetentionHoldAdminUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationRetentionHoldProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReason;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationRetentionHoldReleaseReason;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 대화별 보존 보류 어드민 API(#470). 트랜잭션을 열지 않는다 — 감사는 Processor 의 커밋까지 끝난 결과 한 줄이다.
 * 바뀐 것이 없는 재요청(200)도 성공 한 줄이고, 사유는 감사 줄이 아니라 보류 행에 남는다.
 */
@Service
@RequiredArgsConstructor
public class ConversationRetentionHoldAdminFacade implements ConversationRetentionHoldAdminUseCase {
    private final ConversationRetentionHoldProcessor processor;
    private final ConversationRetentionHoldAdminPresenter presenter;
    private final SupportAdminAuditProcessor audit;

    @Override
    public Holds get(long conversationId) {
        return presenter.toHolds(processor.get(conversationId));
    }

    @Override
    public Result place(long conversationId, ConversationRetentionHoldReason reason, long actorMemberId) {
        var placed = audited(() -> processor.place(conversationId, reason, actorMemberId), ok -> audit.retentionHoldPlaced(actorMemberId, conversationId, ok));
        return new Result(placed.created(), presenter.toHolds(placed.state()));
    }

    @Override
    public Holds release(long conversationId, long holdId, ConversationRetentionHoldReleaseReason reason, long actorMemberId) {
        return presenter.toHolds(audited(() -> processor.release(conversationId, holdId, reason, actorMemberId),
            ok -> audit.retentionHoldReleased(actorMemberId, conversationId, ok)));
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
