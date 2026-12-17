package com.commercefoundry.domainlayer.conversation.application.service;

import com.commercefoundry.domainlayer.conversation.adapter.in.web.dto.response.ConversationWebResponses;
import com.commercefoundry.domainlayer.conversation.adapter.in.web.presenter.ConversationWebPresenter;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationErrorCode;
import com.commercefoundry.domainlayer.conversation.application.exception.ConversationException;
import com.commercefoundry.domainlayer.conversation.application.info.ConversationStreamSnapshotInfo;
import com.commercefoundry.domainlayer.conversation.application.port.in.ConversationStreamUseCase;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationHandoffNoticeProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationProcessor;
import com.commercefoundry.domainlayer.conversation.application.service.processor.ConversationStreamProcessor;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStreamGrant;
import com.commercefoundry.domainlayer.guestsession.application.service.processor.GuestSessionProcessor;
import com.commercefoundry.domainlayer.guestsession.domain.model.GuestSessionIdentity;
import com.commercefoundry.global.properties.SupportStreamProperties;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 상담 실시간 연결 (#470 PR-1a). 소유 확인 · 재구독은 짧은 DB 트랜잭션, 티켓 저장 · 소비(Redis)는 그 밖이다.
 * 비회원 소유 확인은 자격 잠금이 필요해 쓰기 트랜잭션이다(대화 조회와 같다 — {@code ConversationWebFacade}).
 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class ConversationStreamFacade implements ConversationStreamUseCase {

    static final String STREAM_PATH = "/ws/v1/support";

    private final ConversationProcessor conversations;
    private final ConversationStreamProcessor streams;
    private final ConversationHandoffNoticeProcessor notices;
    private final GuestSessionProcessor guests;
    private final ConversationWebPresenter presenter;
    private final PlatformTransactionManager transactionManager;
    private final SupportStreamProperties properties;

    @Override
    public ConversationWebResponses.StreamTicket issueTicket(long conversationId, Long memberId, String guestToken) {
        ConversationStreamGrant grant = new TransactionTemplate(transactionManager).execute(status -> {
            if (memberId != null) {
                conversations.getForMember(conversationId, memberId);
                return ConversationStreamGrant.member(conversationId, memberId);
            }
            GuestSessionIdentity guest = guests.resolveForUpdate(guestToken);
            conversations.getForGuest(conversationId, guest);
            return ConversationStreamGrant.guest(conversationId, guest.id(), guest.expiresAt());
        });
        return new ConversationWebResponses.StreamTicket(streams.issue(grant), STREAM_PATH, properties.ticketTtl().toSeconds());
    }

    @Override
    public Optional<ConversationStreamGrant> open(String ticket) {
        return streams.consume(ticket);
    }

    @Override
    public ConversationWebResponses.StreamSnapshot snapshot(ConversationStreamGrant grant, long afterSeq) {
        TransactionTemplate replay = new TransactionTemplate(transactionManager);
        replay.setReadOnly(!grant.guest());
        ConversationStreamSnapshotInfo snapshot = replay.execute(status -> {
            if (grant.guest() && !guests.isActiveForUpdate(grant.guestSessionId())) {
                throw new ConversationException(ConversationErrorCode.NOT_FOUND);
            }
            return streams.snapshot(grant, afterSeq);
        });
        // 대화 상태는 REST 상세와 같은 모양이다 — 상담원 대기 안내(#471)도 같이 계산한다. 다른 프레임(이벤트)은 바꾸지 않는다
        return presenter.snapshot(snapshot, notices.noticeFor(snapshot.conversation()).orElse(null));
    }
}
