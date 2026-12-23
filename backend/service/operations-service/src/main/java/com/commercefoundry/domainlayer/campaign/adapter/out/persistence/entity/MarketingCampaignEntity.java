package com.commercefoundry.domainlayer.campaign.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaign;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingCampaignStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 마케팅 캠페인 (#230). 시나리오당 ACTIVE 하나는 {@code active_scenario} 유니크 키가 보장한다 — ACTIVE 일 때만 시나리오 이름이 들어가고 그 밖에는 null 이라
 * 유니크에 걸리지 않는다(선례: product {@code StockReservationEntity} 의 {@code active_order_id}). 상태와 칸이 어긋난 행은 CHECK 가 막는다.
 * CHECK 의 {@code is not null} 은 빼면 안 된다 — null 비교는 unknown 이라 ACTIVE + null 이 통과한다.
 *
 * <p>행이 수십 건이라 목록은 PK 역순으로 읽고 따로 인덱스를 두지 않는다.
 */
@Entity
@Table(
    name = "marketing_campaign",
    comment = "마케팅 캠페인",
    uniqueConstraints = @UniqueConstraint(name = "uk_marketing_campaign_active_scenario", columnNames = "active_scenario"),
    check = @CheckConstraint(
        name = "ck_marketing_campaign_active_scenario",
        constraint = "(status = 'ACTIVE' and active_scenario is not null and active_scenario = scenario) or (status <> 'ACTIVE' and active_scenario is null)"
    )
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MarketingCampaignEntity extends BaseEntity {

    @Id
    @Column(name = "id", comment = "캠페인 아이디 (Snowflake)")
    private Long id;

    @Column(name = "name", nullable = false, length = 100, comment = "운영자가 구분하는 캠페인 이름")
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "scenario", nullable = false, updatable = false, length = 32, comment = "시나리오 (생성 뒤 바꾸지 않는다)")
    private MarketingScenario scenario;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16, comment = "캠페인 상태 — 발송을 켜거나 끄지 않는다")
    private MarketingCampaignStatus status;

    @Column(name = "active_scenario", length = 32, comment = "진행 중일 때만 시나리오 이름, 그 밖에는 null — 시나리오당 진행 중 하나를 유니크 키로 보장한다")
    private String activeScenario;

    @Column(name = "message_subject", nullable = false, length = 200, comment = "메시지 제목 (단순 텍스트)")
    private String messageSubject;

    @Column(name = "message_body", nullable = false, length = 2000, comment = "메시지 본문 (단순 텍스트, 고객 개인정보 없음)")
    private String messageBody;

    @Getter
    @Version
    @Column(name = "version", nullable = false, comment = "낙관적 락 버전")
    private Long version;

    public static MarketingCampaignEntity create(MarketingCampaign campaign) {
        MarketingCampaignEntity entity = new MarketingCampaignEntity();
        entity.id = campaign.id();
        entity.scenario = campaign.scenario();
        entity.apply(campaign);
        return entity;
    }

    /** 바뀔 수 있는 칸만 옮긴다. 버전은 Hibernate 가 올린다. */
    public void apply(MarketingCampaign campaign) {
        name = campaign.name();
        status = campaign.status();
        activeScenario = campaign.status() == MarketingCampaignStatus.ACTIVE ? campaign.scenario().name() : null;
        messageSubject = campaign.messageSubject();
        messageBody = campaign.messageBody();
    }

    public MarketingCampaign toDomain() {
        return new MarketingCampaign(id, name, scenario, status, messageSubject, messageBody, version);
    }
}
