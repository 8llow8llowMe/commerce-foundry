package com.commercefoundry.domainlayer.fulfillmentevidence.application.service;

import com.commercefoundry.domainlayer.fulfillmentevidence.application.command.FulfillmentEvidenceQuery;
import com.commercefoundry.domainlayer.fulfillmentevidence.application.service.OverdueFulfillmentAlertPlanningFacade.Plan;
import com.commercefoundry.domainlayer.notification.application.service.processor.NotificationRecordProcessor;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.Set;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OverdueFulfillmentAlertPublicationFacade {

    private final OverdueFulfillmentAlertPlanningFacade planning;
    private final NotificationRecordProcessor notifications;
    private final TransactionTemplate write;

    public OverdueFulfillmentAlertPublicationFacade(
        OverdueFulfillmentAlertPlanningFacade planning, NotificationRecordProcessor notifications,
        PlatformTransactionManager transactions
    ) {
        this.planning = planning;
        this.notifications = notifications;
        write = new TransactionTemplate(transactions);
        write.setTimeout(15);
    }

    /**
     * 신뢰된 호출자가 검증한 수신자 ID와 권한을 받는다. 출고 조회 권한이 있으면 선택한 주문 한 건만 기록한다.
     * 반환값은 조회 근거와 계획이며 신규 삽입 건수를 뜻하지 않는다.
     * 두 원천을 호출하는 동안 DB 트랜잭션을 피하고, 선택한 알림을 기록할 때만 짧은 트랜잭션을 연다.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Plan recordSelected(
        FulfillmentEvidenceQuery query, long orderId, long recipientMemberId, Set<AdminPermission> verifiedRecipientPermissions
    ) {
        requireRecipient(recipientMemberId, verifiedRecipientPermissions);
        if (orderId <= 0) {
            throw new IllegalArgumentException("선택한 주문 식별자는 양수여야 합니다.");
        }

        var plan = planning.plan(query, recipientMemberId);
        plan.requests().stream().filter(request -> request.sourceId() == orderId).findFirst()
            .ifPresent(request -> write.executeWithoutResult(status -> notifications.record(request)));
        return plan;
    }

    /**
     * 신뢰된 호출자가 검증한 단일 수신자에게 조회 한 페이지의 계획 요청을 모두 기록한다.
     * 잘림·승인 근거 누락이면 계획에 요청이 없으므로 아무것도 기록하지 않고, 원천 장애는 기록 전에 그대로 전달한다.
     * 요청마다 짧은 트랜잭션을 따로 열므로 중간 실패 전에 기록한 행은 남고 예외는 호출자에게 전달된다.
     * 같은 구간을 다시 부르면 출처 키로 기존 행을 건너뛰므로, 실패 뒤 재호출로 나머지만 채운다.
     * 반환값은 조회 근거와 계획이며 신규 삽입 건수를 뜻하지 않는다.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Plan recordPage(
        FulfillmentEvidenceQuery query, long recipientMemberId, Set<AdminPermission> verifiedRecipientPermissions
    ) {
        requireRecipient(recipientMemberId, verifiedRecipientPermissions);

        var plan = planning.plan(query, recipientMemberId);
        plan.requests().forEach(request -> write.executeWithoutResult(status -> notifications.record(request)));
        return plan;
    }

    private static void requireRecipient(long recipientMemberId, Set<AdminPermission> verifiedRecipientPermissions) {
        if (recipientMemberId <= 0 || verifiedRecipientPermissions == null
            || !verifiedRecipientPermissions.contains(AdminPermission.FULFILLMENT_READ)) {
            throw new AccessDeniedException("출고 검토 알림의 수신 권한이 없습니다.");
        }
    }
}
