package com.commercefoundry.domainlayer.notification.application.service.processor;

import com.commercefoundry.domainlayer.notification.application.port.out.OperatorNotificationRecipientQueryPort;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 기능 권한별 활성 운영자 수신자 조회 (#224 업무 할 일 알림). 다른 컨텍스트의 Facade 가 부르는 공개 진입이다
 * (architecture-guide.md §3 — 다른 컨텍스트에서는 최상위 Processor 를 Facade 에서만 부른다, H8).
 *
 * <p>auth 원격 조회라 DB 트랜잭션 안에서 부르지 않는다 — 트랜잭션 안에서 부르면 {@code IllegalTransactionStateException} 이다(NEVER).
 * 시스템 경보(대표 관리자 전원, {@code NotificationRecipientPort})와 수신자 범위가 다르다.
 */
@Component
@RequiredArgsConstructor
public class OperatorNotificationRecipientProcessor {

    private final OperatorNotificationRecipientQueryPort recipients;

    /**
     * @param authority {@link OperatorNotificationRecipientQueryPort#SUPPORTED_AUTHORITIES} 안의 권한. 밖이면 원격 호출 없이 {@code IllegalArgumentException}(프로그래밍 오류)
     * @return 그 권한을 가진 활성 운영자 아이디(오름차순 · 중복 없음 · 최대 1,000명). 없으면 빈 목록이다 — 빈 목록을 더 넓은 수신자로 바꾸지 않는다
     * @throws com.commercefoundry.domainlayer.notification.application.exception.NotificationException {@code RECIPIENTS_UNAVAILABLE} —
     *     auth 실패 · 비정상 페이지 · 1,000명 초과
     */
    @Transactional(propagation = Propagation.NEVER)
    public List<Long> findRecipients(AdminPermission authority) {
        if (!OperatorNotificationRecipientQueryPort.SUPPORTED_AUTHORITIES.contains(Objects.requireNonNull(authority, "authority"))) {
            throw new IllegalArgumentException("Unsupported operator notification authority");
        }
        return recipients.findActiveOperatorIds(authority);
    }
}
