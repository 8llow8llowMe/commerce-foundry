package com.commercefoundry.domainlayer.multipartupload.adapter.in.event;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadScanResultCommand;
import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadScanResultCommand.Decision;
import com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadScanResultEventUseCase;
import com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadScanResultEventUseCase.Outcome;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;

class MultipartUploadScanResultListenerTest {
    private static final UUID SESSION = UUID.fromString("d847ef59-1b45-42db-a8a0-48316549b9e6");
    private static final UUID REQUEST = UUID.fromString("022fd55e-8c91-4eb0-8a0f-ef34d54ad5ac");
    private static final String SHA256 = "0".repeat(64);
    private static final String PASS = """
        {"schemaVersion":1,"policyVersion":1,"decision":"PASS","reason":"clean","sourceEventId":"%s","sessionId":"%s",
         "attempts":1,"contentSha256":"%s","bytes":123,"contentType":"image/webp"}
        """.formatted(REQUEST, SESSION, SHA256);

    private final MultipartUploadScanResultEventUseCase results = mock(MultipartUploadScanResultEventUseCase.class);
    private final MultipartUploadScanResultListener listener = new MultipartUploadScanResultListener(results);

    @Test
    void decodesTheFlatWorkerPassResult() {
        when(results.accept(any())).thenReturn(Outcome.APPLIED);

        listener.onScanResult(record(SESSION.toString(), PASS));

        verify(results).accept(new MultipartUploadScanResultCommand(SESSION, REQUEST, Decision.PASS, "clean", SHA256, 123, "image/webp"));
    }

    @Test
    void decodesVersionedWorkerResultAndRejectsMixedOrMissingVersion() {
        UUID version = UUID.randomUUID();
        String versioned = PASS.replace("\"schemaVersion\":1", "\"schemaVersion\":2,\"sourceVersionId\":\"" + version + "\"");
        assertInvalid(SESSION.toString(), versioned.replace(version.toString(), "null"));
        assertInvalid(SESSION.toString(), PASS.replace("\"schemaVersion\":1", "\"schemaVersion\":2"));
        assertInvalid(SESSION.toString(), versioned.replace("\"schemaVersion\":2", "\"schemaVersion\":1"));
        verifyNoInteractions(results);
        when(results.accept(any())).thenReturn(Outcome.APPLIED);
        listener.onScanResult(record(SESSION.toString(), versioned));
        verify(results).accept(new MultipartUploadScanResultCommand(SESSION, REQUEST, Decision.PASS, "clean", SHA256, 123, "image/webp", version));
    }

    @Test
    void rejectsUnsupportedAmbiguousOrMismatchedRecordsBeforeCallingTheUseCase() {
        assertInvalid(UUID.randomUUID().toString(), PASS);
        assertInvalid(SESSION.toString(), PASS.replace("\"policyVersion\":1", "\"policyVersion\":2"));
        assertInvalid(SESSION.toString(), PASS.replace("\"schemaVersion\":1", "\"schemaVersion\":\"1\""));
        assertInvalid(SESSION.toString(), PASS.replace("\"bytes\":123", "\"bytes\":123,\"bytes\":124"));
        assertInvalid(SESSION.toString(), PASS.replace("\"bytes\":123", "\"bytes\":123.0"));
        assertInvalid(SESSION.toString(), PASS.replace(SHA256, "invalid"));
        assertInvalid(SESSION.toString(), PASS.replace("\"" + SHA256 + "\"", "1".repeat(64)));
        assertInvalid(SESSION.toString(), PASS + "{}");
        verifyNoInteractions(results);
    }

    @Test
    void sendsConflictingResultToNonRetryableRecoveryWithoutLeakingContents() {
        when(results.accept(any())).thenReturn(Outcome.CONFLICT);

        assertThatThrownBy(() -> listener.onScanResult(record(SESSION.toString(), PASS)))
            .isInstanceOf(NonRetryableEventException.class).hasMessageNotContaining(REQUEST.toString());
    }

    private void assertInvalid(String key, String body) {
        assertThatThrownBy(() -> listener.onScanResult(record(key, body))).isInstanceOf(NonRetryableEventException.class);
    }

    private static ConsumerRecord<String, String> record(String key, String body) {
        return new ConsumerRecord<>("commerce-foundry.test.product.multipart-upload-scan-result", 0, 1, key, body);
    }
}
