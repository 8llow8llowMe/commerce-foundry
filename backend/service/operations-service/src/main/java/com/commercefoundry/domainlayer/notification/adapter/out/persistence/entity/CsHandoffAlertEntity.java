package com.commercefoundry.domainlayer.notification.adapter.out.persistence.entity;

import com.commercefoundry.persistence.entity.BaseEntity;
import jakarta.persistence.CheckConstraint;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

/**
 * 받은 상담원 이관 회차 (#471-B2). 이관 회차 아이디가 키라 같은 이벤트가 다시 와도 알림은 한 번이다. 추가만 한다.
 * 같은 대화의 짧은 재이관으로 알림을 억제한 회차도 {@code notified=false} 로 남긴다.
 */
@Entity
@Table(name = "cs_handoff_alert", comment = "받은 상담원 이관 회차 (알림 중복 방지)",
    check = @CheckConstraint(name = "ck_cs_handoff_alert_ids", constraint = "handoff_id > 0 and conversation_id > 0"))
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class CsHandoffAlertEntity extends BaseEntity implements Persistable<Long> {

    @Id
    @Column(comment = "이관 회차 아이디 (외부 FK: support-service support_conversation_event.id)")
    private Long handoffId;

    @Column(nullable = false, comment = "대화 아이디 (외부 FK: support-service support_conversation.id)")
    private Long conversationId;

    @Column(nullable = false, comment = "운영자 알림을 만들었는지 — 같은 대화의 억제 시간 안 재이관이면 false")
    private boolean notified;

    @Column(nullable = false, comment = "이관 요청 시각 (UTC, 이벤트 값)")
    private Instant requestedAt;

    @Override
    public Long getId() {
        return handoffId;
    }

    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
