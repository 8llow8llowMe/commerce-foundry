package com.commercefoundry.domainlayer.campaign.adapter.out.persistence.entity;

import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDelivery;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingDeliveryStatus;
import com.commercefoundry.domainlayer.campaign.domain.model.MarketingScenario;
import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * 마케팅 발송 예약 (#230 PR-C1). 받는 사람은 회원 아이디만 둔다 — 이름 · 연락처 · 이메일 · 주소 칸이 없다.
 * 같은 시나리오 · 회원 · 대상은 유니크 키가 한 행으로 막는다. 끝 상태는 끝난 시각과 함께만 있다(CHECK).
 * 회원 · 끝난 시각 인덱스는 회원별 발송 빈도 제한 집계용이고, 캠페인 · 생성 시각 · 아이디 인덱스는 캠페인별 이력 조회용이다(#230).
 * 캠페인은 예약할 때 한 번만 적는다 — 저장이 새 엔티티 merge 라 칸을 {@code updatable = false} 로 두어 상태 갱신이 첫 귀속을 바꾸지 못하게 한다.
 */
@Entity
@Table(
    name = "marketing_delivery",
    comment = "마케팅 발송 예약",
    uniqueConstraints = @UniqueConstraint(name = "uk_marketing_delivery_scenario_member_id_subject_key", columnNames = {"scenario", "member_id", "subject_key"}),
    indexes = {
        @Index(name = "idx_marketing_delivery_member_id_finished_at", columnList = "member_id, finished_at"),
        @Index(name = "idx_marketing_delivery_campaign_id_created_at_id", columnList = "campaign_id, created_at, id")
    },
    check = @CheckConstraint(name = "ck_marketing_delivery_finished", constraint = "(status = 'SCHEDULED') = (finished_at is null)")
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MarketingDeliveryEntity extends BaseEntity {

    @Id
    @Column(name = "id", comment = "발송 예약 아이디 (Snowflake)")
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(name = "scenario", nullable = false, updatable = false, length = 32, comment = "시나리오")
    private MarketingScenario scenario;

    @Column(name = "member_id", nullable = false, updatable = false, comment = "받는 회원 (외부 FK: auth-service member.id) — 연락처는 저장하지 않는다")
    private long memberId;

    @Column(name = "subject_key", nullable = false, updatable = false, length = 100, comment = "시나리오 안의 대상 키 (개인정보 없음)")
    private String subjectKey;

    @Column(name = "campaign_id", updatable = false, comment = "예약 시점에 진행 중이던 캠페인 (FK: marketing_campaign.id). 없으면 null")
    private Long campaignId;

    @Column(name = "scheduled_at", nullable = false, comment = "실행 시각 (야간 발송 제한 창 밖)")
    private Instant scheduledAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32, comment = "자동 실행 상태와 채널 응답 분류 — 고객 도달 상태는 없다")
    private MarketingDeliveryStatus status;

    @Column(name = "finished_at", comment = "자동 실행을 닫은 시각 또는 확정 응답 기록 시각. 예약 중이면 null")
    private Instant finishedAt;

    @Version
    @Column(name = "version", nullable = false, comment = "낙관적 락 버전")
    private Long version;

    public MarketingDeliveryEntity(MarketingDelivery delivery) {
        id = delivery.id();
        scenario = delivery.scenario();
        memberId = delivery.memberId();
        subjectKey = delivery.subjectKey();
        campaignId = delivery.campaignId();
        scheduledAt = delivery.scheduledAt();
        status = delivery.status();
        finishedAt = delivery.finishedAt();
        version = delivery.version();
    }

    public MarketingDelivery toDomain() {
        return new MarketingDelivery(id, scenario, memberId, subjectKey, scheduledAt, status, finishedAt, version, campaignId);
    }
}
