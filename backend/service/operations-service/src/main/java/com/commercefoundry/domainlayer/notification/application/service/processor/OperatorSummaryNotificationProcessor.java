package com.commercefoundry.domainlayer.notification.application.service.processor;

import com.commercefoundry.domainlayer.notification.application.port.out.NotificationBatchInsertPort;
import com.commercefoundry.domainlayer.notification.application.port.out.OperatorNotificationRecipientQueryPort;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 수신자별 요약 알림 fan-out (#224 업무 할 일 알림). 다른 컨텍스트의 Facade 가 부르는 공개 진입이다(H8 — 최상위 Processor).
 *
 * <p>호출자 트랜잭션에 합류한다(MANDATORY) — 부른 쪽의 상태 반영과 모든 수신자 알림이 함께 커밋되거나 함께 롤백된다. 커밋 뒤 SSE 전달은 부른 쪽 몫이다.
 * 수신자마다 새 Snowflake 아이디를 알림 아이디이자 {@code sourceId} 로 쓴다 — 전역 유니크 {@code (source_type, source_id, kind)} 를
 * 수신자끼리 다투지 않게 한다(결제 이상 알림과 같은 방식, anomaly-notifications.md). 그래서 운영자별 읽음은 알림 행이 따로 갖는다.
 * 제목 · 링크에는 건수 · 화면 경로만 둔다 — 주문번호 · 고객 정보 · 금액을 넣지 않는다.
 */
@Component
@RequiredArgsConstructor
public class OperatorSummaryNotificationProcessor {

    private final NotificationBatchInsertPort notifications;
    private final SnowflakeIdGenerator ids;

    /**
     * 수신자마다 같은 요약 알림 한 건을 저장한다. 입력 전체를 검증한 뒤 한 번에 저장하고, 수신자 순서대로 저장 결과를 돌려준다.
     *
     * @param recipients 1~1,000명, 양수 · 중복 없음. 비었으면 거절한다 — 받을 사람이 없으면 부르지 않는다
     * @param kind 기존 알림 종류(예: {@code ANOMALY})
     * @param sourceType 출처 종류 코드({@code [A-Z0-9_]{1,32}})
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<Notification> fanOut(
        List<Long> recipients, NotificationKind kind, NotificationSeverity severity, String title, String linkPath, String sourceType
    ) {
        var input = recipients(recipients);
        var pending = new ArrayList<Notification>(input.size());
        for (long recipient : input) {
            long id = ids.generateId();
            pending.add(Notification.create(id, new NotificationRequest(kind, severity, title, linkPath, recipient, sourceType, id)));
        }
        return List.copyOf(notifications.insertAll(pending));
    }

    private static List<Long> recipients(List<Long> recipients) {
        if (recipients == null || recipients.isEmpty() || recipients.size() > OperatorNotificationRecipientQueryPort.MAX_RECIPIENTS) {
            throw new IllegalArgumentException("Invalid operator notification recipients");
        }
        var distinct = new HashSet<Long>();
        for (var recipient : recipients) {
            if (recipient == null || recipient <= 0 || !distinct.add(recipient)) {
                throw new IllegalArgumentException("Invalid operator notification recipients");
            }
        }
        return List.copyOf(recipients);
    }
}
