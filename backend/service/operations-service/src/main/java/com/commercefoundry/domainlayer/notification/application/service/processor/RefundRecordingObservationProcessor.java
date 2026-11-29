package com.commercefoundry.domainlayer.notification.application.service.processor;

import com.commercefoundry.domainlayer.notification.application.info.RefundRecordingObservationInfo;
import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.domainlayer.notification.application.port.out.RefundRecordingAlertLockPort;
import com.commercefoundry.domainlayer.notification.application.port.out.RefundRecordingObservationPort;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 환불 기록 연속 실패 이상 알림의 원격 수집 (#727) — 수신자 · order 관측. 둘 다 DB 트랜잭션 밖이다. */
@Component
@RequiredArgsConstructor
public class RefundRecordingObservationProcessor {

    private final NotificationRecipientPort recipients;
    private final RefundRecordingObservationPort observations;
    private final RefundRecordingAlertLockPort lock;

    public void runLocked(Runnable action) {
        lock.runLocked(action);
    }

    public List<Long> recipients() {
        return recipients.findAllActiveAdminIds();
    }

    public RefundRecordingObservationInfo observe() {
        var result = observations.observe();
        return new RefundRecordingObservationInfo(result.observedAt(), result.threshold(), result.stuckCount(), result.oldestFirstFailedAt());
    }
}
