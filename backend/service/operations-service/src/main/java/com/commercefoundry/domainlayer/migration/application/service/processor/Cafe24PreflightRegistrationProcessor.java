package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24PreflightRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.security.audit.AdminAuditLog;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
public class Cafe24PreflightRegistrationProcessor {

    public static final String AUDIT_ACTION = "CAFE24_PRODUCT_PREFLIGHT_REGISTER";

    private final Cafe24PreflightInputProcessor input;
    private final ObjectMapper mapper;

    public SourceIds validateSources(Cafe24PreflightRegisterCommand command) {
        var files = command.files();
        if (command.memberId() < 1 || command.encoding() == null || files != null && command.sourceId() != null) {
            throw new MigrationException(MigrationErrorCode.INVALID_REQUEST);
        }
        UUID product = input.parseSourceId(files == null ? command.sourceId() : files.productSourceId());
        UUID sku = files == null ? null : input.parseSourceId(files.skuSourceId());
        if (product.equals(sku)) {
            throw new MigrationException(MigrationErrorCode.SOURCE_ID_INVALID);
        }
        input.requireFresh(product);
        if (sku != null) {
            input.requireFresh(sku);
        }
        input.requireConfigured();
        return new SourceIds(product, sku);
    }

    public String deduplicationKey(long memberId, String requestKey) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(requestKey.getBytes(StandardCharsets.UTF_8));
            return "cafe24-product-preflight:" + memberId + ":" + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", exception);
        }
    }

    public JobRequest prepare(Cafe24PreflightRegisterCommand command, SourceIds sources, String deduplicationKey) {
        var product = input.inspect(command.memberId(), sources.product());
        var payload = sources.sku() == null
            ? new Cafe24PreflightJobPayload(command.memberId(), product.sourceId(), command.encoding(), product.contentLength(), product.eTag())
            : Cafe24PreflightJobPayload.paired(command.memberId(), command.encoding(), product, input.inspect(command.memberId(), sources.sku()));
        return new JobRequest(Cafe24ProductPreflightJobProcessor.TYPE, mapper.writeValueAsString(payload),
            deduplicationKey, command.memberId(), 0, null);
    }

    public void requireSameRequest(Job job, Cafe24PreflightRegisterCommand command, SourceIds sources) {
        var existing = Cafe24PreflightJobPayload.read(mapper, job.payloadJson());
        UUID existingSku = existing.sku() == null ? null : existing.sku().sourceId();
        if (existing.memberId() != command.memberId() || !sources.product().equals(existing.product().sourceId())
            || !Objects.equals(sources.sku(), existingSku) || existing.encoding() != command.encoding()) {
            throw new MigrationException(MigrationErrorCode.REQUEST_KEY_CONFLICT);
        }
    }

    public void requireSameSnapshot(Job job, JobRequest prepared) {
        var existing = Cafe24PreflightJobPayload.read(mapper, job.payloadJson());
        var expected = Cafe24PreflightJobPayload.read(mapper, prepared.payloadJson());
        if (!expected.equals(existing)) {
            throw new MigrationException(MigrationErrorCode.REQUEST_KEY_CONFLICT);
        }
    }

    public record SourceIds(UUID product, UUID sku) {
        @Override
        public String toString() {
            return "SourceIds[redacted]";
        }
    }

    public void registered(long memberId, Long jobId) {
        AdminAuditLog.write(AUDIT_ACTION, memberId, jobId == null ? null : AdminAuditLog.target("job", jobId), jobId != null);
    }
}
