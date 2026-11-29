package com.commercefoundry.domainlayer.notification.application.service.processor;

import com.commercefoundry.domainlayer.notification.application.port.out.NotificationBatchInsertPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 정산 대사 불일치 알림(#219 PR2)의 수신자 조회 · 저장 경계. 수신자 조회는 원격 호출이라 트랜잭션 밖이고, 저장만 짧은 트랜잭션이다 —
 * 호출 순서와 푸시는 Facade 가 정한다.
 *
 * <p>수신자는 auth 활성 대표 관리자(ADMIN · OWNER)다. 작업 종류 {@code SETTLEMENT_RECONCILE} 의 조회 권한 {@code SETTLEMENT_READ} 를 가진 역할과 같다 —
 * {@code AdminPermission#grantedTo} 가 ADMIN · OWNER 에게 모든 권한을 준다. 알림에서 연결하는 작업 상세는 그 권한이 있어야 열린다.
 *
 * <p>알림 행은 수신자마다 하나다. 유니크 키가 (출처 종류, 출처 아이디, 종류)라 같은 작업 아이디를 여러 수신자가 나눠 쓰지 못한다 — 다른 정기 알림처럼
 * 알림 아이디를 출처 아이디로 쓴다. 시도마다 알려도 같은 건이 두 번 가지 않는 이유는 {@code SettlementReconcileJobProcessor} 에 있다.
 * 제목에는 건수만 싣는다 — 거래키 · 결제키 · 주문번호 · 금액 원문을 넣지 않는다.
 */
@Component
@RequiredArgsConstructor
public class SettlementMismatchAlertProcessor {

    static final String SOURCE_TYPE = "SETTLEMENT_MISMATCH";
    /** 기존 작업 종료 알림({@code JobFinishedNotificationListener})과 같은 작업 상세 경로다. */
    static final String LINK_PATH_PREFIX = "/admin/jobs/";
    /** 수신자 조회 어댑터({@code NotificationRecipientAdapter})가 넘기는 상한과 같다. */
    static final int MAX_RECIPIENTS = 1000;

    private final NotificationRecipientPort recipientPort;
    private final NotificationBatchInsertPort notificationBatchInsertPort;
    private final SnowflakeIdGenerator ids;

    /** auth 활성 대표 관리자. 원천 장애 · 0명 · 상한 초과는 예외다. 트랜잭션을 열지 않는다. */
    public List<Long> recipients() {
        return recipientPort.findAllActiveAdminIds();
    }

    /** 수신자마다 알림 한 건을 한 트랜잭션에 저장하고 저장한 알림을 돌려준다. */
    @Transactional(timeout = 15)
    public List<Notification> record(long jobId, long newMismatchCount, List<Long> recipientIds) {
        if (jobId <= 0 || newMismatchCount <= 0) {
            throw new IllegalArgumentException("Invalid settlement mismatch alert");
        }
        if (recipientIds == null || recipientIds.isEmpty() || recipientIds.size() > MAX_RECIPIENTS) {
            throw new IllegalArgumentException("Invalid settlement mismatch alert recipients");
        }
        var distinct = new HashSet<Long>();
        var pending = new ArrayList<Notification>(recipientIds.size());
        String title = title(newMismatchCount);
        for (Long recipient : recipientIds) {
            if (recipient == null || recipient <= 0 || !distinct.add(recipient)) {
                throw new IllegalArgumentException("Invalid settlement mismatch alert recipients");
            }
            long id = ids.generateId();
            pending.add(Notification.create(id, new NotificationRequest(NotificationKind.ANOMALY, NotificationSeverity.WARNING, title,
                LINK_PATH_PREFIX + jobId, recipient, SOURCE_TYPE, id)));
        }
        return List.copyOf(notificationBatchInsertPort.insertAll(pending));
    }

    static String title(long newMismatchCount) {
        return "정산 대사에서 맞지 않는 거래 " + String.format(Locale.ROOT, "%,d", newMismatchCount) + "건이 새로 나왔습니다. 확인해 주세요.";
    }
}
