package com.commercefoundry.domainlayer.notification.application.service.processor;

import com.commercefoundry.domainlayer.notification.application.port.out.NotificationBatchInsertPort;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.domain.model.Notification;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationKind;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationRequest;
import com.commercefoundry.domainlayer.notification.domain.model.NotificationSeverity;
import com.commercefoundry.persistence.util.SnowflakeIdGenerator;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 정기 매출 리포트 준비 알림(#220 PR3b)의 수신자 조회 · 저장 경계 — 정산 대사 불일치 알림({@code SettlementMismatchAlertProcessor})과 같은 모양이다.
 * 수신자 조회는 원격 호출이라 트랜잭션 밖이고, 저장만 짧은 트랜잭션이다. 호출 순서와 푸시는 Facade 가 정한다.
 *
 * <p>수신자는 auth 활성 대표 관리자(ADMIN · OWNER)다 — 리포트 조회 권한 {@code REPORT_READ} 를 가진 역할 중 수신자 조회 API 가 돌려주는 범위다.
 * MANAGER 도 {@code REPORT_READ} 가 있지만 지금 수신자 조회 API 가 역할별로 거르지 않아 받지 않는다 ({@code sales-report.md} §7-5).
 *
 * <p>알림 행은 수신자마다 하나이고, 유니크 키(출처 종류, 출처 아이디, 종류) 때문에 알림 아이디를 출처 아이디로 쓴다. 제목에는 기간 단위 · 날짜만 싣는다 — 금액 · 상품을 넣지 않는다.
 */
@Component
@RequiredArgsConstructor
public class SalesReportReadyAlertProcessor {

    static final String SOURCE_TYPE = "SALES_REPORT";
    /** 어드민 리포트 상세 화면 경로 — 작업 상세({@code /admin/jobs/{jobId}})와 같은 모양이다. */
    static final String LINK_PATH_PREFIX = "/admin/reports/sales/";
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
    public List<Notification> record(long reportId, String periodName, LocalDate startDate, LocalDate endDate, List<Long> recipientIds) {
        if (reportId <= 0 || periodName == null || periodName.isBlank() || startDate == null || endDate == null) {
            throw new IllegalArgumentException("Invalid sales report ready alert");
        }
        if (recipientIds == null || recipientIds.isEmpty() || recipientIds.size() > MAX_RECIPIENTS) {
            throw new IllegalArgumentException("Invalid sales report ready alert recipients");
        }
        var distinct = new HashSet<Long>();
        var pending = new ArrayList<Notification>(recipientIds.size());
        String title = title(periodName, startDate, endDate);
        for (Long recipient : recipientIds) {
            if (recipient == null || recipient <= 0 || !distinct.add(recipient)) {
                throw new IllegalArgumentException("Invalid sales report ready alert recipients");
            }
            long id = ids.generateId();
            pending.add(Notification.create(id, new NotificationRequest(NotificationKind.REPORT_READY, NotificationSeverity.INFO, title,
                LINK_PATH_PREFIX + reportId, recipient, SOURCE_TYPE, id)));
        }
        return List.copyOf(notificationBatchInsertPort.insertAll(pending));
    }

    static String title(String periodName, LocalDate startDate, LocalDate endDate) {
        String range = startDate.equals(endDate) ? startDate.toString() : startDate + " ~ " + endDate;
        return periodName + " 매출 리포트가 준비되었습니다 (" + range + ")";
    }
}
