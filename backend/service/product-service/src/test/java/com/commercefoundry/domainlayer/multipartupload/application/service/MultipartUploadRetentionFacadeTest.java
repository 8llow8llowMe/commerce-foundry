package com.commercefoundry.domainlayer.multipartupload.application.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadApprovalPort;
import com.commercefoundry.domainlayer.multipartupload.application.service.processor.MultipartUploadApprovalProcessor;
import com.commercefoundry.domainlayer.multipartupload.application.service.processor.MultipartUploadSessionProcessor;
import com.commercefoundry.domainlayer.multipartupload.domain.model.MultipartUploadSession;
import com.commercefoundry.global.properties.MultipartUploadRetentionProperties;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MultipartUploadRetentionFacadeTest {

    @Test
    void settlementFinishesOnlyWhenStorageConfirmsRelease() {
        var sessions = mock(MultipartUploadSessionProcessor.class);
        var approvals = mock(MultipartUploadApprovalPort.class);
        var session = mock(MultipartUploadSession.class);
        var retention = new MultipartUploadRetentionProperties(Duration.ofDays(1), Duration.ofDays(7));
        var facade = new MultipartUploadRetentionFacade(sessions, new MultipartUploadApprovalProcessor(approvals), retention);
        UUID sessionId = UUID.randomUUID();
        UUID lease = UUID.randomUUID();
        when(session.getId()).thenReturn(sessionId);
        when(session.getLeaseToken()).thenReturn(lease);
        when(sessions.claimQuarantineRelease(retention.ready(), retention.rejected())).thenReturn(Optional.of(session));
        var failure = new IllegalStateException("스토리지 확인 지연");
        when(approvals.confirmQuarantineRelease(session)).thenReturn(false).thenThrow(failure).thenReturn(true);

        facade.releaseDueQuarantine();
        assertThatThrownBy(facade::releaseDueQuarantine).isSameAs(failure);
        verify(sessions, never()).finishQuarantineRelease(sessionId, lease);

        facade.releaseDueQuarantine();
        verify(sessions).finishQuarantineRelease(sessionId, lease);
    }
}
