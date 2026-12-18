package com.commercefoundry.domainlayer.notification.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.commercefoundry.domainlayer.notification.application.port.out.OperatorNotificationRecipientQueryPort;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 권한별 운영자 수신자 조회 진입 (#224 P1-2) — 권한 허용 목록 검증은 Processor 의 책임이고, 밖의 권한은 포트를 부르지 않는다. */
class OperatorNotificationRecipientProcessorTest {

    private final RecordingRecipients port = new RecordingRecipients();
    private final OperatorNotificationRecipientProcessor processor = new OperatorNotificationRecipientProcessor(port);

    @Test
    void supportedAuthorityIsForwardedToThePort() {
        assertThat(processor.findRecipients(AdminPermission.FULFILLMENT_READ)).containsExactly(7L, 9L);
        assertThat(port.calls).containsExactly(AdminPermission.FULFILLMENT_READ);
    }

    @Test
    void missingOrUnsupportedAuthorityIsRejectedBeforeThePort() {
        assertThatThrownBy(() -> processor.findRecipients(null)).isInstanceOf(NullPointerException.class);
        int unsupported = 0;
        for (var authority : AdminPermission.values()) {
            if (!OperatorNotificationRecipientQueryPort.SUPPORTED_AUTHORITIES.contains(authority)) {
                unsupported++;
                assertThatThrownBy(() -> processor.findRecipients(authority)).isInstanceOf(IllegalArgumentException.class);
            }
        }
        assertThat(unsupported).isPositive();
        assertThat(port.calls).isEmpty();
    }

    /** 수신자 포트 대역 — 받은 권한만 기록한다. 허용 목록 검증은 하지 않는다(Processor 검증을 따로 보기 위해). */
    private static final class RecordingRecipients implements OperatorNotificationRecipientQueryPort {
        final List<AdminPermission> calls = new ArrayList<>();

        @Override
        public List<Long> findActiveOperatorIds(AdminPermission authority) {
            calls.add(authority);
            return List.of(7L, 9L);
        }
    }
}
