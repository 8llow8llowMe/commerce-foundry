package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.adapter.in.internal.dto.response.ConversationHandoffObservationInternalResponse;
import com.commercefoundry.domainlayer.conversation.adapter.in.internal.presenter.ConversationHandoffObservationInternalPresenter;
import com.commercefoundry.domainlayer.conversation.application.model.HandoffObservationCursor;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationHandoffObservationInternalUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationHandoffObservationProcessor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 장기 미수락 상담 관측 (#471) — 외부 호출 없는 단일 조회라 Facade 에 읽기 트랜잭션을 건다. */
@Service
@RequiredArgsConstructor
public class ConversationHandoffObservationInternalFacade implements ConversationHandoffObservationInternalUseCase {

    private final ConversationHandoffObservationProcessor processor;
    private final ConversationHandoffObservationInternalPresenter presenter;

    @Override
    @Transactional(readOnly = true)
    public ConversationHandoffObservationInternalResponse observe(int minWaitMinutes, int size, HandoffObservationCursor after) {
        return presenter.toResponse(processor.observe(minWaitMinutes, size, after));
    }
}
