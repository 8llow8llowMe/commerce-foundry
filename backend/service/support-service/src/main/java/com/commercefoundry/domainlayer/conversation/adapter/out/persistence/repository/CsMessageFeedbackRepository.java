package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.CsMessageFeedbackEntity;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface CsMessageFeedbackRepository extends JpaRepository<CsMessageFeedbackEntity, Long> {

    Optional<CsMessageFeedbackEntity> findByMessageIdAndReviewerMemberId(long messageId, long reviewerMemberId);

    List<CsMessageFeedbackEntity> findByCreatedAtGreaterThanEqualAndCreatedAtLessThanOrderByCreatedAtDescIdDesc(Instant fromInclusive, Instant toExclusive, Limit limit);

    @Query("""
        select f from CsMessageFeedbackEntity f
        where f.createdAt >= :fromInclusive and f.createdAt < :toExclusive
          and (f.createdAt, f.id) < (:cursorAt, :cursorId)
        order by f.createdAt desc, f.id desc
        """)
    List<CsMessageFeedbackEntity> findForImprovementAfter(Instant fromInclusive, Instant toExclusive, Instant cursorAt, long cursorId, Limit limit);
}
