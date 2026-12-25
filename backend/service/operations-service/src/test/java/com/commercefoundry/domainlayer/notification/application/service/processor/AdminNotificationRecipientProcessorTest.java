package com.commercefoundry.domainlayer.notification.application.service.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.notification.application.port.out.NotificationRecipientPort;
import com.commercefoundry.security.principal.AdminPermission;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 대표 관리자 수신자 조회 진입 (#224 결제 실패 급증) — 물은 권한을 그대로 넘기고, 권한 없는 전원 조회로 넓어지지 않는다. */
class AdminNotificationRecipientProcessorTest {

    private final NotificationRecipientPort port = mock(NotificationRecipientPort.class);
    private final AdminNotificationRecipientProcessor processor = new AdminNotificationRecipientProcessor(port);

    @Test
    void theAuthorityIsForwardedToThePort() {
        when(port.findAllActiveAdminIds(AdminPermission.SETTLEMENT_READ)).thenReturn(List.of(7L, 9L));

        assertThat(processor.findRecipients(AdminPermission.SETTLEMENT_READ)).containsExactly(7L, 9L);
    }

    @Test
    void aMissingAuthorityIsRejectedInsteadOfAskingForEveryAdmin() {
        assertThatNullPointerException().isThrownBy(() -> processor.findRecipients(null));
        verifyNoInteractions(port);
    }
}
