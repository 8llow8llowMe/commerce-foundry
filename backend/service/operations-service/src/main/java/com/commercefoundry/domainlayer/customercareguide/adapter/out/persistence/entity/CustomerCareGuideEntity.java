package com.commercefoundry.domainlayer.customercareguide.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.customercareguide.domain.model.CustomerCareGuide;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "customer_care_guide", comment = "언어별 고객 안내 초안과 게시본",
    uniqueConstraints = @UniqueConstraint(name = "uk_customer_care_guide_locale", columnNames = "locale"),
    check = {
        @CheckConstraint(name = "ck_customer_care_guide_locale", constraint = "locale in ('ko', 'en')"),
        @CheckConstraint(name = "ck_customer_care_guide_draft_revision", constraint = "draft_revision > 0"),
        @CheckConstraint(name = "ck_customer_care_guide_published_snapshot",
            constraint = "(published_draft_revision is null and published_at is null and published_by is null"
                + " and published_delivery_period_text is null and published_exchange_return_text is null)"
                + " or (published_draft_revision is not null and published_draft_revision > 0 and published_draft_revision <= draft_revision"
                + " and published_at is not null and published_by is not null"
                + " and (published_delivery_period_text is not null or published_exchange_return_text is not null))")
    })
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CustomerCareGuideEntity {

    @Id
    @Column(comment = "고객 안내 아이디 (Snowflake)")
    private Long id;

    @Column(nullable = false, length = 2, updatable = false, comment = "고객 안내 언어 (ko/en)")
    private String locale;

    @Version
    @Column(nullable = false, comment = "낙관적 편집 버전")
    private Long version;

    @Column(nullable = false, comment = "초안 저장 순번")
    private long draftRevision;

    @Column(length = 4000, comment = "배송 기간 초안 평문")
    private String draftDeliveryPeriodText;

    @Column(length = 4000, comment = "교환·반품 초안 평문")
    private String draftExchangeReturnText;

    @Column(comment = "현재 게시본에 사용된 초안 순번 (미게시 null)")
    private Long publishedDraftRevision;

    @Column(length = 4000, comment = "배송 기간 게시본 평문")
    private String publishedDeliveryPeriodText;

    @Column(length = 4000, comment = "교환·반품 게시본 평문")
    private String publishedExchangeReturnText;

    @Column(comment = "현재 게시 시각")
    private Instant publishedAt;

    @Column(comment = "게시한 어드민 회원 아이디 (외부 FK: auth-service member.id)")
    private Long publishedBy;

    public static CustomerCareGuideEntity create(CustomerCareGuide guide) {
        var entity = new CustomerCareGuideEntity();
        entity.id = guide.id();
        entity.locale = guide.locale();
        entity.apply(guide);
        return entity;
    }

    public void apply(CustomerCareGuide guide) {
        draftRevision = guide.draftRevision();
        draftDeliveryPeriodText = guide.draft().deliveryPeriodText();
        draftExchangeReturnText = guide.draft().exchangeReturnText();

        var publication = guide.publication();
        if (publication != null) {
            publishedDraftRevision = publication.draftRevision();
            publishedDeliveryPeriodText = publication.texts().deliveryPeriodText();
            publishedExchangeReturnText = publication.texts().exchangeReturnText();
            publishedAt = publication.publishedAt();
            publishedBy = publication.actorMemberId();
        }
    }

    public CustomerCareGuide toDomain() {
        var draft = new CustomerCareGuide.Texts(draftDeliveryPeriodText, draftExchangeReturnText);
        var publication = publishedDraftRevision == null ? null : new CustomerCareGuide.Publication(
            publishedDraftRevision, new CustomerCareGuide.Texts(publishedDeliveryPeriodText, publishedExchangeReturnText), publishedAt, publishedBy);
        return new CustomerCareGuide(id, locale, version, draftRevision, draft, publication);
    }
}
