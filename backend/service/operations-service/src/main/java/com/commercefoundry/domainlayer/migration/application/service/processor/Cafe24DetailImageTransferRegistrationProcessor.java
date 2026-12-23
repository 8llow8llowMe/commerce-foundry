package com.commercefoundry.domainlayer.migration.application.service.processor;

import com.commercefoundry.domainlayer.job.domain.model.Job;
import com.commercefoundry.domainlayer.job.domain.model.JobRequest;
import com.commercefoundry.domainlayer.migration.application.command.Cafe24DetailImageTransferRegisterCommand;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationErrorCode;
import com.commercefoundry.domainlayer.migration.application.exception.MigrationException;
import com.commercefoundry.global.properties.Cafe24DetailImageProperties;
import com.commercefoundry.security.audit.AdminAuditLog;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
public class Cafe24DetailImageTransferRegistrationProcessor {

    public static final String AUDIT_ACTION = "CAFE24_DETAIL_IMAGE_TRANSFER_REGISTER";

    private final Cafe24DetailImageProperties properties;
    private final ObjectMapper mapper;

    /** 멱등 키는 상품이다. 같은 상품의 활성 작업은 요청자와 요청 키가 달라도 하나뿐이다. */
    public JobRequest prepare(Cafe24DetailImageTransferRegisterCommand command) {
        if (command.memberId() < 1 || command.productId() < 1 || command.requestKey() == null) {
            throw new MigrationException(MigrationErrorCode.INVALID_REQUEST);
        }
        if (!properties.enabled()) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_DISABLED);
        }
        var payload = new Cafe24DetailImageTransferJobPayload(command.memberId(), command.productId(), sha256(command.requestKey()));
        return new JobRequest(Cafe24DetailImageTransferJobProcessor.TYPE, mapper.writeValueAsString(payload),
            "cafe24-detail-image-transfer:" + command.productId(), command.memberId(), 0, null);
    }

    /** 돌려받은 활성 작업이 이 요청의 재전송이 아니면 거절한다. */
    public void requireSameRequest(Job job, JobRequest prepared) {
        var existing = Cafe24DetailImageTransferJobPayload.read(mapper, job.payloadJson());
        if (!existing.equals(Cafe24DetailImageTransferJobPayload.read(mapper, prepared.payloadJson()))) {
            throw new MigrationException(MigrationErrorCode.DETAIL_IMAGE_TRANSFER_IN_PROGRESS);
        }
    }

    public void registered(long memberId, Long jobId) {
        AdminAuditLog.write(AUDIT_ACTION, memberId, jobId == null ? null : AdminAuditLog.target("job", jobId), jobId != null);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", exception);
        }
    }
}
