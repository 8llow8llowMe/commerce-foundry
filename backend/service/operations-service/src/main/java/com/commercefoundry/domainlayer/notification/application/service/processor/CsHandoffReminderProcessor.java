package com.commercefoundry.domainlayer.notification.application.service.processor;

import com.commercefoundry.domainlayer.notification.application.port.out.CsHandoffAlertPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationBatchInsertPort;
import com.commercefoundry.domainlayer.notification.domain.model.CsHandoffReminderPolicy;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 상담 장기 미수락 재알림 한 대화 (#471 PR-2b). 대화별 억제 판정(조건부 UPDATE, 창 = 재알림 간격) · 알림 저장이 한 트랜잭션이다.
 *
 * <p>억제 기록은 이관 알림(#471-B2)과 같은 {@code cs_handoff_alert_window} 다 — 재알림이 마지막 알림 시각을 갱신하므로 이관 이벤트 억제와 서로 맞물린다.
 * 제목 · 링크에는 고객 정보를 넣지 않는다.
 */
@Component
@RequiredArgsConstructor
public class CsHandoffReminderProcessor {
    static final String SOURCE_TYPE = "CS_HANDOFF_REMINDER";
    static final String TITLE = "상담원 연결을 오래 기다리는 문의가 있습니다";

    private final CsHandoffAlertPort alerts;
    private final NotificationBatchInsertPort notifications;
    private final SnowflakeIdGenerator ids;

    /** @return 이번에 만든 알림(없으면 빈 목록 — 간격 안에 이미 알림) */
    @Transactional
    public List<Notification> remind(long conversationId, List<Long> recipientIds, Instant now, Duration interval) {
        List<Long> targets = distinct(recipientIds);
        if (conversationId <= 0) {
            throw new IllegalArgumentException("Invalid CS handoff reminder conversation");
        }
        if (!alerts.claim(conversationId, Objects.requireNonNull(now, "now"), Objects.requireNonNull(interval, "interval"))) {
            return List.of();
        }
        String link = "/admin/support/conversations/" + conversationId;
        List<Notification> pending = new ArrayList<>(targets.size());
        for (long recipient : targets) {
            long id = ids.generateId();
            pending.add(Notification.create(id, new NotificationRequest(NotificationKind.CS_HANDOFF, NotificationSeverity.WARNING, TITLE, link, recipient,
                SOURCE_TYPE, id)));
        }
        return List.copyOf(notifications.insertAll(pending));
    }

    private static List<Long> distinct(List<Long> recipientIds) {
        if (recipientIds == null || recipientIds.isEmpty() || recipientIds.size() > CsHandoffReminderPolicy.MAX_RECIPIENTS) {
            throw new IllegalArgumentException("Invalid CS handoff reminder recipients");
        }
        var distinct = new LinkedHashSet<Long>();
        for (Long recipient : recipientIds) {
            if (recipient == null || recipient <= 0) {
                throw new IllegalArgumentException("Invalid CS handoff reminder recipients");
            }
            distinct.add(recipient);
        }
        return List.copyOf(distinct);
    }
}
