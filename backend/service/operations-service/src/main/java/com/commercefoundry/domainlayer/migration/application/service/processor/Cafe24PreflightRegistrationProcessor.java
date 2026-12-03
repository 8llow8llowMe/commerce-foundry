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
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
public class Cafe24PreflightRegistrationProcessor {

    public static final String AUDIT_ACTION = "CAFE24_PRODUCT_PREFLIGHT_REGISTER";

    private final Cafe24PreflightInputProcessor input;
    private final ObjectMapper mapper;

    public UUID validateSource(Cafe24PreflightRegisterCommand command) {
        return input.validateForRegistration(command.sourceId());
    }

    public String deduplicationKey(long memberId, String requestKey) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(requestKey.getBytes(StandardCharsets.UTF_8));
            return "cafe24-product-preflight:" + memberId + ":" + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", exception);
        }
    }

    public JobRequest prepare(Cafe24PreflightRegisterCommand command, UUID sourceId, String deduplicationKey) {
        var metadata = input.inspect(command.memberId(), sourceId);
        var payload = new Cafe24PreflightJobPayload(command.memberId(), sourceId, command.encoding(), metadata.contentLength(), metadata.eTag());
        return new JobRequest(Cafe24ProductPreflightJobProcessor.TYPE, mapper.writeValueAsString(payload),
            deduplicationKey, command.memberId(), 0, null);
    }

    public void requireSameRequest(Job job, Cafe24PreflightRegisterCommand command, UUID sourceId) {
        Cafe24PreflightJobPayload existing;
        try {
            existing = mapper.readValue(job.payloadJson(), Cafe24PreflightJobPayload.class);
        } catch (JacksonException exception) {
            throw new MigrationException(MigrationErrorCode.REGISTER_UNAVAILABLE);
        }
        if (existing == null) {
            throw new MigrationException(MigrationErrorCode.REGISTER_UNAVAILABLE);
        }
        if (existing.memberId() != command.memberId() || !sourceId.equals(existing.sourceId()) || existing.encoding() != command.encoding()) {
            throw new MigrationException(MigrationErrorCode.REQUEST_KEY_CONFLICT);
        }
    }

    public void registered(long memberId, Long jobId) {
        AdminAuditLog.write(AUDIT_ACTION, memberId, jobId == null ? null : AdminAuditLog.target("job", jobId), jobId != null);
    }
}
