package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.custom.ConversationQueueCustomRepository;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface ConversationRepository extends JpaRepository<ConversationEntity, Long>, ConversationQueueCustomRepository {
    @Query("select c.lastSeq from ConversationEntity c where c.id = :id and c.memberId = :memberId")
    Optional<Long> findLastSeqByIdAndMemberId(long id, long memberId);
    @Query("select c.lastSeq from ConversationEntity c where c.id = :id and c.guestSessionId = :guestSessionId")
    Optional<Long> findLastSeqByIdAndGuestSessionId(long id, long guestSessionId);
    Optional<ConversationEntity> findByIdAndMemberId(long id, long memberId);
    Optional<ConversationEntity> findByOpenMemberId(long openMemberId);
    Optional<ConversationEntity> findByOpenGuestSessionId(long openGuestSessionId);
    Optional<ConversationEntity> findByIdAndGuestSessionId(long id, long guestSessionId);
    @Query("select c.id from ConversationEntity c where c.id = :id and c.memberId = :memberId")
    Optional<Long> findIdByIdAndMemberId(long id, long memberId);
    @Query("select c.id from ConversationEntity c where c.id = :id and c.guestSessionId = :guestSessionId")
    Optional<Long> findIdByIdAndGuestSessionId(long id, long guestSessionId);
    Page<ConversationEntity> findByStatus(ConversationStatus status, Pageable pageable);
    Page<ConversationEntity> findByStatusAndAssigneeMemberId(ConversationStatus status, long assigneeMemberId, Pageable pageable);

    /**
     * 장기 미수락 관측(#471) — 아이디 · 이관 요청 시각만 읽는다. 상태 등호 + 요청 시각 범위 + (요청 시각, 아이디) 정렬이라
     * {@code idx_support_conversation_status_handoff_requested_at_id} 를 정렬 없이 앞에서부터 읽는다.
     */
    @Query("""
        select c.id as conversationId, c.handoffRequestedAt as handoffRequestedAt from ConversationEntity c
        where c.status = :status and c.handoffRequestedAt <= :requestedAtOrBefore
        order by c.handoffRequestedAt asc, c.id asc
        """)
    List<HandoffWaitingRow> findHandoffWaitingRows(ConversationStatus status, Instant requestedAtOrBefore, Limit limit);

    interface HandoffWaitingRow {
        Long getConversationId();

        Instant getHandoffRequestedAt();
    }
}
