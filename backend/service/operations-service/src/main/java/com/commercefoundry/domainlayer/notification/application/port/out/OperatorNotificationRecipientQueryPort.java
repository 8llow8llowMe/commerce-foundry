package com.commercefoundry.domainlayer.notification.application.port.out;

import com.commercefoundry.domainlayer.notification.domain.model.OperatorNotificationRecipients;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.List;
import java.util.Set;

/**
 * 기능 권한별 활성 운영자 수신자 (#224). auth 가 활성 운영자 역할(ADMIN · OWNER · MANAGER · STAFF) 중 그 권한을 가진 계정만 돌려준다.
 * 시스템 경보 수신자({@link NotificationRecipientPort}, 대표 관리자)와 다른 조회다.
 */
public interface OperatorNotificationRecipientQueryPort {

    /**
     * auth 가 받는 업무 알림 권한 허용 목록. 그 밖의 권한은 auth 가 400 으로 거절하므로 보내기 전에 막는다.
     * 호출 계약 검증은 {@code OperatorNotificationRecipientProcessor} 의 책임이다. 구현(원격 어댑터)도 같은 목록을 다시 확인한다 —
     * auth internal 계약(허용 목록 밖은 400)을 보호하는 마지막 방어선이라, Processor 를 거치지 않은 호출이 원격까지 가지 않게 한다.
     */
    Set<AdminPermission> SUPPORTED_AUTHORITIES = Set.of(AdminPermission.FULFILLMENT_READ, AdminPermission.ORDER_READ, AdminPermission.CS_READ,
        AdminPermission.INVENTORY_READ, AdminPermission.CATALOG_READ, AdminPermission.REPORT_READ);

    /**
     * @param authority {@link #SUPPORTED_AUTHORITIES} 안의 권한. 밖이면 원격 호출 없이 {@code IllegalArgumentException}(프로그래밍 오류)
     * @return 아이디 오름차순 · 중복 없음 · 최대 {@link OperatorNotificationRecipients#MAX_RECIPIENTS} 명(넘으면 절삭하지 않고 실패).
     *     그 권한을 가진 활성 운영자가 없으면 빈 목록
     * @throws com.commercefoundry.domainlayer.notification.application.exception.NotificationException {@code RECIPIENTS_UNAVAILABLE} —
     *     auth 실패 · 비정상 페이지 · 상한 초과
     */
    List<Long> findActiveOperatorIds(AdminPermission authority);
}
