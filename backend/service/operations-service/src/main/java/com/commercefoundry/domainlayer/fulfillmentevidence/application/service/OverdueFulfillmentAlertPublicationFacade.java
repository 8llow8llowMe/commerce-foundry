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
        if (recipientMemberId <= 0 || verifiedRecipientPermissions == null
            || !verifiedRecipientPermissions.contains(AdminPermission.FULFILLMENT_READ)) {
            throw new AccessDeniedException("출고 검토 알림의 수신 권한이 없습니다.");
        }
        if (orderId <= 0) {
            throw new IllegalArgumentException("선택한 주문 식별자는 양수여야 합니다.");
        }

        var plan = planning.plan(query, recipientMemberId);
        plan.requests().stream().filter(request -> request.sourceId() == orderId).findFirst()
            .ifPresent(request -> write.executeWithoutResult(status -> notifications.record(request)));
        return plan;
    }
}
