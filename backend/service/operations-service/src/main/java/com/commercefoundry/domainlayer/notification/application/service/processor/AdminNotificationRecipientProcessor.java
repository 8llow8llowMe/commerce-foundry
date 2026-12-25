package com.commercefoundry.domainlayer.notification.application.service.processor;

import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 기능 권한을 가진 활성 대표 관리자(ADMIN · OWNER) 수신자 조회 (#224 결제 실패 급증 알림). 다른 컨텍스트의 Facade 가 부르는 공개 진입이다
 * (architecture-guide.md §3 — 다른 컨텍스트에서는 최상위 Processor 를 Facade 에서만 부른다, H8).
 *
 * <p>업무 할 일 수신자({@link OperatorNotificationRecipientProcessor}, 매니저 · 스태프 포함)와 나눈다 — 그 auth 조회의 허용 목록에는 대표 전용 권한({@code SETTLEMENT_READ})을
 * 넣지 않는다. auth 원격 조회라 DB 트랜잭션 안에서 부르지 않는다 — 트랜잭션 안에서 부르면 {@code IllegalTransactionStateException} 이다(NEVER).
 */
@Component
@RequiredArgsConstructor
public class AdminNotificationRecipientProcessor {

    private final NotificationRecipientPort recipients;

    /**
     * @param authority 그 알림이 여는 화면의 권한. 권한 없이 대표 관리자 전원을 묻는 시스템 경보는 이 진입을 쓰지 않는다
     * @return 그 권한을 가진 활성 대표 관리자 아이디(오름차순 · 양수 · 중복 없음 · 1~1,000명)
     * @throws com.commercefoundry.domainlayer.notification.application.exception.NotificationException {@code RECIPIENTS_UNAVAILABLE} —
     *     auth 실패 · 비정상 페이지 · 0명 · 1,000명 초과
     */
    @Transactional(propagation = Propagation.NEVER)
    public List<Long> findRecipients(AdminPermission authority) {
        return recipients.findAllActiveAdminIds(Objects.requireNonNull(authority, "authority"));
    }
}
