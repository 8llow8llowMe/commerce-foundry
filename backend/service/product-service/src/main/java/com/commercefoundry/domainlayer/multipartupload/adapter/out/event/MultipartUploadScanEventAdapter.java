package com.commercefoundry.domainlayer.multipartupload.adapter.out.event;

import com.commercefoundry.domainlayer.multipartupload.application.port.out.MultipartUploadScanEventPort;
import com.commercefoundry.global.config.MultipartUploadScanResultConfig;
import com.commercefoundry.messaging.consume.ProcessedEventStore;
import com.commercefoundry.messaging.event.TopicNames;
import com.commercefoundry.messaging.publish.DomainEvent;
import com.commercefoundry.messaging.publish.EventPublisher;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class MultipartUploadScanEventAdapter implements MultipartUploadScanEventPort {
    private final EventPublisher eventPublisher;
    private final ObjectProvider<TopicNames> topicNames;
    private final ObjectProvider<ProcessedEventStore> inbox;

    @Override
    public UUID requestScan(UUID sessionId, String objectKey, String expectedContentType, long expectedBytes) {
        var payload = new ScanRequest(sessionId, objectKey, expectedContentType, expectedBytes);
        return eventPublisher.publish(new DomainEvent("multipart-upload", sessionId.toString(), "multipart-upload-scan-requested", 1, payload));
    }

    @Override
    public UUID requestVersionedScan(UUID sessionId, String objectKey, String expectedContentType, long expectedBytes, UUID sourceVersionId) {
        var payload = new VersionedScanRequest(sessionId, objectKey, expectedContentType, expectedBytes, sourceVersionId);
        return eventPublisher.publish(new DomainEvent("multipart-upload", sessionId.toString(), "multipart-upload-scan-requested", 2, payload));
    }

    @Override
    public void recordResult(UUID requestEventId, Instant processedAt) {
        // Worker 결과에는 독립 이벤트 ID가 없다. 세션에서 대조한 선행 요청 ID를 inbox 키로 삼는다.
        String event = MultipartUploadScanResultConfig.EVENT;
        inbox.getObject().record(topicNames.getObject().consumerGroup(event), requestEventId, event, processedAt);
    }

    public record ScanRequest(UUID sessionId, String objectKey, String expectedContentType, long expectedBytes) {
    }

    public record VersionedScanRequest(UUID sessionId, String objectKey, String expectedContentType, long expectedBytes, UUID sourceVersionId) {
    }
}
