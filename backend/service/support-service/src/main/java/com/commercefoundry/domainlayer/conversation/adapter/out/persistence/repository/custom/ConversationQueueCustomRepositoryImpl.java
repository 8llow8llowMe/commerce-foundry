package com.commercefoundry.domainlayer.conversation.adapter.out.persistence.repository.custom;

import static com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.QConversationEntity.conversationEntity;

import com.commercefoundry.domainlayer.conversation.adapter.out.persistence.entity.ConversationEntity;
import com.commercefoundry.domainlayer.conversation.application.model.HandoffRequestedWindow;
import com.commercefoundry.domainlayer.conversation.domain.model.ConversationStatus;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryCategory;
import com.commercefoundry.domainlayer.conversation.domain.model.InquiryUrgency;
import com.querydsl.core.BooleanBuilder;
import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManager;
import java.util.Objects;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.support.PageableExecutionUtils;

public class ConversationQueueCustomRepositoryImpl implements ConversationQueueCustomRepository {
    private final JPAQueryFactory queryFactory;

    public ConversationQueueCustomRepositoryImpl(EntityManager entityManager) {
        this.queryFactory = new JPAQueryFactory(entityManager);
    }

    @Override
    public Page<ConversationEntity> findFilteredAdminPage(ConversationStatus status, Long assigneeMemberId, HandoffRequestedWindow window,
                                                          InquiryCategory category, InquiryUrgency urgency, Pageable pageable) {
        var conversation = conversationEntity;
        var filter = new BooleanBuilder(conversation.status.eq(status));
        if (window != null) {
            filter.and(conversation.handoffRequestedAt.loe(window.atOrBeforeInclusive()));
            if (window.afterExclusive() != null) {
                filter.and(conversation.handoffRequestedAt.gt(window.afterExclusive()));
            }
        }
        if (assigneeMemberId != null) {
            filter.and(conversation.assigneeMemberId.eq(assigneeMemberId));
        }
        if (category != null) {
            filter.and(conversation.inquiryCategory.eq(category));
        }
        if (urgency != null) {
            filter.and(conversation.inquiryUrgency.eq(urgency));
        }

        var rows = queryFactory.selectFrom(conversation).where(filter).orderBy(conversation.handoffRequestedAt.asc(), conversation.id.asc())
            .offset(pageable.getOffset()).limit(pageable.getPageSize()).fetch();
        return PageableExecutionUtils.getPage(rows, pageable,
            () -> Objects.requireNonNull(queryFactory.select(conversation.id.count()).from(conversation).where(filter).fetchOne()));
    }
}
