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
    @Query("select c.id from ConversationEntity c where c.openMemberId = :memberId")
    Optional<Long> findIdByOpenMemberId(long memberId);
    Optional<ConversationEntity> findByOpenGuestSessionId(long openGuestSessionId);
    Optional<ConversationEntity> findByIdAndGuestSessionId(long id, long guestSessionId);
    @Query("select c.id from ConversationEntity c where c.id = :id and c.memberId = :memberId")
    Optional<Long> findIdByIdAndMemberId(long id, long memberId);
    @Query("select c.id from ConversationEntity c where c.id = :id and c.guestSessionId = :guestSessionId")
    Optional<Long> findIdByIdAndGuestSessionId(long id, long guestSessionId);
    Page<ConversationEntity> findByStatus(ConversationStatus status, Pageable pageable);
    Page<ConversationEntity> findByStatusAndAssigneeMemberId(ConversationStatus status, long assigneeMemberId, Pageable pageable);

    /** 회원의 직전 대화(#1783) — 아이디(Snowflake) 내림차순이라 {@code idx_support_conversation_member_id_id} 를 뒤에서부터 읽는다. */
    @Query("select c from ConversationEntity c where c.memberId = :memberId and c.id < :beforeId order by c.id desc")
    List<ConversationEntity> findPreviousByMemberId(long memberId, long beforeId, Limit limit);

    /** 비회원 세션의 직전 대화(#1783) — {@code idx_support_conversation_guest_session_id_id} 를 뒤에서부터 읽는다. */
    @Query("select c from ConversationEntity c where c.guestSessionId = :guestSessionId and c.id < :beforeId order by c.id desc")
    List<ConversationEntity> findPreviousByGuestSessionId(long guestSessionId, long beforeId, Limit limit);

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

    /**
     * {@link #findHandoffWaitingRows} 의 keyset 다음 페이지 — (요청 시각, 아이디)가 커서보다 뒤인 행만. 같은 인덱스를 커서 지점부터 범위로 읽는다.
     * {@code c.handoffRequestedAt >= :afterRequestedAt} 는 뒤 OR 조건에 이미 담긴 하한을 따로 적어 인덱스 범위 시작으로 쓰이게 한다.
     */
    @Query("""
        select c.id as conversationId, c.handoffRequestedAt as handoffRequestedAt from ConversationEntity c
        where c.status = :status and c.handoffRequestedAt <= :requestedAtOrBefore
          and c.handoffRequestedAt >= :afterRequestedAt
          and (c.handoffRequestedAt > :afterRequestedAt or (c.handoffRequestedAt = :afterRequestedAt and c.id > :afterConversationId))
        order by c.handoffRequestedAt asc, c.id asc
        """)
    List<HandoffWaitingRow> findHandoffWaitingRowsAfter(
        ConversationStatus status, Instant requestedAtOrBefore, Instant afterRequestedAt, long afterConversationId, Limit limit);

    interface HandoffWaitingRow {
        Long getConversationId();

        Instant getHandoffRequestedAt();
    }
}
