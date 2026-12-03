package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEntity;
import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.custom.ConversationQueueCustomRepository;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import java.util.Optional;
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
}
