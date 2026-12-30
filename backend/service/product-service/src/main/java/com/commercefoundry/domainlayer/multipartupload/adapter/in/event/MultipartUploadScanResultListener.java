package com.commercefoundry.domainlayer.multipartupload.adapter.in.event;

import static com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadScanResultEventUseCase.Outcome.CONFLICT;
import static com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadScanResultEventUseCase.Outcome.UNTRACKED;

import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadScanResultCommand;
import com.commercefoundry.domainlayer.multipartupload.application.command.MultipartUploadScanResultCommand.Decision;
import com.commercefoundry.domainlayer.multipartupload.application.port.in.MultipartUploadScanResultEventUseCase;
import com.commercefoundry.messaging.consume.NonRetryableEventException;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnBooleanProperty(name = {"commerce.messaging.enabled", "multipart-upload.enabled", "multipart-upload.scan-result-enabled"})
public class MultipartUploadScanResultListener {
    private static final int LEGACY_SCHEMA = 1;
    private static final int VERSIONED_SCHEMA = 2;
    private static final int POLICY_VERSION = 1;
    private static final int MAX_ATTEMPTS = 3;
    private static final int MAX_RESULT_LENGTH = 4096;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Set<String> ALLOWED_MIME = Set.of("image/jpeg", "image/png", "image/webp", "video/mp4");
    private static final Set<String> REJECT_REASONS = Set.of("size-mismatch", "mime-mismatch", "media-policy", "decode-failed", "detection", "limit");

    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private final MultipartUploadScanResultEventUseCase results;

    @KafkaListener(
        id = "multipart-upload-scan-result",
        topics = "#{@topicNames.topic(T(com.commercefoundry.global.config.MultipartUploadScanResultConfig).EVENT)}",
        groupId = "#{@topicNames.consumerGroup(T(com.commercefoundry.global.config.MultipartUploadScanResultConfig).EVENT)}",
        properties = {"isolation.level=read_committed", "auto.offset.reset=earliest", "max.poll.records=1", "max.poll.interval.ms=900000"}
    )
    public void onScanResult(ConsumerRecord<String, String> record) {
        var result = decode(record);
        var outcome = results.accept(result);
        if (outcome == CONFLICT) {
            throw new NonRetryableEventException("멀티파트 검사 결과가 세션의 요청 또는 이미 저장된 결과와 일치하지 않습니다.");
        }
        if (outcome == UNTRACKED) {
            log.debug("multipart scan result ignored for untracked session. partition={}, offset={}", record.partition(), record.offset());
        }
    }

    private static MultipartUploadScanResultCommand decode(ConsumerRecord<String, String> record) {
        String raw = record.value();
        if (raw == null || raw.length() > MAX_RESULT_LENGTH) {
            throw invalid();
        }
        JsonNode result;
        try {
            result = JSON.readTree(raw);
        } catch (JacksonException exception) {
            throw invalid();
        }
        if (result == null || !result.isObject() || integer(result.path("policyVersion")) != POLICY_VERSION) {
            throw invalid();
        }
        long schema = integer(result.path("schemaVersion"));
        if ((schema != LEGACY_SCHEMA && schema != VERSIONED_SCHEMA) || (schema == LEGACY_SCHEMA && result.has("sourceVersionId"))) {
            throw invalid();
        }
        UUID sourceVersionId = schema == VERSIONED_SCHEMA ? uuid(result.path("sourceVersionId").stringValue("")) : null;

        long attempts = integer(result.path("attempts"));
        UUID session = uuid(result.path("sessionId").stringValue(""));
        UUID event = uuid(result.path("sourceEventId").stringValue(""));
        if (attempts < 1 || attempts > MAX_ATTEMPTS || !session.toString().equals(record.key())) {
            throw invalid();
        }
        String reason = result.path("reason").stringValue("");
        String decision = result.path("decision").stringValue("");
        if ("REJECT".equals(decision) && REJECT_REASONS.contains(reason)
            && !result.has("contentSha256") && !result.has("bytes") && !result.has("contentType")) {
            return new MultipartUploadScanResultCommand(session, event, Decision.REJECT, reason, null, 0, null, sourceVersionId);
        }
        String digest = result.path("contentSha256").stringValue("");
        String mime = result.path("contentType").stringValue("");
        long bytes = integer(result.path("bytes"));
        if ("PASS".equals(decision) && "clean".equals(reason) && SHA256.matcher(digest).matches() && ALLOWED_MIME.contains(mime) && bytes > 0) {
            return new MultipartUploadScanResultCommand(session, event, Decision.PASS, reason, digest, bytes, mime, sourceVersionId);
        }
        throw invalid();
    }

    private static long integer(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToLong()) {
            throw invalid();
        }
        return value.longValue();
    }

    private static UUID uuid(String raw) {
        try {
            UUID value = UUID.fromString(raw);
            if (value.toString().equals(raw)) {
                return value;
            }
        } catch (IllegalArgumentException exception) {
            // 본문 값은 예외나 로그에 남기지 않는다.
        }
        throw invalid();
    }

    private static NonRetryableEventException invalid() {
        return new NonRetryableEventException("멀티파트 검사 결과가 지원하는 계약과 일치하지 않습니다.");
    }
}
