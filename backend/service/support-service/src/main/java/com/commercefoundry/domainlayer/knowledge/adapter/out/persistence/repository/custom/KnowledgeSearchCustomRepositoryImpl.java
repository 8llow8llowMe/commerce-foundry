package com.commercefoundry.domainlayer.knowledge.adapter.out.persistence.repository.custom;

import static com.commercefoundry.domainlayer.knowledge.adapter.out.persistence.entity.QKnowledgeDocumentEntity.knowledgeDocumentEntity;
import static com.commercefoundry.domainlayer.knowledge.adapter.out.persistence.entity.QKnowledgeRevisionEntity.knowledgeRevisionEntity;

import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeFaqEvidence;
import com.commercefoundry.domainlayer.knowledge.application.model.KnowledgeFaqKeyword;
import com.commercefoundry.domainlayer.knowledge.application.model.KnowledgeSearchCriteria;
import com.commercefoundry.domainlayer.knowledge.application.port.out.query.KnowledgePublishedFaqQueryResult;
import com.commercefoundry.domainlayer.knowledge.application.port.out.query.KnowledgeSearchQueryResult;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeCategory;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeLocale;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeStatus;
import com.commercefoundry.domainlayer.knowledge.domain.model.KnowledgeType;
import com.querydsl.core.BooleanBuilder;
import com.querydsl.core.types.OrderSpecifier;
import com.querydsl.core.types.Projections;
import com.querydsl.core.types.dsl.CaseBuilder;
import com.querydsl.core.types.dsl.Expressions;
import com.querydsl.core.types.dsl.NumberExpression;
import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.support.PageableExecutionUtils;

public class KnowledgeSearchCustomRepositoryImpl implements KnowledgeSearchCustomRepository {
    private final JPAQueryFactory queryFactory;

    public KnowledgeSearchCustomRepositoryImpl(EntityManager entityManager) {
        this.queryFactory = new JPAQueryFactory(entityManager);
    }

    @Override
    public List<KnowledgeSearchQueryResult> search(KnowledgeSearchCriteria criteria, Instant cutoff) {
        var d = knowledgeDocumentEntity;
        var r = knowledgeRevisionEntity;
        BooleanBuilder filter = new BooleanBuilder(d.locale.eq(criteria.locale()));
        if (criteria.category() != null) {
            filter.and(r.category.eq(criteria.category()));
        }
        filter.and(activeAt(cutoff));
        NumberExpression<Integer> score = Expressions.asNumber(0);
        for (String token : criteria.tokens()) {
            String pattern = literalPattern(token);
            score = score.add(new CaseBuilder().when(r.title.lower().like(pattern, '!')).then(3).otherwise(0))
                .add(new CaseBuilder().when(r.body.lower().like(pattern, '!')).then(1).otherwise(0));
        }
        return queryFactory.select(Projections.constructor(KnowledgeSearchQueryResult.class,
                d.id, r.id, r.revisionNumber, r.title, r.body, r.category, d.type, d.locale, score, r.validFrom, r.validTo))
            .from(d).join(r).on(r.documentId.eq(d.id).and(r.revisionNumber.eq(d.publishedRevision)))
            .where(filter, score.gt(0)).orderBy(score.desc(), d.id.desc()).limit(criteria.topN()).fetch();
    }

    @Override
    public List<KnowledgeFaqEvidence> findPublishedFaqTitles(KnowledgeLocale locale, Instant cutoff, int limit) {
        var d = knowledgeDocumentEntity;
        var r = knowledgeRevisionEntity;
        return queryFactory.select(Projections.constructor(KnowledgeFaqEvidence.class, d.id, r.revisionNumber, r.title))
            .from(d).join(r).on(r.documentId.eq(d.id).and(r.revisionNumber.eq(d.publishedRevision)))
            .where(d.locale.eq(locale), d.type.eq(KnowledgeType.FAQ), r.category.in(KnowledgeCategory.SIZE, KnowledgeCategory.MATERIAL), activeAt(cutoff))
            .orderBy(d.id.asc()).limit(limit).fetch();
    }

    @Override
    public Page<KnowledgePublishedFaqQueryResult> findPublishedFaqs(
        KnowledgeLocale locale, KnowledgeCategory category, KnowledgeFaqKeyword keyword, Instant cutoff, Pageable pageable
    ) {
        var d = knowledgeDocumentEntity;
        var r = knowledgeRevisionEntity;
        BooleanBuilder filter = new BooleanBuilder(d.locale.eq(locale)).and(d.type.eq(KnowledgeType.FAQ));
        if (category != null) {
            filter.and(r.category.eq(category));
        }
        filter.and(activeAt(cutoff));
        List<OrderSpecifier<?>> order = new ArrayList<>();
        if (keyword != null) {
            NumberExpression<Integer> titleMatches = Expressions.asNumber(0);
            for (String token : keyword.tokens()) {
                String pattern = literalPattern(token);
                var inTitle = r.title.lower().like(pattern, '!');
                filter.and(inTitle.or(r.body.lower().like(pattern, '!')));
                titleMatches = titleMatches.add(new CaseBuilder().when(inTitle).then(1).otherwise(0));
            }
            order.add(titleMatches.desc());
        }
        order.add(d.id.asc());
        List<KnowledgePublishedFaqQueryResult> content = queryFactory
            .select(Projections.constructor(KnowledgePublishedFaqQueryResult.class, d.id, r.revisionNumber, r.category, r.title, r.body))
            .from(d).join(r).on(r.documentId.eq(d.id).and(r.revisionNumber.eq(d.publishedRevision)))
            .where(filter).orderBy(order.toArray(OrderSpecifier[]::new)).offset(pageable.getOffset()).limit(pageable.getPageSize()).fetch();
        return PageableExecutionUtils.getPage(content, pageable, () -> {
            Long total = queryFactory.select(d.id.count())
                .from(d).join(r).on(r.documentId.eq(d.id).and(r.revisionNumber.eq(d.publishedRevision)))
                .where(filter).fetchOne();
            return total == null ? 0L : total;
        });
    }

    private static BooleanBuilder activeAt(Instant cutoff) {
        var revision = knowledgeRevisionEntity;
        return new BooleanBuilder(revision.status.eq(KnowledgeStatus.PUBLISHED))
            .and(revision.approvedBy.isNotNull()).and(revision.approvedAt.isNotNull())
            .and(revision.validFrom.loe(cutoff)).and(revision.validTo.isNull().or(revision.validTo.gt(cutoff)));
    }

    static String literalPattern(String token) {
        return "%" + token.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }
}
