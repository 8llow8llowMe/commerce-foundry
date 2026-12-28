package com.commercefoundry.domainlayer.conversation.application.service.processor;

import com.commercefoundry.domainlayer.conversation.application.info.ConversationInfo;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationEventRepositoryPort;
import com.commercefoundry.domainlayer.conversation.application.port.out.ConversationRepositoryPort;
import com.commercefoundry.domainlayer.conversation.domain.model.Conversation;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Clock;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 탈퇴한 회원의 열린 상담 종료(#1932). 대화 행만 잠그고 상태와 전이 기록을 한 트랜잭션에 쓴다. 메시지 · 담당자 · 이관 칸은 그대로 둔다.
 *
 * <p>메시지 저장과 겹치면 다른 쓰기처럼 바로 실패하지 않고 기다린다 — 상담 중인 대화에서 재시도만 되풀이하다 DLT 로 가지 않게.
 */
@Component
@RequiredArgsConstructor
public class ConversationWithdrawalProcessor {

    /** 잠금 대기를 포함한 상한(초). 넘으면 롤백하고 컨슈머가 다시 시도한다. */
    private static final int TIMEOUT_SECONDS = 5;

    private final ConversationRepositoryPort conversations;
    private final ConversationEventRepositoryPort events;
    private final SnowflakeIdGenerator ids;
    private final Clock clock;

    /** @return 종료한 대화. 열린 대화가 없거나 기다리는 사이 끝났으면 빈 값 */
    @Transactional(timeout = TIMEOUT_SECONDS)
    public Optional<ConversationInfo> close(long memberId) {
        return conversations.findOpenByMemberIdForUpdate(memberId).map(conversation -> {
            // 종료 시각은 탈퇴 시각이 아니라 지금이다 — 첫 종료 판정과 지표가 전이 기록의 시각 순서를 쓴다
            Conversation.Transition transition = conversation.systemClose(clock.instant());
            Conversation saved = conversations.saveAndFlush(transition.conversation());
            events.append(ids.generateId(), transition.event());
            return ConversationInfo.from(saved);
        });
    }
}
