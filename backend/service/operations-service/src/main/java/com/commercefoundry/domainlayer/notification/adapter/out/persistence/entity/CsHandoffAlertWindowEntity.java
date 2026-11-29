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
 * 대화별 마지막 상담원 이관 알림 시각 (#471-B2). 억제 판정은 이 행의 조건부 UPDATE 한 문장이다 — 같은 대화의 동시 이벤트는 행 잠금으로 줄을 서고
 * 뒤에 온 쪽은 갱신된 시각을 보고 억제된다. 첫 알림의 동시 INSERT 는 기본키 충돌로 한쪽이 실패해 재시도된다.
 */
@Entity
@Table(name = "cs_handoff_alert_window", comment = "대화별 마지막 상담원 이관 알림 시각 (재이관 알림 억제)",
    check = @CheckConstraint(name = "ck_cs_handoff_alert_window_conversation_id", constraint = "conversation_id > 0"))
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class CsHandoffAlertWindowEntity extends BaseEntity implements Persistable<Long> {

    @Id
    @Column(comment = "대화 아이디 (외부 FK: support-service support_conversation.id)")
    private Long conversationId;

    @Column(nullable = false, comment = "마지막으로 운영자 알림을 만든 시각 (UTC)")
    private Instant lastNotifiedAt;

    @Override
    public Long getId() {
        return conversationId;
    }

    @Override
    public boolean isNew() {
        return getCreatedAt() == null;
    }
}
